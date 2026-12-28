// Hunt stub of moe.matsuri.nb4a.plugin.Plugins.isExe (Plugins.kt:23-29): upstream returns false for a package
// without content providers, which is every package of the fake PackageManager.
package moe.matsuri.nb4a.plugin

import android.content.pm.PackageInfo

object Plugins {
    fun isExe(pkg: PackageInfo): Boolean = false
}
