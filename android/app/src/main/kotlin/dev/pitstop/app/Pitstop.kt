package dev.pitstop.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.openui.lang.Library
import dev.pitstop.core.Decision
import dev.pitstop.core.PitstopLibrary
import java.util.concurrent.CopyOnWriteArrayList

/**
 * App-wide state shared by the car screens and the phone companion: the component library, the
 * driving state, and a live evidence log of everything Pitstop did for the last answer.
 */
object Pitstop {
    @Volatile private var library: Library? = null

    /** The component library, loaded once from the spec the server exports (assets/pitstop.spec.json). */
    fun library(context: Context): Library = library ?: synchronized(this) {
        library ?: PitstopLibrary.fromJson(context.assets.open("pitstop.spec.json").bufferedReader().readText()).also { library = it }
    }

    val drive: DriveState = DriveState()

    // ── Evidence log ─────────────────────────────────────────────────────────────────────────

    enum class Kind { ASK, MONID, MODEL, COMPILER, CAR, ERROR }

    data class Event(val atMs: Long, val kind: Kind, val text: String, val costUsd: Double? = null)

    private val main = Handler(Looper.getMainLooper())
    private val events = CopyOnWriteArrayList<Event>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    val log: List<Event> get() = events

    fun record(kind: Kind, text: String, costUsd: Double? = null) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) { main.post { record(kind, text, costUsd) }; return }
        events += Event(System.currentTimeMillis(), kind, text, costUsd)
        if (kind == Kind.MONID && costUsd != null) sessionMonidUsd += costUsd
        android.util.Log.i("Pitstop", "$kind $text")
        while (events.size > 400) events.removeAt(0)
        main.post { listeners.forEach { it() } }
    }

    fun recordDecisions(decisions: List<Decision>) {
        for (d in decisions) record(Kind.COMPILER, "${d.rule.code} ${d.target}: ${d.detail}")
    }

    fun newAnswer(query: String) {
        events.clear()
        record(Kind.ASK, query)
    }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    /** Total Monid spend recorded for the current answer. */
    /** Every Monid cost since the app started, prefetches included. Never cleared by a new answer. */
    @Volatile var sessionMonidUsd = 0.0
        private set

    val monidSpendUsd: Double get() = events.filter { it.kind == Kind.MONID }.sumOf { it.costUsd ?: 0.0 }
}
