package dev.pitstop.app

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dev.pitstop.core.Provisional
import dev.pitstop.core.AnswerSession
import dev.pitstop.core.CarScreen
import dev.pitstop.core.SafetyCompiler
import dev.pitstop.core.Stop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Calls [block] whenever the driving state changes, while the screen is alive. */
private fun Screen.onDriveChange(block: () -> Unit) {
    val l = { block() }
    lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onCreate(owner: LifecycleOwner) = Pitstop.drive.addListener(l)
        override fun onDestroy(owner: LifecycleOwner) = Pitstop.drive.removeListener(l)
    })
}

/** Home: a category grid, with "Ask" for anything else. */
class HomeScreen(car: CarContext) : Screen(car) {
    private val templates = Templates(car, onDetails = {}, onAsk = { screenManager.push(AnswerScreen(carContext, it)) })
    private var lastMoving: Boolean? = null

    init {
        onDriveChange {
            Prefetcher.maybe(lifecycleScope)
            if (Pitstop.drive.moving != lastMoving) invalidate()
        }
        Prefetcher.maybe(lifecycleScope)
    }

    override fun onGetTemplate(): Template {
        lastMoving = Pitstop.drive.moving
        val ask = Action.Builder()
            .setTitle("Ask")
            .setIcon(templates.icon(R.drawable.ic_search))
            .setOnClickListener { screenManager.push(AskScreen(carContext)) }
            .build()
        return templates.categories(
            "Pitstop · ${Pitstop.drive.label}",
            Templates.CATEGORIES.keys.toList(),
            Action.APP_ICON,
            ActionStrip.Builder().addAction(ask).build(),
        )
    }
}

/** Ask in your own words. The host blocks the keyboard while driving; the suggestions stay tappable. */
class AskScreen(car: CarContext) : Screen(car) {
    override fun onGetTemplate(): Template {
        val suggestions = ItemList.Builder()
        for (q in SUGGESTIONS) {
            suggestions.addItem(Row.Builder().setTitle(q).setOnClickListener { ask(q) }.build())
        }
        return SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchSubmitted(searchText: String) {
                if (searchText.isNotBlank()) ask(searchText.trim())
            }
        })
            .setHeaderAction(Action.BACK)
            .setSearchHint("Ask for a stop")
            .setShowKeyboardByDefault(false)
            .setItemList(suggestions.build())
            .build()
    }

    private fun ask(q: String) {
        screenManager.pop()
        screenManager.push(AnswerScreen(carContext, q))
    }

    companion object {
        val SUGGESTIONS = listOf(
            "Lunch and a charge on the way",
            "Quiet coffee close by",
            "Fuel and a restroom",
            "Somewhere the kids can eat",
        )
    }
}

/**
 * One answer, streamed. The server sends live stops, then the model's OpenUI Lang a few tokens at a
 * time; every chunk is parsed and run through the safety compiler, and the car redraws at most once a
 * second (the host limits how often a template may refresh).
 */
class AnswerScreen(car: CarContext, private val query: String) : Screen(car) {
    private val api = PitstopApi()
    private val templates = Templates(car, onDetails = ::openDetail, onAsk = { screenManager.push(AnswerScreen(carContext, it)) })
    private var stops: Map<String, Stop> = emptyMap()
    private var answer: AnswerSession? = null
    private var screen: CarScreen = CarScreen.Waiting
    private var failure: String? = null
    private var failureCode: String? = null
    /** The code-written list shown while the model writes; null once the model's screen takes over. */
    private var provisional: CarScreen? = null
    private var progress = "Understanding the ask…"
    private var complete = false
    private var job: Job? = null
    private var lastMoving = Pitstop.drive.moving

    // Refresh throttle.
    private val main = Handler(Looper.getMainLooper())
    private var lastDraw = 0L
    private var pending = false
    private var chunks = 0
    private var draws = 0

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) = start()
            override fun onDestroy(owner: LifecycleOwner) { job?.cancel(); main.removeCallbacksAndMessages(null); Speaker.stop() }
        })
        onDriveChange {
            val moving = Pitstop.drive.moving
            if (moving == lastMoving) return@onDriveChange
            lastMoving = moving
            val a = answer ?: return@onDriveChange
            val r = a.recompile(CarSignals.driveContext(), complete)
            screen = r.screen
            if (complete) Pitstop.recordDecisions(r.decisions)
            redraw()
        }
    }

    private fun start() {
        job?.cancel()
        stops = emptyMap(); answer = null; screen = CarScreen.Waiting; failure = null; failureCode = null; provisional = null; complete = false; chunks = 0; draws = 0
        progress = "Understanding the ask…"
        Pitstop.newAnswer(query)
        invalidate()
        val ctx = CarSignals.driveContext()
        val loc = Pitstop.drive.location
        Pitstop.record(Pitstop.Kind.CAR, "${Pitstop.drive.label} (${Pitstop.drive.signal}) · up to ${ctx.rowCap} rows")
        job = lifecycleScope.launch {
            try {
                val kind = Templates.CATEGORIES.entries.firstOrNull { it.value.query == query }?.key
                val heading = if (ctx.moving) Pitstop.drive.heading else null
                api.ask(PitstopApi.Ask(query, loc?.latitude, loc?.longitude, ctx.moving, ctx.rowCap, kind, heading)) { frame -> onFrame(frame) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = "Can't reach the Pitstop server. Check the phone's connection and try again."
                failureCode = "OFFLINE"
                Speaker.say("Can't reach Pitstop.")
                android.util.Log.e("Pitstop", "Stream failed", e)
                Pitstop.record(Pitstop.Kind.ERROR, "Stream failed: ${e.message}")
                redraw(now = true)
            }
        }
    }

    private fun onFrame(frame: PitstopApi.Frame) {
        when (frame) {
            is PitstopApi.Frame.Trace -> {
                Pitstop.record(if (frame.step.startsWith("monid")) Pitstop.Kind.MONID else Pitstop.Kind.MODEL, frame.detail, frame.costUsd)
                val next = PROGRESS[frame.step]
                if (next != null && next != progress && screen is CarScreen.Waiting) { progress = next; redraw() }
            }
            is PitstopApi.Frame.Stops -> {
                stops = frame.stops.associateBy { it.id }
                progress = "Choosing ${frame.stops.size} stops…"
                answer = AnswerSession(Pitstop.library(carContext), stops)
                if (frame.stops.isNotEmpty()) {
                    // Show the nearest stops now, written by code and compiled by the same rules; the
                    // model's streamed screen replaces this as soon as it has caught up.
                    val kind = Templates.CATEGORIES.entries.firstOrNull { it.value.query == query }
                    val title = kind?.value?.label ?: "Stops nearby"
                    val p = AnswerSession(Pitstop.library(carContext), stops)
                        .push(Provisional.program(title, frame.stops.map { it.id }), CarSignals.driveContext()).screen
                    provisional = p
                    screen = p
                    Pitstop.record(Pitstop.Kind.CAR, "Showed the nearest ${Provisional.ROWS} straight away while the model writes")
                }
                redraw()
            }
            is PitstopApi.Frame.Delta -> {
                val a = answer ?: AnswerSession(Pitstop.library(carContext), stops).also { answer = it }
                chunks++
                val next = a.push(frame.text, CarSignals.driveContext()).screen
                val shown = provisional
                if (shown == null || Provisional.modelCaughtUp(next, shown)) {
                    provisional = null
                    screen = next
                    redraw()
                }
            }
            is PitstopApi.Frame.Done -> {
                complete = true
                val a = answer
                if (a == null) {
                    failure = "The answer came back empty."
                    failureCode = "EMPTY"
                } else {
                    val r = a.finish(CarSignals.driveContext())
                    provisional = null
                    screen = r.screen
                    Pitstop.recordDecisions(r.decisions)
                    if (r.decisions.isEmpty()) Pitstop.record(Pitstop.Kind.COMPILER, "Every part of the answer passed the safety rules")
                    a.parseErrors.forEach { Pitstop.record(Pitstop.Kind.ERROR, "OpenUI: ${it.message}") }
                    Speaker.say(dev.pitstop.core.Spoken.summary(r.screen, stops))
                    Pitstop.record(Pitstop.Kind.MODEL, "OpenUI Lang:\n${a.source.trim()}")
                }
                redraw(now = true)
                main.postDelayed({ Pitstop.record(Pitstop.Kind.CAR, "Streamed $chunks chunks · redrew the car $draws times") }, 50)
            }
            is PitstopApi.Frame.Failure -> {
                complete = true
                failure = frame.message
                failureCode = frame.code
                Pitstop.record(Pitstop.Kind.ERROR, "${frame.code}: ${frame.message}")
                Speaker.say(Templates.FAILURE_TITLES[frame.code]?.let { "$it." } ?: frame.message)
                redraw(now = true)
            }
        }
    }

    private fun redraw(now: Boolean = false) {
        val t = SystemClock.uptimeMillis()
        val wait = MIN_REFRESH_MS - (t - lastDraw)
        if (now || wait <= 0) {
            main.removeCallbacksAndMessages(null); pending = false
            lastDraw = t; draws++; invalidate()
        } else if (!pending) {
            pending = true
            main.postDelayed({ pending = false; lastDraw = SystemClock.uptimeMillis(); draws++; invalidate() }, wait)
        }
    }

    /** Shows the system's location prompt on the phone (the car says to look there), then asks again. */
    private fun askForLocation() {
        carContext.requestPermissions(listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)) { granted, _ ->
            Pitstop.record(Pitstop.Kind.CAR, if (granted.isNotEmpty()) "Location allowed from the car" else "Location still not allowed")
            if (granted.isNotEmpty()) {
                Pitstop.drive.start(carContext)
                main.postDelayed(::start, 1500) // give the first fix a moment
            }
        }
    }

    private fun openDetail(stopId: String) {
        screenManager.push(StopScreen(carContext, stops, stopId))
    }

    override fun onGetTemplate(): Template {
        failure?.let { return templates.failure(it, ::start, failureCode, ::askForLocation) }
        return templates.render(screen, ::start, progress)
    }

    companion object {
        const val MIN_REFRESH_MS = 1000L

        /** What the loading screen says at each backend step. */
        val PROGRESS = mapOf(
            "model.intent" to "Searching places…",
            "intent" to "Searching places…",
            "monid.discover" to "Finding a live map source…",
            "monid.run" to "Searching live maps…",
            "monid.poll" to "Still searching live maps…",
            "monid.sample" to "Loading sample stops…",
        )
    }
}

/** A stop the driver tapped: full detail when parked, a single row and "Park to see details" when moving. */
class StopScreen(car: CarContext, stops: Map<String, Stop>, private val stopId: String) : Screen(car) {
    private val compiler = SafetyCompiler(stops)
    private val templates = Templates(car, onDetails = {}, onAsk = {})
    private var lastMoving: Boolean? = null

    init {
        onDriveChange { if (Pitstop.drive.moving != lastMoving) invalidate() }
    }

    override fun onGetTemplate(): Template {
        lastMoving = Pitstop.drive.moving
        val r = compiler.detailFor(stopId, CarSignals.driveContext())
        Pitstop.recordDecisions(r.decisions)
        val s = r.screen
        // While moving the compiler returns one row; tapping it navigates rather than reopening this screen.
        // Moving: the compiler cut the detail down to one row (R5). Keep it a pane, since the host won't
        // swap template types inside one screen, and offer only Navigate.
        val row = (s as? CarScreen.StopListScreen)?.rows?.firstOrNull()
        return if (row != null) {
            templates.movingDetail(row)
        } else {
            templates.render(s, {})
        }
    }
}
