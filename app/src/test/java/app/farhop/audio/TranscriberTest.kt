package app.farhop.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

/** The pure parts of [Transcriber]; the recogniser itself needs a phone. */
class TranscriberTest {
    @Test
    fun blankSettingFallsBackToDeviceLocale() {
        val expected = Locale.getDefault().toLanguageTag()
        assertEquals(expected, Transcriber.resolveLanguage(""))
        assertEquals(expected, Transcriber.resolveLanguage("   "))
        assertEquals(expected, Transcriber.resolveLanguage(null))
    }

    @Test
    fun explicitSettingIsTrimmedAndKept() {
        assertEquals("hi-IN", Transcriber.resolveLanguage(" hi-IN "))
    }

    @Test
    fun matchTagPrefersExactThenSameLanguage() {
        val tags = listOf("en-US", "hi-IN", "es-ES")
        assertEquals("en-US", Transcriber.matchTag(tags, "en-us"))
        assertEquals("en-US", Transcriber.matchTag(tags, "en-IN")) // one English model serves all English locales
        assertEquals("hi-IN", Transcriber.matchTag(tags, "hi"))
        assertNull(Transcriber.matchTag(tags, "fr-FR"))
        assertNull(Transcriber.matchTag(emptyList(), "en-US"))
        assertNull(Transcriber.matchTag(tags, ""))
    }
}
