package app.farhop.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchFormatTest {
    @Test
    fun samePseudonymOnEveryPhoneOfAStudy() {
        val a = ResearchFormat.studyKey("ABCD-2345")
        val b = ResearchFormat.studyKey("ABCD-2345")
        assertEquals(ResearchFormat.pseudonym(a, "node-1"), ResearchFormat.pseudonym(b, "node-1"))
        assertEquals(24, ResearchFormat.pseudonym(a, "node-1").length)
    }

    @Test
    fun differentStudiesCannotBeLinked() {
        val a = ResearchFormat.studyKey("ABCD-2345")
        val b = ResearchFormat.studyKey("WXYZ-6789")
        assertNotEquals(ResearchFormat.pseudonym(a, "node-1"), ResearchFormat.pseudonym(b, "node-1"))
        assertNotEquals(ResearchFormat.pseudonym(a, "node-1"), ResearchFormat.pseudonym(a, "node-2"))
    }

    @Test
    fun oneTraceUsesAuthenticatedLinksOnly() {
        val lines = sequenceOf(
            """{"t":1000,"e":"link_up","ep":"e1"}""",
            """{"t":1500,"e":"link_auth","ep":"e1","peer":"aaaa","friend":true}""",
            """{"t":9000,"e":"link_auth","ep":"e2","peer":"bbbb","friend":false}""",
            """{"t":61500,"e":"link_down","ep":"e1","peer":"aaaa","dur_ms":60500,"auth":true}""",
            """{"t":62000,"e":"link_down","ep":"e3","dur_ms":100,"auth":false}""",
        )
        val trace = ResearchFormat.oneTrace(lines, self = "me00")
        val rows = trace.lines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertEquals(listOf("0.000 CONN 0 1 up", "7.500 CONN 0 2 up", "60.000 CONN 0 1 down"), rows)
        assertTrue(trace.contains("# host map: 0=me00, 1=aaaa, 2=bbbb"))
    }

    @Test
    fun emptyLogSaysSo() {
        assertTrue(ResearchFormat.oneTrace(emptySequence(), null).startsWith("# no authenticated links"))
    }
}
