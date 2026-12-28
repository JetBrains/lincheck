// STUB (not upstream): replaces the Metro graph lookup of app/.../mihon/app/di/AppGraphUtils.kt.
// The test's Service implements AppGraphOwner and hands out its own ExtensionManager.
package mihon.app.di

import android.content.Context
import eu.kanade.tachiyomi.extension.ExtensionManager

interface AppGraph {
    val extensionManager: ExtensionManager
}

interface AppGraphOwner {
    val graph: AppGraph
}

val Context.appGraph: AppGraph get() = (this as AppGraphOwner).graph
