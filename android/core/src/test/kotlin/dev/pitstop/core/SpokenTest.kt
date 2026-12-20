package dev.pitstop.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The spoken summary says only what the compiled screen and the stop data hold. */
class SpokenTest {
    private val library = PitstopLibrary.fromJson(File(System.getProperty("pitstop.spec")).readText())
    private val src = Source("test", "/fixture", sample = true)
    private val stops = listOf(
        Stop("s1", "Mama Put Kitchen", "food", 7.25, 5.2, distanceMeters = 1006.0, source = src),
        Stop("s2", "Ionity Kreuz", "charge", 7.26, 5.21, distanceMeters = 430.0, source = src),
        Stop("s3", "Far Fuel", "fuel", 7.3, 5.3, distanceMeters = 23_400.0, source = src),
    ).associateBy { it.id }

    private fun say(src: String, moving: Boolean = false): String? {
        val s = AnswerSession(library, stops)
        s.push(src, DriveContext(moving = moving, hostListLimit = 6))
        return Spoken.summary(s.finish(DriveContext(moving = moving, hostListLimit = 6)).screen, stops)
    }

    @Test fun `a list says how many and the first stop with its real distance`() {
        val text = say("root = Screen(StopList(\"Lunch\", [StopRow(\"s1\", \"closest\"), StopRow(\"s2\")]))")
        assertEquals("Two stops. First, Mama Put Kitchen, 1 kilometre away.", text)
    }

    @Test fun `distances are rounded the way people say them`() {
        assertEquals("right here", Spoken.distance(40.0))
        assertEquals("450 metres away", Spoken.distance(430.0))
        assertEquals("2.5 kilometres away", Spoken.distance(2480.0))
        assertEquals("23 kilometres away", Spoken.distance(23_400.0))
    }

    @Test fun `a stop the model invented is never spoken`() {
        val text = say("root = Screen(StopList(\"Lunch\", [StopRow(\"s9\"), StopRow(\"s2\")]))")!!
        assertFalse("s9" in text)
        assertEquals("One stop. First, Ionity Kreuz, 450 metres away.", text)
    }

    @Test fun `the model's own words never reach the speaker for a list`() {
        val text = say("root = Screen(StopList(\"Best lunch in town\", [StopRow(\"s1\", \"call now 0800\")]))")!!
        assertFalse("0800" in text || "town" in text, text)
    }

    @Test fun `while moving the full name is spoken even when the row title is trimmed`() {
        val long = mapOf("s1" to stops.getValue("s1").copy(name = "The Very Long Name Restaurant And Lounge"))
        val s = AnswerSession(library, long)
        s.push("root = Screen(StopList(\"Food\", [StopRow(\"s1\")]))", DriveContext(moving = true, hostListLimit = 6))
        val text = Spoken.summary(s.finish(DriveContext(moving = true, hostListLimit = 6)).screen, long)!!
        assertFalse("…" in text, text)
    }
}
