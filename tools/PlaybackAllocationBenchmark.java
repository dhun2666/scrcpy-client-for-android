import com.scrcpy.remote.scrcpy.ScrcpyCodecs;
import com.scrcpy.remote.scrcpy.ScrcpyStreamReader;
import com.scrcpy.remote.scrcpy.StreamPacket;
import com.scrcpy.remote.session.FrameLatencyMeter;
import com.scrcpy.remote.session.MediaPacketPump;
import com.scrcpy.remote.session.PcmTransition;
import com.scrcpy.remote.session.VideoFrameMeter;
import com.sun.management.ThreadMXBean;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import kotlin.Unit;

/** Opt-in host measurements. Run with :app:benchmarkPlayback on HotSpot JDK 17. */
class PlaybackAllocationBenchmark {
    private static final ThreadMXBean COUNTERS = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final int WARMUP = 6_000;
    private static final int MEASURED = 30_000;

    public static void main(String[] args) throws IOException {
        if (!COUNTERS.isThreadAllocatedMemorySupported()) throw new UnsupportedOperationException();
        COUNTERS.setThreadAllocatedMemoryEnabled(true);
        var wire = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(wire)) {
            out.writeInt(ScrcpyCodecs.VIDEO_H264);
            for (int i = 0; i < 60; i++) {
                out.writeLong(i);
                byte[] data = new byte[size(i)];
                Arrays.fill(data, (byte) i);
                out.writeInt(data.length);
                out.write(data);
            }
        }
        byte[] block = wire.toByteArray();
        double[] runs = new double[5];
        for (int i = 0; i < runs.length; i++) runs[i] = new PlaybackAllocationBenchmark().readerBytes(block);
        Arrays.sort(runs);
        System.out.printf("Median bytes per packet on the reader thread = %.2f%n", runs[2]);
        System.out.printf("Bytes per 300-frame latency snapshot = %.2f%n", snapshotBytes());
        System.out.printf("Bytes per frame for receive, decode and render counters = %.2f%n", frameBytes());
        System.out.printf("Bytes per matched frame for latency tracking = %.2f%n", matchedFrameBytes());
        for (boolean floating : new boolean[]{false, true}) {
            long[] times = new long[5];
            for (int i = 0; i < times.length; i++) times[i] = transitionTime(floating);
            Arrays.sort(times);
            System.out.printf("Median ns per steady 10 ms stereo %s chunk = %d%n",
                    floating ? "float" : "16-bit", times[2]);
        }
    }

    private static int size(int i) { return i == 0 ? 115_000 : 15_000; }

    private int packets;
    private int consumed;
    private long allocated;

    private double readerBytes(byte[] block) {
        var input = new ByteArrayInputStream(block) {
            int remaining = (WARMUP + MEASURED) / 60;
            @Override public int read(byte[] b, int off, int len) {
                if (pos == count && --remaining > 0) pos = 4; // Repeat without the codec header.
                return super.read(b, off, len);
            }
        };
        var error = new AtomicReference<Exception>();
        var pump = new MediaPacketPump(new ScrcpyStreamReader(input), (packet, time) -> {
            int i = consumed++ % 60;
            if (!(packet instanceof StreamPacket.Media frame) || frame.getPts() != i ||
                    frame.getLength() != size(i) || frame.getData()[size(i) - 1] != i) {
                throw new IllegalStateException("Corrupted packet");
            }
            return true;
        }, () -> false, () -> Unit.INSTANCE, e -> {
            error.set(e);
            return Unit.INSTANCE;
        }, "benchmark", 5_000L, 8 * 1024 * 1024, 4, length -> {
            if (++packets == WARMUP) allocated = COUNTERS.getCurrentThreadAllocatedBytes();
            if (packets == WARMUP + MEASURED) allocated = COUNTERS.getCurrentThreadAllocatedBytes() - allocated;
        });
        try (pump) {
            pump.start();
            if (!pump.awaitStopped(30_000)) throw new IllegalStateException("Timed out reading packets");
        }
        if (!(error.get() instanceof EOFException) || consumed != WARMUP + MEASURED || pump.getOwnedBytes() != 0) {
            throw new IllegalStateException("Incomplete stream or outstanding buffers", error.get());
        }
        return (double) allocated / MEASURED;
    }

    private static double matchedFrameBytes() {
        var meter = new FrameLatencyMeter();
        long before = 0;
        long at = 0;
        for (int i = 0; i < WARMUP + MEASURED; i++) {
            if (i == WARMUP) before = COUNTERS.getCurrentThreadAllocatedBytes();
            at = i * 16_666_667L;
            meter.arrived(i, at + 2_000_000, at, 1);
            meter.rendered(i, at + 8_000_000, 1);
        }
        long bytes = COUNTERS.getCurrentThreadAllocatedBytes() - before;
        var stats = meter.snapshot(at + 8_000_000);
        if (stats.getSamples() != 300 || stats.getP95Millis() != 8 || stats.getIntakeP95Millis() != 2) {
            throw new IllegalStateException("Frame latency mismatch");
        }
        return (double) bytes / MEASURED;
    }

    private static long transitionTime(boolean floating) {
        var transition = new PcmTransition(48_000, 2, floating);
        byte[] pcm = new byte[480 * 2 * (floating ? 4 : 2)];
        Arrays.fill(pcm, (byte) 0x3c);
        byte[] original = pcm.clone();
        long before = 0;
        for (int i = 0; i < WARMUP + MEASURED; i++) {
            if (i == WARMUP) before = System.nanoTime();
            // Change the final frame, which supplies the starting point for the next fade.
            pcm[pcm.length - 4] = (byte) (i & 63);
            transition.apply(pcm, pcm.length, false);
        }
        long duration = System.nanoTime() - before;
        original[pcm.length - 4] = (byte) ((WARMUP + MEASURED - 1) & 63);
        if (!Arrays.equals(original, pcm)) throw new IllegalStateException("Steady audio was modified");
        return duration / MEASURED;
    }

    private static double snapshotBytes() {
        var meter = new FrameLatencyMeter();
        long bytes = 0;
        for (int i = 0; i < 6_000; i++) {
            long at = i * 16_666_667L;
            meter.arrived(i, at, at, 0);
            meter.rendered(i, at + 8_000_000, 0);
            long before = COUNTERS.getCurrentThreadAllocatedBytes();
            var stats = meter.snapshot(at + 8_000_000);
            long delta = COUNTERS.getCurrentThreadAllocatedBytes() - before;
            if (i >= 1_000) {
                if (stats.getSamples() != 300 || stats.getP95Millis() != 8) throw new IllegalStateException();
                bytes += delta;
            }
        }
        return (double) bytes / 5_000;
    }

    private static double frameBytes() {
        var meter = new VideoFrameMeter();
        long before = 0;
        for (int i = 0; i < WARMUP + MEASURED; i++) {
            if (i == WARMUP) before = COUNTERS.getCurrentThreadAllocatedBytes();
            meter.received(15_000);
            meter.decoded();
            meter.rendered(System.nanoTime());
        }
        long bytes = COUNTERS.getCurrentThreadAllocatedBytes() - before;
        if (meter.snapshot().getSurfaceFrames() != WARMUP + MEASURED) throw new IllegalStateException();
        return (double) bytes / MEASURED;
    }
}
