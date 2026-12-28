// Hunt stub of io.nekohasekai.sagernet.bg.proto.ProxyInstance: the members TrafficLooper reads. Upstream they are
// the lateinit `config` and `box` of BoxInstance (BoxInstance.kt:15-26) and isInitialized() checks both.
package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.fmt.ConfigBuildResult

class ProxyInstance(val config: ConfigBuildResult, val box: libcore.BoxInstance) {
    fun isInitialized(): Boolean = true
}
