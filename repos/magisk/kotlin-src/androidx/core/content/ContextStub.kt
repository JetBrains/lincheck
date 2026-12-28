// STUB, not upstream: androidx.core:core-ktx's Context.getSystemService<T>(), used only by RootUtils.onCreate,
// which the tests never call.
package androidx.core.content

inline fun <reified T : Any> android.content.Context.getSystemService(): T? = null
