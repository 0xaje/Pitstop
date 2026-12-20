package dev.pitstop.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Every safety rule, tested through the real pipeline: OpenUI Lang text → official openui-lang parser
 * (with the exact spec the server exports) → SafetyCompiler → one car screen.
 */
class SafetyCompilerTest {
    private val library = PitstopLibrary.fromJson(File(System.getProperty("pitstop.spec")).readText())
    private val src = Source("test", "/fixture", sample = true)

    private val stops = listOf(
        Stop("s1", "Ionity Kreuz", "charge", 6.52, 3.38, distanceMeters = 4200.0, etaMinutes = 6.0, priceText = "0.59 €/kWh", source = src),
        Stop("s2", "Café Mia", "food", 6.53, 3.39, distanceMeters = 650.0, etaMinutes = 2.0, rating = 4.6, ratingCount = 212,
            phone = "+234 800 000 0000", facts = listOf("kids' menu", "jollof rice", "outdoor seating"), source = src),
        Stop("s3", "Burger Ost", "food", 6.5, 3.4, rating = 4.1, source = src),
        Stop("s4", "Tesla Supercharger Nord", "charge", 6.6, 3.3, etaMinutes = 14.0, source = src),
        Stop("s5", "Quiet Bean", "coffee", 6.61, 3.31, source = src),
        Stop("s6", "Fuel Mart", "fuel", 6.62, 3.32, source = src),
        Stop("s7", "No Location Diner", "food", source = src),
    ).associateBy { it.id }

    private val parked = DriveContext(moving = false, hostListLimit = 6)
    private val moving = DriveContext(moving = true, hostListLimit = 6)

    private fun compile(source: String, ctx: DriveContext = parked, streaming: Boolean = false): CompileResult {
        val session = AnswerSession(library, stops)
        session.push(source, ctx)
        return if (streaming) session.recompile(ctx, complete = false) else session.finish(ctx)
    }

    private fun rules(r: CompileResult) = r.decisions.map { it.rule }

    @Test fun `a valid list compiles to a list with numbers only from data`() {
        val r = compile(
            """
            root = Screen(list)
            list = StopList("Lunch and a charge", [a, b])
            a = StopRow("s2", "kids' menu")
            b = StopRow("s1", "fast charger")
            """.trimIndent(),
        )
        val screen = assertIs<CarScreen.StopListScreen>(r.screen)
        assertEquals("Lunch and a charge", screen.title)
        assertEquals(listOf("s2", "s1"), screen.rows.map { it.stopId })
        assertEquals("Café Mia", screen.rows[0].title)
        assertEquals(listOf("2 min · 650 m · ★4.6 (212)", "kids' menu"), screen.rows[0].lines)
        assertEquals(listOf("6 min · 4.2 km · 0.59 €/kWh", "fast charger"), screen.rows[1].lines)
        assertIs<RowAction.Navigate>(screen.rows[0].action)
        assertTrue(r.decisions.isEmpty(), "no rule should fire: ${r.decisions}")
    }

    @Test fun `R1 rows beyond the moving cap are dropped`() {
        val rows = (1..6).joinToString("\n") { "r$it = StopRow(\"s$it\")" }
        val r = compile("root = Screen(StopList(\"Stops\", [r1, r2, r3, r4, r5, r6]))\n$rows", moving)
        val screen = assertIs<CarScreen.StopListScreen>(r.screen)
        assertEquals(DriveContext.MOVING_ROW_CAP, screen.rows.size)
        assertEquals(listOf(Rule.ROW_CAP), rules(r))
    }

    @Test fun `R1 parked uses the host limit`() {
        val rows = (1..6).joinToString("\n") { "r$it = StopRow(\"s$it\")" }
        val r = compile("root = Screen(StopList(\"Stops\", [r1, r2, r3, r4, r5, r6]))\n$rows", parked.copy(hostListLimit = 3))
        assertEquals(3, assertIs<CarScreen.StopListScreen>(r.screen).rows.size)
        assertEquals(3, r.decisions.count { it.rule == Rule.ROW_CAP })
    }

    @Test fun `R2 an invented stop id is dropped`() {
        val r = compile("root = Screen(StopList(\"Stops\", [StopRow(\"s99\"), StopRow(\"s1\")]))")
        assertEquals(listOf("s1"), assertIs<CarScreen.StopListScreen>(r.screen).rows.map { it.stopId })
        assertEquals(listOf(Rule.UNKNOWN_STOP), rules(r))
    }

    @Test fun `R3 numbers written by the model are dropped`() {
        val r = compile("root = Screen(StopList(\"Top 3 stops\", [StopRow(\"s1\", \"only 2 min away\")]))")
        val screen = assertIs<CarScreen.StopListScreen>(r.screen)
        assertEquals("Stops nearby", screen.title)
        assertEquals(listOf("6 min · 4.2 km · 0.59 €/kWh"), screen.rows[0].lines)
        assertEquals(listOf(Rule.DIGITS_IN_MODEL_TEXT, Rule.DIGITS_IN_MODEL_TEXT), rules(r))
    }

    @Test fun `R4 long text is trimmed harder while moving`() {
        val long = "a very long reason that goes on and on about this place"
        val r = compile("root = Screen(StopList(\"Stops\", [StopRow(\"s1\", \"$long\")]))", moving)
        val reason = assertIs<CarScreen.StopListScreen>(r.screen).rows[0].lines[1]
        assertTrue(reason.length <= moving.reasonLimit)
        assertEquals(listOf(Rule.TRIM), rules(r))
    }

    @Test fun `R5 detail is parked only`() {
        val src = "root = Screen(StopDetail(\"s2\", [\"kids' menu\"]))"
        assertIs<CarScreen.StopDetailScreen>(compile(src, parked).screen)
        val r = compile(src, moving)
        val screen = assertIs<CarScreen.StopListScreen>(r.screen)
        assertEquals(1, screen.rows.size)
        assertEquals(listOf(Rule.PARKED_ONLY), rules(r))
    }

    @Test fun `R6 a highlight not in the stop's data is dropped`() {
        val r = compile("root = Screen(StopDetail(\"s2\", [\"jollof rice\", \"free wifi\"]))")
        val screen = assertIs<CarScreen.StopDetailScreen>(r.screen)
        assertTrue(screen.lines.contains("jollof rice"))
        assertTrue(screen.lines.none { it.contains("wifi") })
        assertEquals(listOf(Rule.UNVERIFIED_FACT), rules(r))
        assertEquals(2, screen.actions.size, "navigate + call from data")
    }

    @Test fun `R8 the same stop is listed once`() {
        val r = compile("root = Screen(StopList(\"Stops\", [StopRow(\"s1\"), StopRow(\"s1\"), StopRow(\"s2\")]))")
        assertEquals(listOf("s1", "s2"), assertIs<CarScreen.StopListScreen>(r.screen).rows.map { it.stopId })
        assertEquals(listOf(Rule.DUPLICATE_STOP), rules(r))
    }

    @Test fun `R9 nothing placeable becomes a notice`() {
        val r = compile("root = Screen(StopList(\"Stops\", [StopRow(\"s98\"), StopRow(\"s99\")]))")
        assertIs<CarScreen.NoticeScreen>(r.screen)
        assertTrue(Rule.NOTHING_SAFE in rules(r))
    }

    @Test fun `R10 call without a phone falls back to navigate, no location falls back to details`() {
        val r = compile("root = Screen(StopList(\"Stops\", [StopRow(\"s1\", null, \"call\"), StopRow(\"s7\")]))")
        val rows = assertIs<CarScreen.StopListScreen>(r.screen).rows
        assertIs<RowAction.Navigate>(rows[0].action)
        assertIs<RowAction.Details>(rows[1].action)
        assertEquals(listOf(Rule.ACTION_FROM_DATA, Rule.ACTION_FROM_DATA), rules(r))
    }

    @Test fun `categories compile to a grid of known kinds`() {
        val r = compile("root = Screen(Categories(\"Where to?\", [Category(\"food\"), Category(\"charge\"), Category(\"food\")]))")
        assertEquals(listOf("food", "charge"), assertIs<CarScreen.CategoriesScreen>(r.screen).kinds)
    }

    @Test fun `notice compiles to a message`() {
        val r = compile("root = Screen(Notice(\"No data\", \"Live place data is unavailable right now.\"))")
        assertEquals("No data", assertIs<CarScreen.NoticeScreen>(r.screen).title)
    }

    @Test fun `streaming builds the list row by row`() {
        val session = AnswerSession(library, stops)
        val chunks = listOf(
            "root = Screen(list)\n",
            "list = StopList(\"Lunch\", [a, b, c])\n",
            "a = StopRow(\"s2\", \"kids' menu\")\n",
            "b = StopRow(\"s1\")\n",
            "c = StopRow(\"s3\")\n",
        )
        val counts = chunks.map { (session.push(it, parked).screen as? CarScreen.StopListScreen)?.rows?.size }
        assertEquals(listOf(null, 0, 1, 2, 3), counts)
        val done = assertIs<CarScreen.StopListScreen>(session.finish(parked).screen)
        assertEquals(false, done.loading)
    }

    @Test fun `a half-written row is not shown and not reported as invented`() {
        val session = AnswerSession(library, stops)
        val r = session.push("root = Screen(StopList(\"Lunch\", [StopRow(\"s", parked)
        assertTrue(r.decisions.none { it.rule == Rule.UNKNOWN_STOP }, "${r.decisions}")
    }

    @Test fun `the same answer recompiles when the car starts moving`() {
        val session = AnswerSession(library, stops)
        session.push("root = Screen(StopDetail(\"s2\", [\"kids' menu\"]))", parked)
        assertIs<CarScreen.StopDetailScreen>(session.finish(parked).screen)
        assertIs<CarScreen.StopListScreen>(session.recompile(moving, complete = true).screen)
    }

    @Test fun `garbage input never crashes and yields a safe notice`() {
        for (junk in listOf("", "hello", "root = ", "root = Screen(", "root = Unknown(\"x\")", "\u0000\u0001", "root = Screen(StopList(1, 2))")) {
            val r = compile(junk)
            assertTrue(r.screen is CarScreen.NoticeScreen || r.screen is CarScreen.Waiting, "for <$junk>: ${r.screen}")
        }
    }
}
