package com.scrcpy.remote.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Only for tests that send input to an immersive window. Restore the same user's prior setting. */
internal class FullscreenEducation : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val userId = shellOutput("am get-current-user").trim().toInt().also { require(it >= 0) }
    var original = read()

    override fun close() {
        instrumentation.uiAutomation.waitForIdle(300, 5_000)
        if (read() == original) return
        val original = this.original
        val command = if (original == null) {
            // Android 8 rejects --user for "settings delete"; the provider supports scoped deletion.
            "content delete --user $userId --uri content://settings/secure/immersive_mode_confirmations"
        } else {
            require(original.none { it.isWhitespace() }) { "Unexpected fullscreen-education preference" }
            // UiAutomation executes the program directly; shell quotes would become stored data.
            "settings --user $userId put secure immersive_mode_confirmations $original"
        }
        shellOutput(command)
        val deadline = SystemClock.uptimeMillis() + 3_000
        while (read() != original && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(100)
            shellOutput(command)
        }
        assertEquals("The fixture must restore Android's fullscreen-education preference",
            original, read())
    }

    /** Wait for immersive entry to settle before sending input or asserting window focus. */
    fun awaitFocus(compose: ComposeTestRule, window: View) {
        compose.waitForIdle()
        instrumentation.uiAutomation.waitForIdle(500, 5_000)
        withAccessibleWindows {
            compose.waitUntil(timeoutMillis = 5_000) {
                dismissIfVisible()
                var focused = false
                instrumentation.runOnMainSync { focused = window.hasWindowFocus() }
                focused
            }
        }
    }

    fun withAccessibleWindows(block: () -> Unit) {
        val automation = instrumentation.uiAutomation
        val info = automation.serviceInfo
        val previousFlags = info.flags
        info.flags = previousFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        automation.serviceInfo = info
        try {
            block()
        } finally {
            info.flags = previousFlags
            automation.serviceInfo = info
        }
    }

    fun dismissIfVisible(): Boolean {
        val resourceOwners = listOf("android", "com.android.systemui")
        for (window in instrumentation.uiAutomation.windows) {
            val root = window.root ?: continue
            // The education moved from framework resources to SystemUI on newer images.
            // Restrict the window and IDs rather than matching a localized "Got it" label.
            val education = window.title?.toString() == "ImmersiveModeConfirmation" ||
                resourceOwners.any {
                    root.findAccessibilityNodeInfosByViewId("$it:id/immersive_cling_description").isNotEmpty()
                }
            if (!education) continue
            val confirm = resourceOwners.flatMap { root.findAccessibilityNodeInfosByViewId("$it:id/ok") }
                .firstOrNull { it.isVisibleToUser && it.isEnabled && it.isClickable } ?: continue
            assertTrue("Android's fullscreen education must be dismissed, not bypassed",
                confirm.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            return true
        }
        return false
    }

    fun read(): String? =
        shellOutput("settings --user $userId get secure immersive_mode_confirmations")
            .trim().takeUnless { it.isEmpty() || it == "null" }

    fun shellOutput(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

}
