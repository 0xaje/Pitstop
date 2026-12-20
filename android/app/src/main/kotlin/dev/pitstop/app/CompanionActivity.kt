package dev.pitstop.app

import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * The phone side of Pitstop. The car shows the answer; the phone shows the evidence: every Monid
 * call and what it cost, the OpenUI Lang the model wrote, and each rule the safety compiler applied.
 * It also lets a stationary demo simulate driving, always labelled as simulated.
 */
class CompanionActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var drive: TextView
    private lateinit var log: LinearLayout
    private lateinit var scroll: ScrollView
    private val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
    private val refresh = { render() }

    private val ink = Color.parseColor("#F4F1EA")
    private val dim = Color.parseColor("#8E8A80")
    private val accent = Color.parseColor("#FF5A1F")
    private val bg = Color.parseColor("#14120F")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(20)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(pad, dp(36), pad, 0)
        }
        root.addView(text("Pitstop", 30f, ink, bold = true))
        root.addView(text("Ask the car, get a screen you can tap.", 15f, dim).apply { setPadding(0, 0, 0, dp(16)) })
        status = text("Checking server…", 14f, dim)
        root.addView(status)
        drive = text("", 14f, ink).apply { setPadding(0, dp(6), 0, dp(10)) }
        root.addView(drive)

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, mode) in listOf(
            "Real" to DriveState.Mode.AUTO,
            "Sim parked" to DriveState.Mode.SIMULATE_PARKED,
            "Sim moving" to DriveState.Mode.SIMULATE_MOVING,
        )) {
            buttons.addView(Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { Pitstop.drive.mode = mode; render() }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(buttons)
        Speaker.init(this)
        root.addView(Button(this).apply {
            isAllCaps = false
            fun label() { text = if (Speaker.enabled) "Spoken answers: on" else "Spoken answers: off" }
            label()
            setOnClickListener { Speaker.enabled = !Speaker.enabled; label() }
        })

        root.addView(text("EVIDENCE · LAST ANSWER", 12f, accent, bold = true).apply { setPadding(0, dp(18), 0, dp(6)) })
        log = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply { addView(log) }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        applyDebugDrive(intent)
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 1)
        } else {
            Pitstop.drive.start(this)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        Pitstop.drive.start(this)
        render()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        applyDebugDrive(intent)
    }

    /**
     * Debug builds only: `adb shell am start -n dev.pitstop.app/.CompanionActivity --es drive moving|parked|real`
     * switches the same labelled simulation as the buttons, so a demo can be driven from the laptop.
     */
    private fun applyDebugDrive(intent: android.content.Intent?) {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        when (intent?.getStringExtra("drive")) {
            "moving" -> Pitstop.drive.mode = DriveState.Mode.SIMULATE_MOVING
            "parked" -> Pitstop.drive.mode = DriveState.Mode.SIMULATE_PARKED
            "real" -> Pitstop.drive.mode = DriveState.Mode.AUTO
        }
    }

    override fun onResume() {
        super.onResume()
        Pitstop.addListener(refresh)
        Pitstop.drive.addListener(refresh)
        checkServer()
        render()
    }

    override fun onPause() {
        Pitstop.removeListener(refresh)
        Pitstop.drive.removeListener(refresh)
        super.onPause()
    }

    private fun checkServer() {
        thread {
            val msg = runCatching { kotlinx.coroutines.runBlocking { PitstopApi().health() } }
                .fold({ "Server connected · $it" }, { "Server not reachable at ${BuildConfig.PITSTOP_SERVER} (${it.message})" })
            runOnUiThread { status.text = msg }
        }
    }

    private fun render() {
        val loc = Pitstop.drive.location
        drive.text = buildString {
            append("Driving state: ${Pitstop.drive.label}\nSignal: ${Pitstop.drive.signal}")
            append("\nLocation: ")
            append(if (loc == null) "none yet" else String.format(Locale.ROOT, "%.4f, %.4f", loc.latitude, loc.longitude))
        }
        log.removeAllViews()
        val events = Pitstop.log
        if (events.isEmpty()) {
            log.addView(text("Ask something on the car screen. Every step shows up here.", 14f, dim))
            return
        }
        for (e in events) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
            val cost = e.costUsd?.let { String.format(Locale.ROOT, " · $%.5f", it) } ?: ""
            row.addView(text("${time.format(Date(e.atMs))}  ${e.kind}$cost", 11f, colorFor(e.kind), bold = true))
            row.addView(text(e.text, 13f, ink, mono = e.kind == Pitstop.Kind.MODEL && e.text.startsWith("OpenUI Lang")))
            log.addView(row)
        }
        val spend = Pitstop.monidSpendUsd
        log.addView(text(String.format(Locale.ROOT, "Monid spend · this answer $%.5f · since the app opened $%.5f", spend, Pitstop.sessionMonidUsd), 13f, accent, bold = true))
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun colorFor(k: Pitstop.Kind) = when (k) {
        Pitstop.Kind.ASK -> accent
        Pitstop.Kind.MONID -> Color.parseColor("#7CC4FF")
        Pitstop.Kind.MODEL -> Color.parseColor("#C9A7FF")
        Pitstop.Kind.COMPILER -> Color.parseColor("#9BE37B")
        Pitstop.Kind.CAR -> dim
        Pitstop.Kind.ERROR -> Color.parseColor("#FF6B6B")
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false, mono: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        gravity = Gravity.START
        typeface = when {
            mono -> Typeface.MONOSPACE
            bold -> Typeface.DEFAULT_BOLD
            else -> Typeface.DEFAULT
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
