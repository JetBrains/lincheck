// Shared helpers of the jadx tests: constant names and code strings, so that no string is built inside the
// analysed code of the tests themselves.
import jadx.api.plugins.input.data.attributes.IJadxAttrType
import jadx.api.plugins.input.data.attributes.IJadxAttribute

/** Class name of key [c], without a package (no concatenation inside `ClassInfo`'s name splitting). */
internal fun clsName(c: Int): String = when (c) {
    2 -> "C2"
    3 -> "C3"
    else -> "C0"
}

/** Raw class name used as a code-cache key. */
internal fun clsKey(c: Int): String = when (c) {
    2 -> "p.C2"
    3 -> "p.C3"
    else -> "p.C0"
}

/** Decompiled code of version [v]. */
internal fun code(v: Int): String = when (v) {
    0 -> "v0"
    1 -> "v1"
    2 -> "v2"
    else -> "v?"
}

/** A minimal jadx attribute: jadx attaches its own attributes to nodes in the same way. */
class TestAttr(private val type: IJadxAttrType<TestAttr>) : IJadxAttribute {
    override fun getAttrType(): IJadxAttrType<TestAttr> = type
}
