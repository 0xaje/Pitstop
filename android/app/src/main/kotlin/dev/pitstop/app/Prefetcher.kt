package dev.pitstop.app

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToLong

/**
 * Asks the server to run the most-tapped tiles' searches around the car before the driver taps one,
 * so a tap is answered from the cache in about a second instead of waiting on a live map search.
 *
 * Once per ~550 m grid cell (the same grid the server snaps search centres to) and at most once every
 * half hour per cell. Each run costs a few hundredths of a cent of Monid credit, logged on the phone.
 */
object Prefetcher {
    val KINDS = listOf("food", "coffee", "fuel", "charge")
    private const val TTL_MS = 30 * 60_000L
    private val done = HashMap<Pair<Long, Long>, Long>()
    private var running = false

    fun maybe(scope: CoroutineScope) {
        val loc = Pitstop.drive.location ?: return
        val cell = (loc.latitude / 0.005).roundToLong() to (loc.longitude / 0.005).roundToLong()
        val now = SystemClock.elapsedRealtime()
        if (running || done[cell]?.let { now - it < TTL_MS } == true) return
        running = true
        done[cell] = now
        scope.launch {
            try {
                val r = PitstopApi().prefetch(loc.latitude, loc.longitude, KINDS)
                val kinds = r.getJSONArray("kinds")
                val parts = (0 until kinds.length()).map { kinds.getJSONObject(it) }
                    .joinToString(" · ") { "${it.getString("kind")} ${if (it.has("error")) "failed" else it.getInt("places").toString()}" }
                Pitstop.record(Pitstop.Kind.MONID, "Prefetched tiles around you: $parts (${r.getLong("ms") / 1000} s)", r.getDouble("costUsd"))
            } catch (e: CancellationException) {
                done.remove(cell)
                throw e
            } catch (e: Exception) {
                done.remove(cell)
                Pitstop.record(Pitstop.Kind.ERROR, "Prefetch failed: ${e.message}")
            } finally {
                running = false
            }
        }
    }
}
