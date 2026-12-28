// STUB (not upstream): the two methods Installer.kt calls. Upstream (ExtensionManager.kt:298-304) they forward the
// step to ExtensionInstaller.updateInstallStep, which sets a MutableStateFlow kept in a ConcurrentHashMap.
// Tests subclass this stub to record the steps in a ConcurrentHashMap.
package eu.kanade.tachiyomi.extension

import eu.kanade.tachiyomi.extension.model.InstallStep

open class ExtensionManager {
    open fun setInstalling(downloadId: Long) {}
    open fun updateInstallStep(downloadId: Long, step: InstallStep) {}
}
