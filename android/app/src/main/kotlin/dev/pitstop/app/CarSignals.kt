package dev.pitstop.app

import androidx.car.app.CarContext
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.info.CarSensors
import androidx.car.app.hardware.info.Compass
import androidx.car.app.hardware.info.Speed
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import dev.pitstop.core.DriveContext

/**
 * What the car itself tells us: list/grid limits from the host's ConstraintManager, and the car's
 * own speed when the host shares it (CarHardware). Falls back to the phone's GPS (see [DriveState]).
 */
object CarSignals {
    @Volatile var listLimit: Int = 6
        private set
    @Volatile var gridLimit: Int = 6
        private set
    /** Speed reported by the car, in m/s, or null when the host does not share it. */
    @Volatile var carSpeedMps: Float? = null
        private set

    fun start(car: CarContext, lifecycle: Lifecycle) {
        runCatching {
            val cm = car.getCarService(ConstraintManager::class.java)
            listLimit = cm.getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
            gridLimit = cm.getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID)
            Pitstop.record(Pitstop.Kind.CAR, "Host limits · list $listLimit rows · grid $gridLimit tiles")
        }
        runCatching {
            val info = car.getCarService(CarHardwareManager::class.java).carInfo
            val executor = ContextCompat.getMainExecutor(car)
            val listener = { s: Speed ->
                val v = s.displaySpeedMetersPerSecond.takeIf { it.status == CarValue.STATUS_SUCCESS }?.value
                    ?: s.rawSpeedMetersPerSecond.takeIf { it.status == CarValue.STATUS_SUCCESS }?.value
                carSpeedMps = v
                Pitstop.drive.carSpeedChanged(v)
            }
            info.addSpeedListener(executor, listener)
            // The car's compass, for "on the way" ranking. Hosts that don't share it just never call back.
            val sensors = car.getCarService(CarHardwareManager::class.java).carSensors
            val compass = { c: Compass ->
                val az = c.orientations.takeIf { it.status == CarValue.STATUS_SUCCESS }?.value?.firstOrNull()
                Pitstop.drive.carHeadingChanged(az)
            }
            sensors.addCompassListener(CarSensors.UPDATE_RATE_NORMAL, executor, compass)
            lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) { info.removeSpeedListener(listener); sensors.removeCompassListener(compass) }
            })
        }
    }

    fun driveContext(): DriveContext =
        DriveContext(moving = Pitstop.drive.moving, hostListLimit = listLimit, hostGridLimit = gridLimit)
}
