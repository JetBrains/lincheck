// Compile-only stubs of the v2rayNG classes that CoreRootService.kt names. None of them runs in the tests:
// the tests build RootServiceLifecycle with their own lambdas for every collaborator.
// Signatures follow the upstream files at the pinned commit (AppConfig.kt, CoreServiceManager.kt,
// NotificationManager.kt, AppLocaleManager.kt, RootProxyManager.kt, LogUtil.kt).
package com.v2ray.ang

object AppConfig {
    const val TAG = "com.v2ray.ang"
}
