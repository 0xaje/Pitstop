package dev.pitstop.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ProvisionalTest {
    private val library = PitstopLibrary.fromJson(File(System.getProperty("pitstop.spec")).readText())
    private val src = Source("test", "/fixture", sample = true)
    private val stops = (1..6).map { Stop("s$it", "Stop $it", "food", 7.0, 5.0, distanceMeters = it * 300.0, source = src) }.associateBy { it.id }
    private val parked = DriveContext(moving = false, hostListLimit = 6)

    @Test fun `the instant list parses and passes the same compiler`() {
        val session = AnswerSession(library, stops)
        val r = session.push(Provisional.program("Fuel \"nearby\"", stops.keys.toList()), parked)
        val list = assertIs<CarScreen.StopListScreen>(r.screen)
        assertEquals(listOf("s1", "s2", "s3"), list.rows.map { it.stopId })
        assertTrue(list.rows.all { it.lines.size == 1 }, "code writes no reasons, only the data line")
    }

    @Test fun `the model replaces it only once it has caught up`() {
        val session = AnswerSession(library, stops)
        val shown = session.push(Provisional.program("Food", stops.keys.toList()), parked).screen
        val model = AnswerSession(library, stops)
        val partial = model.push("root = Screen(StopList(\"Lunch\", [StopRow(\"s4\", \"kids' menu\")", parked).screen
        assertFalse(Provisional.modelCaughtUp(partial, shown))
        val more = model.push(", StopRow(\"s1\"), StopRow(\"s2\")]))", parked).screen
        assertTrue(Provisional.modelCaughtUp(more, shown))
    }
}
