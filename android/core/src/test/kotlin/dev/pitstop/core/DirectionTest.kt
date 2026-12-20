package dev.pitstop.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** "ahead" / "behind" comes from the route maths on the server, never from the model's words. */
class DirectionTest {
    private val library = PitstopLibrary.fromJson(File(System.getProperty("pitstop.spec")).readText())
    private val src = Source("test", "/fixture", sample = true)
    private val stops = listOf(
        Stop("a", "Ahead Fuel", "fuel", 7.3, 5.2, distanceMeters = 5700.0, direction = "ahead", source = src),
        Stop("b", "Behind Fuel", "fuel", 7.2, 5.2, distanceMeters = 900.0, direction = "behind", source = src),
    ).associateBy { it.id }

    @Test fun `the data line carries the direction after the distance`() {
        val s = AnswerSession(library, stops)
        s.push("root = Screen(StopList(\"Fuel\", [StopRow(\"a\"), StopRow(\"b\")]))", DriveContext(moving = true, hostListLimit = 6))
        val list = assertIs<CarScreen.StopListScreen>(s.finish(DriveContext(moving = true, hostListLimit = 6)).screen)
        assertEquals(listOf("5.7 km · ahead", "900 m · behind"), list.rows.map { it.lines.first().substringBefore(" · ★").substringBefore(" · Open").substringBefore(" · Closed") })
    }
}
