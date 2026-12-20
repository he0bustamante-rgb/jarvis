package com.jarvis.assistant.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiModelsTest {

    @Test
    fun picksTheNewestStableFlashModel() {
        val ids = listOf(
            "models/gemini-2.0-flash", "models/gemini-2.5-flash", "models/gemini-2.5-pro", "models/gemini-2.5-flash-lite",
            "models/gemini-2.5-flash-preview-tts", "models/text-embedding-004", "models/gemini-3-pro-preview",
            "models/gemini-2.5-flash-image", "models/gemini-flash-latest",
        )
        assertEquals("gemini-2.5-flash", GeminiModels.pick(ids))
    }

    @Test
    fun aPreviewIsUsedWhenNothingStableIsLeft() {
        assertEquals("gemini-3-flash-preview", GeminiModels.pick(listOf("gemini-3-flash-preview", "gemini-3-pro-preview", "gemini-2.5-flash-preview-tts")))
    }

    @Test
    fun newerVersionsWin() {
        assertEquals("gemini-3.1-flash", GeminiModels.pick(listOf("gemini-2.5-flash", "gemini-3.1-flash", "gemini-3.1-pro")))
    }

    @Test
    fun nothingUsableGivesNull() {
        assertNull(GeminiModels.pick(listOf("models/text-embedding-004", "models/gemini-2.5-flash-preview-tts", "models/imagen-4.0")))
    }

    @Test
    fun emptyOrAutoMeansPickForMe() {
        assertTrue(GeminiModels.isAuto(""))
        assertTrue(GeminiModels.isAuto("Auto"))
    }

    @Test
    fun skipsRetiredArgonAndPrefersFastFreeModelsOverCarbonAndNeon() {
        val ids = listOf(
            "models/gemini-4-argon",
            "models/gemini-4-carbon",
            "models/gemini-4-neon",
            "models/gemini-4-hydrogen",
            "models/gemini-3.8-flash",
            "models/gemini-3.5-flash-lite",
        )
        assertEquals("gemini-4-hydrogen", GeminiModels.pick(ids))
        assertEquals("gemini-3.8-flash", GeminiModels.pick(ids.filterNot { "hydrogen" in it }))
    }
}
