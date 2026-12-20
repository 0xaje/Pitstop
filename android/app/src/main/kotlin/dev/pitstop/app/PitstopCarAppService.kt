package dev.pitstop.app

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator

/** Android Auto entry point. Debug builds accept any host (the Desktop Head Unit); release builds only known hosts. */
class PitstopCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }

    override fun onCreateSession(): Session = PitstopSession()
}

class PitstopSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        Pitstop.drive.start(carContext)
        CarSignals.start(carContext, lifecycle)
        Speaker.init(carContext)
        Pitstop.record(Pitstop.Kind.CAR, "Car connected · API level ${carContext.carAppApiLevel}")
        return HomeScreen(carContext)
    }
}
