// Hunt stub (compile-only) of the AIDL-generated callback interface (ISagerNetServiceCallback.aidl).
package io.nekohasekai.sagernet.aidl

interface ISagerNetServiceCallback {
    fun cbSpeedUpdate(stats: SpeedDisplayData)
    fun cbTrafficUpdate(stats: TrafficData)
}
