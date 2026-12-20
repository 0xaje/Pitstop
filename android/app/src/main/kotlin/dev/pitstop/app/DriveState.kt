package dev.pitstop.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Is the car moving? Pitstop reads the phone's GPS speed. For a stationary demo the companion app can
 * simulate driving or parking; a simulated state is always labelled as simulated, on the phone and
 * in the evidence log, never passed off as real.
 */
class DriveState {
    enum class Mode { AUTO, SIMULATE_PARKED, SIMULATE_MOVING }

    @Volatile var mode: Mode = Mode.AUTO
        set(value) { field = value; Pitstop.record(Pitstop.Kind.CAR, "Simulation: ${value.name.lowercase().replace('_', ' ')}"); notifyChanged() }

    @Volatile var location: Location? = null
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var lastMoving: Boolean? = null

    /** The car's compass heading when the host shares it; preferred over the phone's GPS bearing. */
    @Volatile private var carHeading: Float? = null

    /** Which way the car points, in degrees from north: car compass, else GPS bearing while moving. */
    val heading: Float?
        get() = carHeading ?: location?.takeIf { it.hasBearing() && reallyMoving }?.bearing

    fun carHeadingChanged(deg: Float?) { carHeading = deg?.let { ((it % 360f) + 360f) % 360f } }

    /** The car's own speed when the host shares it; preferred over phone GPS. */
    @Volatile private var carSpeed: Float? = null

    /** Moving according to the car's speed, or the phone's GPS speed when the car shares none. */
    val reallyMoving: Boolean
        get() = (carSpeed ?: location?.takeIf { it.hasSpeed() }?.speed ?: 0f) > MOVING_SPEED_MPS

    /**
     * The simulation can only make Pitstop stricter. "Sim moving" forces the driving rules on;
     * "Sim parked" never overrides a real signal that says the car is moving.
     */
    val moving: Boolean
        get() = reallyMoving || mode == Mode.SIMULATE_MOVING

    /** Where the moving/parked signal comes from right now, for the evidence log. */
    val signal: String
        get() = when {
            mode == Mode.SIMULATE_MOVING -> "simulated on the phone"
            mode == Mode.SIMULATE_PARKED && reallyMoving -> "car is moving, so the parked simulation is ignored"
            simulated -> "simulated on the phone"
            carSpeed != null -> "car speed sensor"
            location?.hasSpeed() == true -> "phone GPS speed"
            else -> "no speed signal (treated as parked)"
        }

    fun carSpeedChanged(mps: Float?) {
        carSpeed = mps
        notifyChanged()
    }

    /** True when the simulation, not the car, decides what is shown right now. */
    val simulated: Boolean get() = mode != Mode.AUTO && !reallyMoving

    val label: String
        get() = (if (moving) "Moving" else "Parked") + if (simulated) " (simulated)" else ""

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    private fun notifyChanged() {
        val now = moving
        if (now != lastMoving) {
            lastMoving = now
            Pitstop.record(Pitstop.Kind.CAR, "Driving state: $label")
        }
        listeners.forEach { it() }
    }

    private val gps = LocationListener { loc ->
        location = loc
        notifyChanged()
    }

    @SuppressLint("MissingPermission")
    fun start(context: Context) {
        if (context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) return
        val lm = context.getSystemService(LocationManager::class.java) ?: return
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER)) {
            runCatching { lm.getLastKnownLocation(p) }.getOrNull()?.let { if (location == null || it.time > location!!.time) location = it }
            runCatching { lm.requestLocationUpdates(p, 2000L, 0f, gps, Looper.getMainLooper()) }
        }
        notifyChanged()
    }

    companion object {
        /** About 7 km/h: above walking pace, so a phone carried across a car park doesn't count. */
        const val MOVING_SPEED_MPS: Float = 2f
    }
}
