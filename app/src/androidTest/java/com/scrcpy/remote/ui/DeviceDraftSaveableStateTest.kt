package com.scrcpy.remote.ui

import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.SaverScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.scrcpy.remote.data.SavedDevice
import com.scrcpy.remote.data.SettingsValidation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the exact saver used by MainActivity's paired/duplicate/edit drafts. */
@RunWith(AndroidJUnit4::class)
class DeviceDraftSaveableStateTest {

    private val scope = object : SaverScope {
        override fun canBeSaved(value: Any): Boolean = true
    }

    @Test
    fun blankPairedNameSurvivesComposeSaveAndRestore() {
        val draft = SavedDevice(
            id = "paired-draft-regression",
            name = "",
            host = "192.0.2.51",
            port = 41823,
        )
        assertNotNull("The premise is an invalid saved device but a valid editor draft",
            SettingsValidation.deviceError(draft))

        val firstRegistry = SaveableStateRegistry(restoredValues = null) { true }
        val entry = firstRegistry.registerProvider("pairedDraft") {
            SavedDeviceDraftSaver.run { with(scope) { save(draft) } }
        }
        val saved = firstRegistry.performSave()
        entry.unregister()

        val restoredValue = saved.getValue("pairedDraft").single()
        val secondRegistry = SaveableStateRegistry(
            restoredValues = mapOf("pairedDraft" to listOf(restoredValue)),
        ) { true }
        val restored = secondRegistry.consumeRestored("pairedDraft")?.let {
            SavedDeviceDraftSaver.restore(it as String)
        }

        assertEquals(draft, restored)
        assertTrue("The restored editor can still fall back to the host when saving",
            restored!!.name.ifBlank { restored.host } == draft.host)
    }

    @Test
    fun nullDraftStillRoundTripsAsEmptyState() {
        val registry = SaveableStateRegistry(restoredValues = null) { true }
        val entry = registry.registerProvider("pairedDraft") {
            SavedDeviceDraftSaver.run { with(scope) { save(null) } }
        }
        val saved = registry.performSave()
        entry.unregister()
        val raw = saved.getValue("pairedDraft").single() as String
        assertEquals("", raw)
        assertEquals(null, raw.takeIf { it.isNotEmpty() }?.let(SavedDeviceDraftSaver::restore))
    }
}
