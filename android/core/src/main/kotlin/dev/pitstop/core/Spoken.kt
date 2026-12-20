package dev.pitstop.core

import java.util.Locale
import kotlin.math.roundToInt

/**
 * The one sentence Pitstop says out loud when an answer is ready, so a driver doesn't have to read.
 *
 * Built from the compiled car screen and the stops' own data, never from the model's words: every
 * name, count and distance spoken here is one the safety compiler already let onto the screen.
 */
object Spoken {
    fun summary(screen: CarScreen, stops: Map<String, Stop>): String? = when (screen) {
        is CarScreen.StopListScreen -> list(screen, stops)
        is CarScreen.StopDetailScreen -> listOfNotNull(screen.stop.name, screen.stop.distanceMeters?.let(::distance)).joinToString(", ") + "."
        is CarScreen.NoticeScreen -> sentence(screen.title)
        is CarScreen.CategoriesScreen -> "Pick a kind of stop."
        CarScreen.Waiting -> null
    }

    private fun list(screen: CarScreen.StopListScreen, stops: Map<String, Stop>): String {
        val rows = screen.rows
        if (rows.isEmpty()) return "I couldn't find a stop for that."
        val first = rows.first()
        val name = stops[first.stopId]?.name ?: first.title.removeSuffix("…")
        val count = if (rows.size == 1) "One stop." else "${words(rows.size)} stops."
        val where = first.distanceMeters?.let { ", ${distance(it)}" } ?: ""
        return "$count First, $name$where."
    }

    /** "450 metres away", "1.2 kilometres away": rounded the way people say them. */
    fun distance(m: Double): String = when {
        m < 100 -> "right here"
        m < 1000 -> "${(m / 50).roundToInt() * 50} metres away"
        m < 10_000 -> String.format(Locale.ROOT, "%.1f kilometres away", m / 1000).replace(".0 ", " ").replace(Regex("^1 kilometres"), "1 kilometre")
        else -> "${(m / 1000).roundToInt()} kilometres away"
    }

    private fun words(n: Int) = listOf("No", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight").getOrElse(n) { n.toString() }

    private fun sentence(s: String) = s.trim().trimEnd('.', '…').let { if (it.isEmpty()) null else "$it." }
}
