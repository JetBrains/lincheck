// Test support (not a test): a GlideContext for Engine.load. GlideExperiments' builder is package-private
// (GlideExperiments.java), hence this package. Engine.load reads only getExperiments() from the context
// (Engine.java:203-204); the registry supplier, the target factory and the request options factory are never called.
// The last two are null: Lincheck walks the class hierarchy of every object the test reaches, and any
// Glide.RequestOptionsFactory makes it load the enclosing class Glide, which implements
// android.content.ComponentCallbacks2 (a NoClassDefFoundError in the first run); ImageViewTargetFactory builds
// android.widget.ImageView targets.
package com.bumptech.glide

import com.bumptech.glide.load.engine.Engine
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool
import com.bumptech.glide.request.target.ImageViewTargetFactory
import com.bumptech.glide.util.GlideSuppliers

/**
 * Returns a context whose experiments enable [GlideBuilder.EnableActiveResourceReleaseRaceFix] iff [releaseRaceFix],
 * like `GlideBuilder.experimentalSetEnableActiveResourceReleaseRaceFix(releaseRaceFix)` (GlideBuilder.java:750-753).
 */
fun testGlideContext(engine: Engine, releaseRaceFix: Boolean): GlideContext {
    val experiments = GlideExperiments.Builder()
        .update(GlideBuilder.EnableActiveResourceReleaseRaceFix(), releaseRaceFix)
        .build()
    return GlideContext(
        android.content.Context(),
        LruArrayPool(),
        GlideSuppliers.GlideSupplier<Registry> { throw UnsupportedOperationException("registry not used") },
        absent<ImageViewTargetFactory>(),
        absent<Glide.RequestOptionsFactory>(),
        java.util.Collections.emptyMap(),
        java.util.Collections.emptyList(),
        engine,
        experiments,
        android.util.Log.ERROR,
    )
}

@Suppress("UNCHECKED_CAST")
private fun <T> absent(): T = null as T
