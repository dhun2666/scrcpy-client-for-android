# Scrcpy Android

Mirror and control one Android device from another over Wi-Fi or through a computer connected to the target by USB. Stream video and audio, send files, and manage apps from your phone or tablet.

**[Download the v3.6.5 APK](https://github.com/dhun2666/scrcpy-client-for-android/releases/download/v3.6.5/scrcpy-client-for-android-v3.6.5-universal.apk)** · [SHA-256 checksum](https://github.com/dhun2666/scrcpy-client-for-android/releases/download/v3.6.5/scrcpy-client-for-android-v3.6.5-universal.apk.sha256) · [Release notes](https://github.com/dhun2666/scrcpy-client-for-android/releases/tag/v3.6.5)

Install this universal APK (version code 93) on the **controller** running Android 8.0 or later. This optimized sideload build uses the same development key as the public 3.6.2 APK and the 3.6.4 SSH preview. Install it over either version to keep your saved devices and settings.

**[3.6.10 preview](CHANGELOG.md#3610)** · Build this branch (build 98) to [filter saved devices and find a profile from a connection link](#find-a-saved-device), [mirror over SSH](#mirror-a-usb-device-through-a-mac-mini-over-ssh) or [use a gamepad](#use-a-gamepad). The download above is 3.6.5.

[Connect a device](#connecting-to-a-device) · [Choose a preset](#choosing-a-preset) · [Troubleshoot](#troubleshooting) · [Documentation](#documentation) · [License](LICENSE)

> Scrcpy Android is an independent open-source client for [scrcpy](https://github.com/Genymobile/scrcpy). It is not affiliated with, endorsed by, or sponsored by Genymobile, Romain Vimont, or Google LLC. Android is a trademark of Google LLC.

## Screenshots

<p align="center">
  <img src="docs/screenshots/1-devices.png" width="23%" alt="Saved devices list" />
  <img src="docs/screenshots/2-mirroring.png" width="23%" alt="Live screen mirroring" />
  <img src="docs/screenshots/3-controls.png" width="23%" alt="Floating session controls" />
  <img src="docs/screenshots/4-settings.png" width="23%" alt="Mirroring settings" />
</p>

## Highlights

- **Connect over Wi-Fi** with a QR code or six-digit code on Android 11+. The client can rediscover the connection port using mDNS. Legacy ADB over TCP is also available.
- **Mirror a screen or camera** with picture-in-picture, up to 8× zoom, virtual displays and Adaptive Desktop. Video options include H.264, H.265, AV1, VP8 and VP9, depending on device support.
- **Control the other device** with touch, Precision Pad, Live Keyboard, a physical keyboard or a mouse. Use Input Lock for viewing only. Clipboard synchronization is optional.
- **Listen and record** with device audio, playback capture or microphone sources where supported. Choose Opus, AAC, FLAC or raw PCM. Save PNG screenshots and MP4 recordings with AAC audio.
- **Adjust Picture & sound** during a session. The client reconnects with the new codec or audio source and can roll back if the encoder rejects the change.
- **Send files and install apps** from APKs or split bundles. Export device profiles, preview conflicts before importing, and restore a previous backup.
- **Check session quality** with live FPS, bitrate and client latency, a 60-second trend view and a history of failed connections.

## Choosing a preset

Under **Responsiveness**, start with **Balanced**. Each preset sets a maximum video size, bitrate and frame rate. Actual results depend on the devices and network.

| Preset | Longest edge | Video bitrate | FPS limit | Suggested use |
| --- | ---: | ---: | ---: | --- |
| Most responsive | 960 px | 4 Mbps | 60 | Fast controls or a busy Wi-Fi network |
| Balanced | 1,600 px | 8 Mbps | 60 | Everyday mirroring |
| Best picture | 2,560 px | 16 Mbps | 60 | Small text and detail on a strong connection |

For interactive control, set **Playback timing** to **Low latency**. For watching video, try **Synchronized**. It can delay the picture to match the audio. Reconnect after changing saved settings.

## Playback improvements

The stream reader writes audio and video directly into reusable decoder queue buffers, removing one payload copy per packet. The pool can now replace idle buffers when packet sizes change. Frame and bitrate counters use fixed arrays and count the same one-second window, up to 512 recent packets. The decoder reuses its output handler and the latency meter reuses its sorting arrays.

| Memory allocated | Before | After |
| --- | ---: | ---: |
| Per packet on the reader thread | 151 B | 120 B |
| Per latency snapshot (300 frames) | 19,538 B | 64 B |

These [earlier JDK 17 measurements](https://github.com/dhun2666/scrcpy-client-for-android/pull/2) cover the reader and latency display. To measure the current build, run `./gradlew :app:benchmarkPlayback` with HotSpot JDK 17 and the [Android SDK](#prerequisites). The [benchmark](tools/PlaybackAllocationBenchmark.java) checks packet contents, measures allocations per matched video frame and times steady 10 ms stereo audio chunks after warmup. Results vary by JVM. Measuring battery use, FPS or end-to-end delay requires a device.

## Documentation

- [Documentation Index](docs/README.md)
- [Changelog](CHANGELOG.md)
- [scrcpy 5.1 Server Features & Option Mapping](docs/SCRCPY_FEATURES.md)
- [Privacy Policy](app/src/main/assets/legal/privacy-policy.md) ([HTML](docs/privacy-policy.html))
- [Third-Party Software Notices](THIRD_PARTY_NOTICES.md) & [Third-Party Sources](third_party/README.md)
- [Contributing](CONTRIBUTING.md) · [Security Policy](SECURITY.md) · [License](LICENSE)

---

## Connecting to a Device

Only connect to devices you own or are explicitly authorized to control on a trusted local network. When using remote microphone or call-audio sources (`mic*`, `voice-call*`) or MP4 audio recording, you are responsible for complying with all applicable privacy, wiretapping, and all-party consent laws.

### Find a saved device

In the 3.6.10 preview, tap the filter beside **Search devices** and choose **Favorites**, **Custom settings** or **Global settings**. Custom settings lists profiles with their own mirroring settings. Global settings lists profiles that inherit the defaults. The count updates as you type. Tap the selected group to remove the filter and keep your search.

Search by name, host or address, or paste a `scrcpy://` link into the search field. A link finds every saved profile for its host and port. Searching stays local and ignores the link’s label and session options. Tap **Connect** to use a saved profile.

After a successful save, the list shows the saved profile and keeps any search or filter that still matches it.

### Mirror a USB device through a Mac mini over SSH

Use this when the Android device stays plugged into a computer. The controller needs network access to the computer. The target can keep wireless debugging off.

1. On the Mac, install [Android SDK Platform Tools](https://developer.android.com/tools/releases/platform-tools). Connect the target by USB, enable **USB debugging** and run `adb start-server` followed by `adb devices -l`. Unlock the target, approve this Mac and check that its serial appears with status `device`.
2. Open **System Settings → General → Sharing → [Remote Login](https://support.apple.com/guide/mac-help/allow-a-remote-computer-to-access-your-mac-mchlp1066/mac)**. Allow the account you intend to use. SSH must permit local TCP forwarding to `127.0.0.1:5037` on the Mac. Keep ADB on that loopback address and leave port 5037 closed to the network.
3. On the controller, open **Add device → Connect via SSH**. Enter the Mac’s IP address or hostname, its SSH port (usually 22) and your Mac account’s short name. Tap **Check host key**.
4. Compare the full SHA-256 fingerprint with the corresponding host public key on the Mac. For Ed25519, run `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`. For ECDSA or RSA, use the matching `ssh_host_ecdsa_key.pub` or `ssh_host_rsa_key.pub` file. Tap **Trust this key** only if the fingerprints match.
5. Enter your account password or choose an SSH private key and its passphrase. Tap **Find USB devices** and select the model and serial to mirror. If the device is awaiting approval, unlock it and approve USB debugging. Tap **Refresh** on 3.6.5 or when using an older ADB server.

**In the 3.6.10 preview**, the address field starts empty. Paste `user@host:2222`, `host:2222` or `ssh://user@[2001:db8::1]:2222` and tap **Fill SSH details**. Review the fields, then tap **Check host key**. Omitted usernames and ports keep their current values. Enter passwords only on the sign-in screen. **Clear form** resets the address, username and port without deleting saved computers or trusted keys.

The **Live USB list** updates as devices connect, disconnect or receive approval. When several devices are connected, search by model or serial. Choose **Ready only** to show devices you can mirror. The number counts ready devices matching your search. Both filters stay active through refreshes and cable changes. Turn the filter off to see which devices need approval. Devices sharing a serial remain unavailable until only one is connected.

To reuse an SSH connection in the preview, tap **Save this computer** in the USB picker. You can save up to eight address, port and username combinations. Next time, open **Connect via SSH → Saved computers**, select an entry, check the host key and sign in. To remove an entry, tap its trash icon and confirm. Saved computers stay on this controller and are excluded from device profile exports.

Tap the pencil beside a saved account to give it a nickname, such as **Studio Mac**. Save a blank nickname to remove it. With multiple accounts, search by nickname, host, port or username. The actual account and address stay visible, and changing a nickname leaves the trusted host key untouched.

The live picker closes its connection when you dismiss it or move the app to the background. If you return to the sign-in screen, enter your credentials again.

Use a computer you trust. It can access the mirrored data and control the target through ADB. The app remembers the host fingerprint for this address and port. Sign-in credentials stay in memory for the session. A changed key blocks sign-in. Verify the change independently before using **Forget this host key** on the connection form.

On reconnect, the app looks for the same USB serial and stops if that choice is ambiguous. If the list is empty, check the cable and update Platform Tools. Older ADB servers must include a `usb:` path and a transport ID in their device listing. This mode also works with other SSH hosts running a compatible local ADB server.

### Android 11+ Wireless Debugging (Recommended, Encrypted)

1. Connect both devices to the same Wi-Fi network. On the device you want to control, open **Developer options** and enable **Wireless debugging**.
2. On the controller, open Scrcpy Android and tap **Pair new device**. Choose one method.
   - Select **QR code** on the controller. On the target, tap **Pair device with QR code** and scan the code shown on the controller.
   - Select **6-digit code** on the controller. On the target, tap **Pair device with pairing code**. Enter the IP address, **pairing port**, and code on the controller, then tap **Pair**.
3. For a new device, tap **Add device** on the controller. Use the **connection port** shown on the target’s main **Wireless debugging** screen, then tap **Save**. The pairing port is only for step 2.
4. Tap **Connect** next to the saved device.

If you turn Wireless debugging off and on, the connection port can change. The app tries to rediscover it over mDNS for saved ports other than `5555`. If discovery fails, update the port in the saved device to match the target’s **Wireless debugging** screen.

**In the 3.6.10 preview**, you can paste the target’s address and port together in the **IP address** field in either form. Tap **Fill address and port**, review both values, then tap **Pair** or **Save**. For IPv6, put brackets around the address, as in `[2001:db8::1]:43123`.

### Use a gamepad

In the 3.6.10 preview, connect a gamepad to the phone or tablet running this app. Start screen mirroring over Wi-Fi or SSH, open **More controls → Input → Gamepad**, and choose a mode for this session.

| Mode | What reaches the mirrored device |
|---|---|
| **Send as keys** (default) | Button presses as Android key events. |
| **Virtual gamepad (UHID)** | Up to four controllers with buttons, D-pad, both sticks and analog triggers. |
| **Off** | Gamepad forwarding stops. The keyboard and touch controls remain available. |

The target must support UHID for virtual controllers. If a game does not recognize the controller, select **Send as keys**. Input Lock disconnects virtual controllers until you unlock. Switching apps releases held controls. Camera sessions do not offer gamepad input. Rumble and direct USB accessory mode (AOA) are unsupported.

### Troubleshooting

- **Pairing succeeds but connection fails.** Compare the saved port with **IP address & port** on the target’s main **Wireless debugging** screen. The temporary pairing port expires.
- **A connection drops.** Run **Check connection** and follow the advice for the first failed step. Use **Copy diagnostic details** to include that step in a report.
- **The screen stays black.** Unlock the target and try H.264 with **Most responsive**. If only one app is blank, it may block screen capture.
- **The picture lags behind your gestures.** Try **Low latency** and a smaller preset. If voices and video drift apart, try **Synchronized**. Client latency measures packet receipt through rendering and excludes network transit.

### Recording and playback tips

- **Recording when you disconnect.** Wait for the MP4 to finish, then save, share or discard it. Sharing keeps the save option open. Save or discard the recording before starting another.
- **No picture at startup.** Keep the mirror visible. After five seconds the client requests a fresh frame. If there is still no picture ten seconds later, the client reports a video startup timeout. The timer pauses while the mirror is hidden or waiting for a display surface.
- **Sharing diagnostics.** The client skips copied diagnostic reports when syncing the clipboard on return. You can still paste one manually. Review device names and addresses before sharing.

### Legacy ADB over TCP (Port 5555)

For Android 8–10 targets (or devices configured over USB):

```bash
adb tcpip 5555
```

Connect to `<device-ip>:5555` and accept the **Allow USB debugging** prompt on the target screen. Legacy ADB over TCP is **not encrypted** — use it only on trusted private networks and never expose port `5555` to the internet.

### Connection Links (`scrcpy://`)

`scrcpy://` links open directly into a confirmation dialog before connecting, never modifying stored device profiles:

```text
scrcpy://192.168.1.20:5555
scrcpy://connect?host=192.168.1.20&port=5555&name=Desk%20phone&preset=responsive&codec=h265
```

Supported query parameters:

| Parameter | Accepted values | Description |
|---|---|---|
| `preset` | `responsive`, `balanced`, `quality` | Sets resolution, video bitrate, and FPS together |
| `maxSize` | `640`–`2560` | Maximum video edge in pixels |
| `bitrate` | `1`–`30` | Video bitrate in Mbps |
| `fps` | `15`–`120` | Maximum frame rate |
| `codec` | `h264`, `h265`, `av1`, `vp8`, `vp9` | Video codec for the session |
| `orientation` | `follow`, `current`, `0`, `90`, `180`, `270` | Capture orientation lock |
| `displayId` | `0`–`4096` | Target display ID to mirror |
| `audio` | `device`, `playback`, `mic`, `mic-unprocessed`, `mic-camcorder`, `mic-voice-recognition`, `mic-voice-communication`, `voice-performance`, `voice-call`, `voice-call-uplink`, `voice-call-downlink`, `off` | Audio capture source or disabled audio |
| `audioCodec` | `opus`, `aac`, `flac`, `raw` | Audio codec for the session |
| `audioBitrate` | `16`–`320` | Audio bitrate in kbps (cannot combine with `audio=off`) |
| `audioDup` | `true`, `false` | Keep audio playing on target device (`audio=playback` on Android 14+) |
| `screenOff` | `true`, `false` | Blank target physical screen while mirroring |
| `stayAwake` | `true`, `false` | Keep target awake while charging |
| `keepActive` | `true`, `false` | Periodically signal user activity without changing system settings |
| `showTouches` | `true`, `false` | Show touch indicators on target screen |
| `server` | `5.1` (legacy `4.1` / `5.0` / `5.0.1` tokens migrate to `5.1`) | Compatibility server parameter |

Unknown, duplicate, out-of-range, or conflicting parameters reject the entire link rather than silently ignoring fields.

---

## Architecture Overview

The client uses Jetpack Compose, Android `MediaCodec`, and the local `:libadb` transport. It bundles the official, unmodified [scrcpy 5.1 server](docs/SCRCPY_FEATURES.md). The app targets Android 16 (API 36) and supports 16 KB memory pages.

```text
app/src/main/java/com/scrcpy/remote/
├── adb/        # ADB/TLS connection management, sync: file push, mDNS port discovery, RSA/X.509 identity
├── data/       # Saved devices, per-device & global settings codecs, versioned backups, rollback snapshots
├── scrcpy/     # scrcpy 5.1 options, stream framing, control/device messages, app/camera/display/encoder parsers
├── session/    # MirrorViewModel, MediaCodec video/audio pumps, PCM playback, MP4 muxer, APK/bundle installer
└── ui/         # Jetpack Compose screens, floating controls, precision pad, live keyboard, legal & diagnostic views

third_party/libadb/
└── src/main/java/io/github/muntashirakon/adb/
                # Locally maintained libadb 3.1.1 with per-packet flow control, AdbTrustManager & Java Spake2
```

### Reliability & Security Design

- **ADB Identity Preservation:** Read errors (disk full or transient I/O failure) never overwrite existing ADB RSA keypairs. Corrupt keys or mismatched key/certificate pairs are atomically regenerated and verified by modulus.
- **Strict TLS & SPAKE2 Pairing:** Wireless debugging connections use `Spake2.java` (ported from BoringSSL under Apache-2.0) and `AdbTrustManager`, accepting only self-signed ADB certificates that verify the TLS handshake.
- **Bounded buffering** — The reader, queue, and decoder share an 8 MiB video payload budget (4 MiB per packet) and a 512 KiB audio payload budget (256 KiB per packet). ADB flow control limits peer credit to 2 MiB.
- **Input Safety:** Coalesced per-pointer move queues preserve all down/up/key/scroll transitions in order, release held pointers and keys on disconnect/focus-loss/rotation/lock, and enforce `SessionInputGate` boundaries when Input Lock is active.
- **Foreground Lifecycle:** Active sessions hold an Android `connectedDevice` foreground service (`mediaPlayback` when background audio is active; `dataSync` during active file transfers with Android 15 timeout handling).
- **Bundled Server Verification:** Only official unmodified `scrcpy-server-v5.1` is packaged (`SHA-256: 7adb82c9634e015df3b34d7eef44a2a0fde4cd2a5d302a886e438e47f15c1739`, `734,514` bytes). Both the APK asset and the remote copy on `/data/local/tmp/` are verified by SHA-256 before execution, and `BundledServerTest` pins the binary digest, size, and embedded version string.

---

## Building & Testing

### Prerequisites

- **JDK 17**
- **Android SDK 36** (`platforms;android-36`, `build-tools;36.0.0`, `platform-tools`)

The checked-in Gradle wrapper pins **Gradle 8.14.5** (with SHA-256 verification) and **Android Gradle Plugin 8.13.2**.

### Build & Unit Test Commands

On macOS / Linux:

```bash
chmod +x gradlew
./gradlew :app:testDebugUnitTest :libadb:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:assembleLocalRelease
```

On Windows PowerShell:

```powershell
.\gradlew.bat :app:testDebugUnitTest :libadb:testDebugUnitTest :app:lintDebug :app:assembleDebug
.\gradlew.bat :app:assembleLocalRelease
```

### Build Variants

To try the changes on `main`, build `localRelease` with the commands above. Android requires matching signing keys for an in-place update. If your debug key differs from the one used for the public APK, use a separate test device or emulator to keep your existing installation intact.

- **`debug`** (`app/build/outputs/apk/debug/app-debug.apk`): Universal debuggable APK signed with the local Android debug keystore.
- **`localRelease`** (`app/build/outputs/apk/localRelease/app-localRelease.apk`): R8-minified, resource-shrunk sideload APK signed with the local debug keystore for testing optimized builds without production signing keys.
- **`release`** (`:app:bundleRelease` / `:app:assembleRelease`): Production-signed build. Refuses to run unless signing credentials (`keystore.properties` or `SCRCPY_*` env vars) and public publisher metadata (`publisher.properties`) are configured.
- **Optional per-ABI splits:** Pass `-PabiSplits=true` to emit per-ABI (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`) APKs alongside the universal APK.

### Release Signing Configuration (Optional)

Copy `keystore.properties.example` to gitignored `keystore.properties` (or set `SCRCPY_KEYSTORE`, `SCRCPY_KEYSTORE_PASSWORD`, `SCRCPY_KEY_ALIAS`, `SCRCPY_KEY_PASSWORD`):

```properties
storeFile=release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=YOUR_KEY_ALIAS
keyPassword=YOUR_KEY_PASSWORD
```

### Instrumented Android Tests

With an Android 8.0+ (API 26–36) emulator or authorized test device connected:

```bash
./gradlew :app:connectedDebugAndroidTest
```

The opt-in `com.scrcpy.remote.ssh.SshUsbLiveTest` uses a disposable SSH account and a USB target you explicitly select. It starts the bundled server and reads live audio and video. Use a test controller with the debug APK and its test APK installed. In the debug app’s private cache, put the test password (or key passphrase) in `qa-ssh-secret` without a trailing newline. For key authentication also put the private key in `qa-ssh-key`. The test deletes both temporary files when it finishes. Use only disposable credentials.

Pass the Android test runner `qaSshHost`, `qaSshUser`, `qaSshFingerprint` (the complete independently verified `SHA256:` value), `qaSshSerial` and optionally `qaSshPort`. The test skips when `qaSshHost` is absent.

### Continuous Integration

The [build workflow](.github/workflows/build.yml) runs on pull requests and pushes to `main` or `master`. It runs unit tests and lint, builds the debug, optimized, and instrumentation APKs, checks signatures and package versions, and records runtime dependencies.

For emulator tests and upgrade checks on API 26 and 36, open **Actions → build → Run workflow** and select the `run_device_tests` option.

---

## Privacy & Open-Source Licenses

- **Zero Telemetry:** Scrcpy Android has no user accounts, analytics, crash-reporting SDKs, or ad networks. All screen, audio, input, clipboard, and file traffic flows directly between your controller device and the target device over your local connection.
- **Project License:** Original code in this repository is licensed under the [Apache License 2.0](LICENSE).
- **Third-Party Components:** Every bundled and runtime dependency is permissively licensed (`Apache-2.0`, `MIT`, `BSD-3-Clause`) and listed both in-app (**Settings -> App info -> Open-source licenses**) and in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
