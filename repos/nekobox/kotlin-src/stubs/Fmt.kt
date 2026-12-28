// io.nekohasekai.sagernet.fmt: the tag constants and ConfigBuildResult, copied from ConfigBuilder.kt:44-60.
package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.database.ProxyEntity

const val TAG_PROXY = "proxy"
const val TAG_BYPASS = "bypass"

class ConfigBuildResult(
    var config: String,
    var externalIndex: List<IndexEntity>,
    var mainEntId: Long,
    var trafficMap: Map<String, List<ProxyEntity>>,
    var profileTagMap: Map<Long, String>,
    val selectorGroupId: Long,
) {
    data class IndexEntity(var chain: LinkedHashMap<Int, ProxyEntity>)
}
