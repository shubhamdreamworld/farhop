package app.farhop

import com.google.android.datatransport.Encoding
import com.google.android.datatransport.Event
import com.google.android.datatransport.Priority
import com.google.android.datatransport.cct.CCTDestination
import com.google.android.datatransport.runtime.TransportRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The no-op stand-in for Google's Firelog transport (`src/main/java/com/google/android/datatransport`)
 * must do what ML Kit's logger expects of it, and must contain no network code at all.
 */
class TransportStubTest {

    @Test
    fun mlKitStartUpAndLoggingSequenceCompletesAndDoesNothing() {
        // Exactly the calls in mlkit:common's zzsp / genai-prompt's zzavi constructors and send path.
        TransportRuntime.initialize(null) // the stub never touches the Context; ML Kit passes the app context
        val runtime = TransportRuntime.getInstance()
        assertSame(runtime, TransportRuntime.getInstance())
        val factory = runtime.newFactory(CCTDestination.INSTANCE)
        assertTrue(CCTDestination.INSTANCE.supportedEncodings.contains(Encoding.of("json")))
        assertTrue(CCTDestination.INSTANCE.supportedEncodings.contains(Encoding.of("proto")))

        val json = factory.getTransport("FIREBASE_ML_SDK", ByteArray::class.java, Encoding.of("json")) { it }
        val proto = factory.getTransport("FIREBASE_ML_SDK", ByteArray::class.java, Encoding.of("proto")) { it }
        json.send(Event.ofTelemetry(byteArrayOf(1, 2, 3)))
        proto.send(Event.ofTelemetry(7, byteArrayOf(4)))

        // schedule() must answer the callback (with no error) so a waiting caller never hangs.
        var answered = false
        var error: Exception? = Exception("callback not called")
        proto.schedule(Event.ofData(byteArrayOf(9))) { e -> answered = true; error = e }
        assertTrue(answered)
        assertNull(error)

        // The string overload and the three-argument getTransport exist too.
        val other = runtime.newFactory("cct").getTransport("x", String::class.java) { it.toByteArray() }
        other.send(Event.ofUrgent("hello"))
    }

    @Test
    fun valueTypesBehaveLikeTheOriginals() {
        assertEquals(Encoding.of("json"), Encoding.of("json"))
        assertEquals(Encoding.of("json").hashCode(), Encoding.of("json").hashCode())
        assertFalse(Encoding.of("json") == Encoding.of("proto"))
        assertEquals("json", Encoding.of("json").name)
        val e = Event.ofTelemetry(5, "p")
        assertEquals(5, e.code)
        assertEquals("p", e.payload)
        assertEquals(Priority.VERY_LOW, e.priority)
        assertNull(Event.ofData("q").code)
        assertEquals(Priority.DEFAULT, Event.ofData("q").priority)
        assertEquals(Priority.HIGHEST, Event.ofUrgent("q").priority)
        assertEquals("cct", CCTDestination.INSTANCE.name)
        assertNull(CCTDestination.INSTANCE.extras)
    }

    @Test
    fun stubSourceContainsNoNetworkCode() {
        // Unit tests run with the module directory (app/) as the working directory.
        val dir = File("src/main/java/com/google/android/datatransport")
        assertTrue("stub source set missing at ${dir.absolutePath}", dir.isDirectory)
        val sources = dir.walkTopDown().filter { it.isFile && it.extension == "java" }.toList()
        assertEquals(
            "exactly the classes ML Kit resolves, nothing more",
            setOf(
                "Encoding", "Event", "Priority", "Transformer", "Transport", "TransportFactory", "TransportScheduleCallback",
                "Destination", "EncodedDestination", "TransportRuntime", "CCTDestination",
            ),
            sources.map { it.nameWithoutExtension }.toSet(),
        )
        val forbidden = listOf(
            "java.net", "javax.net", "android.net", "okhttp", "HttpURLConnection", "Socket", "URL(", "Uri",
            "https:", "http:", "android.app.job", "android.app.AlarmManager", "android.database", "SharedPreferences",
            "Thread", "Executor", "Handler",
        )
        for (f in sources) {
            val text = f.readText()
            for (bad in forbidden) assertFalse("${f.name} mentions $bad", text.contains(bad))
        }
    }

    @Test
    fun stubClassesReferenceNoNetworkTypes() {
        val classes = listOf(
            Encoding::class.java, Event::class.java, Priority::class.java,
            com.google.android.datatransport.Transformer::class.java, com.google.android.datatransport.Transport::class.java,
            com.google.android.datatransport.TransportFactory::class.java, com.google.android.datatransport.TransportScheduleCallback::class.java,
            com.google.android.datatransport.runtime.Destination::class.java, com.google.android.datatransport.runtime.EncodedDestination::class.java,
            TransportRuntime::class.java, CCTDestination::class.java,
        ) + TransportRuntime::class.java.declaredClasses + Event::class.java.declaredClasses
        val types = mutableSetOf<String>()
        for (c in classes) {
            c.declaredFields.forEach { types += it.type.name }
            c.declaredMethods.forEach { m -> types += m.returnType.name; m.parameterTypes.forEach { types += it.name } }
            c.declaredConstructors.forEach { k -> k.parameterTypes.forEach { types += it.name } }
            c.interfaces.forEach { types += it.name }
            c.superclass?.let { types += it.name }
        }
        val leaked = types.filter { it.startsWith("java.net") || it.startsWith("javax.net") || it.startsWith("android.net") || it.contains("okhttp") }
        assertTrue("stub reaches network types: $leaked", leaked.isEmpty())
        // The only Android type anywhere in the stub is the Context parameter ML Kit passes and the stub ignores.
        assertEquals(setOf("android.content.Context"), types.filter { it.startsWith("android.") }.toSet())
    }
}
