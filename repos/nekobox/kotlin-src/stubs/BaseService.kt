// Hunt stubs of the io.nekohasekai.sagernet.bg types TrafficLooper reads. BaseService.Data is a holder of the
// running proxy (BaseService.kt:44-90); the tests leave state = Stopped and notification = null, so the
// broadcast and notification branches of TrafficLooper.loop() are skipped.
package io.nekohasekai.sagernet.bg

import io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback
import io.nekohasekai.sagernet.aidl.SpeedDisplayData
import io.nekohasekai.sagernet.bg.proto.ProxyInstance

class BaseService {
    enum class State { Idle, Connecting, Connected, Stopping, Stopped }

    class Data {
        var state = State.Stopped
        var proxy: ProxyInstance? = null
        var notification: ServiceNotification? = null
        val binder = Binder()
    }

    class Binder {
        val callbackIdMap = mutableMapOf<ISagerNetServiceCallback, Int>()
        suspend fun broadcast(work: (ISagerNetServiceCallback) -> Unit) {}
    }
}

class SagerConnection {
    companion object {
        const val CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND = 2
    }
}

class ServiceNotification {
    var listenPostSpeed = true
    suspend fun postNotificationSpeedUpdate(stats: SpeedDisplayData) {}
}
