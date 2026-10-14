package app.farhop.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTextTest {
    @Test
    fun prefixIsMicrophoneEmojiAndSpace() {
        assertEquals("🎙 ", VoiceText.PREFIX)
    }

    @Test
    fun wrapTrimsAndStripRoundTrips() {
        val body = VoiceText.wrap("  meet at the bridge  ")
        assertEquals("🎙 meet at the bridge", body)
        assertTrue(VoiceText.isVoice(body))
        assertEquals("meet at the bridge", VoiceText.strip(body))
    }

    @Test
    fun plainTextIsLeftAlone() {
        assertFalse(VoiceText.isVoice("hello"))
        assertEquals("hello", VoiceText.strip("hello"))
        assertFalse(VoiceText.isVoice("🎙no space"))
    }
}
