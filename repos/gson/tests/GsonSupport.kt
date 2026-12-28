// gson 2.15.0 — model classes, factories and adapters shared by the tests, and a warm-up that runs every tested
// call once outside the explored executions (it fills the JDK's per-class reflection and annotation caches, which
// would otherwise be filled during the first explored execution and differ on replay).
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.TypeAdapter
import com.google.gson.TypeAdapterFactory
import com.google.gson.annotations.JsonAdapter
import com.google.gson.reflect.TypeToken
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.Writer
import java.lang.reflect.Type

/**
 * A JsonWriter that writes nothing and only folds the tokens it receives into [sum]. The tests serialize through
 * `Gson.toJson(src, type, JsonWriter)` into it: the experimental checker records every memory access, and the
 * character-level work of a real JsonWriter (escaping, StringBuilder appends) made one execution take seconds.
 */
class SumWriter : JsonWriter(Writer.nullWriter()) {
    var sum = 0
    override fun beginArray(): JsonWriter { sum += 1; return this }
    override fun endArray(): JsonWriter { sum += 2; return this }
    override fun beginObject(): JsonWriter { sum += 3; return this }
    override fun endObject(): JsonWriter { sum += 4; return this }
    override fun name(name: String): JsonWriter { sum += 10 * name.length; return this }
    override fun value(value: String?): JsonWriter { sum += 100 * (value?.length ?: 0) + 5; return this }
    override fun value(value: Long): JsonWriter { sum += 1000 * value.toInt(); return this }
    override fun value(value: Number?): JsonWriter { sum += 1000 * (value?.toInt() ?: 0) + 6; return this }
    override fun nullValue(): JsonWriter { sum += 7; return this }
}

/** Serializes [src] as [type] into a [SumWriter] and returns its sum. */
fun Gson.sum(src: Any?, type: Type): Int = SumWriter().also { toJson(src, type, it) }.sum

// ---- GsonGetAdapterCycleTest: types whose adapters come from a user factory that asks Gson for the adapter of a
// type it depends on, exactly as ReflectiveTypeAdapterFactory.createBoundField does (context.getAdapter(fieldType)).

/** A self-referencing type: the adapter of [FNode] needs the adapter of [FNode]. */
class FNode(val v: Int, val next: FNode?)

/** Two mutually dependent types: the adapter of [FA] needs the one of [FB] and vice versa. */
class FA(val b: FB?)
class FB(val a: FA?)

/** Writes `[v, next]`; [next] is the adapter Gson returned while the adapter of FNode was being created. */
class FNodeAdapter(private val next: TypeAdapter<FNode>) : TypeAdapter<FNode>() {
    override fun write(out: JsonWriter, value: FNode?) {
        if (value == null) { out.nullValue(); return }
        out.beginArray(); out.value(value.v.toLong()); next.write(out, value.next); out.endArray()
    }
    override fun read(input: JsonReader): FNode? {
        if (input.peek() == JsonToken.NULL) { input.nextNull(); return null }
        input.beginArray(); val v = input.nextInt(); val n = next.read(input); input.endArray()
        return FNode(v, n)
    }
}

/** Writes `["a", b]`. */
class FAAdapter(private val b: TypeAdapter<FB>) : TypeAdapter<FA>() {
    override fun write(out: JsonWriter, value: FA?) {
        if (value == null) { out.nullValue(); return }
        out.beginArray(); out.value("a"); b.write(out, value.b); out.endArray()
    }
    override fun read(input: JsonReader): FA? = throw UnsupportedOperationException()
}

/** Writes `["b", a]`. */
class FBAdapter(private val a: TypeAdapter<FA>) : TypeAdapter<FB>() {
    override fun write(out: JsonWriter, value: FB?) {
        if (value == null) { out.nullValue(); return }
        out.beginArray(); out.value("b"); a.write(out, value.a); out.endArray()
    }
    override fun read(input: JsonReader): FB? = throw UnsupportedOperationException()
}

/** Creates the adapters of FNode, FA and FB; each asks Gson for the adapter of the type it depends on first. */
class CycleFactory : TypeAdapterFactory {
    @Suppress("UNCHECKED_CAST")
    override fun <T> create(gson: Gson, type: TypeToken<T>): TypeAdapter<T>? = when (type.rawType) {
        FNode::class.java -> FNodeAdapter(gson.getAdapter(FNode::class.java)) as TypeAdapter<T>
        FA::class.java -> FAAdapter(gson.getAdapter(FB::class.java)) as TypeAdapter<T>
        FB::class.java -> FBAdapter(gson.getAdapter(FA::class.java)) as TypeAdapter<T>
        else -> null
    }
}

// ---- GsonReflectiveCycleTest: plain classes serialized by ReflectiveTypeAdapterFactory, built by
// ConstructorConstructor (no-args constructor).

/** Self-referencing class: field `next` has the declaring type, so its adapter is a FutureTypeAdapter. */
class RNode() {
    var v: Int = 0
    var next: RNode? = null
    constructor(v: Int, next: RNode?) : this() { this.v = v; this.next = next }
}

/** Mutually referencing classes (the shape of gson issue 625). */
class RLeft() {
    var id: Int = 0
    var right: RRight? = null
    constructor(id: Int, right: RRight?) : this() { this.id = id; this.right = right }
}
class RRight() {
    var id: Int = 0
    var left: RLeft? = null
    constructor(id: Int, left: RLeft?) : this() { this.id = id; this.left = left }
}

// ---- JsonAdapterFactoryMapTest: a class annotated with a TypeAdapterFactory that delegates to the adapter Gson
// would otherwise use, through Gson.getDelegateAdapter(this, type) (the pattern of the getDelegateAdapter Javadoc).

/** Wraps the delegate adapter: writes `["w", <delegate JSON>]`. */
class WrappingFactory : TypeAdapterFactory {
    override fun <T> create(gson: Gson, type: TypeToken<T>): TypeAdapter<T> {
        val delegate = gson.getDelegateAdapter(this, type)
        return object : TypeAdapter<T>() {
            override fun write(out: JsonWriter, value: T?) {
                out.beginArray(); out.value("w"); delegate.write(out, value); out.endArray()
            }
            override fun read(input: JsonReader): T? {
                input.beginArray(); input.nextString(); val r = delegate.read(input); input.endArray()
                return r
            }
        }
    }
}

@JsonAdapter(WrappingFactory::class)
class Tagged() {
    var v: Int = 0
    constructor(v: Int) : this() { this.v = v }
}

// ---- TreeTypeAdapterLazyDelegateTest: a type with only a JsonDeserializer registered; serialization goes through
// TreeTypeAdapter's lazily created delegate, here a non-reflective adapter of a factory registered before it.

class Point(val x: Int, val y: Int)

/** Writes `[x, y]`. */
class PointAdapter : TypeAdapter<Point>() {
    override fun write(out: JsonWriter, value: Point?) {
        if (value == null) { out.nullValue(); return }
        out.beginArray(); out.value(value.x.toLong()); out.value(value.y.toLong()); out.endArray()
    }
    override fun read(input: JsonReader): Point? {
        input.beginArray(); val x = input.nextInt(); val y = input.nextInt(); input.endArray()
        return Point(x, y)
    }
}

class PointFactory : TypeAdapterFactory {
    @Suppress("UNCHECKED_CAST")
    override fun <T> create(gson: Gson, type: TypeToken<T>): TypeAdapter<T>? =
        if (type.rawType == Point::class.java) PointAdapter() as TypeAdapter<T> else null
}

/** Reads `{"x":..,"y":..}` from the tree. */
class PointDeserializer : JsonDeserializer<Point> {
    override fun deserialize(json: JsonElement, typeOfT: Type, context: JsonDeserializationContext): Point {
        val o = json.asJsonObject
        return Point(o.get("x").asInt, o.get("y").asInt)
    }
}

object GsonSupport {
    /** A Gson whose CycleFactory handles FNode, FA and FB. */
    fun cycleGson(): Gson = GsonBuilder().registerTypeAdapterFactory(CycleFactory()).create()

    /**
     * Point: PointFactory registered first, the deserializer second; GsonBuilder gives the later registration
     * precedence, so getAdapter(Point) is a TreeTypeAdapter whose delegate comes from PointFactory.
     */
    fun pointGson(): Gson = GsonBuilder()
        .registerTypeAdapterFactory(PointFactory())
        .registerTypeAdapter(Point::class.java, PointDeserializer())
        .create()

    const val NODE_JSON = "{\"v\":2,\"next\":{\"v\":3}}"
    const val TAGGED_JSON = "[\"w\",{\"v\":3}]"
    const val POINT_JSON = "{\"x\":2,\"y\":3}"

    /** A fresh JSON tree, built outside the explored code (in a test constructor) and only read inside it. */
    fun tree(json: String): JsonElement = JsonParser.parseString(json)

    init {
        val c = cycleGson()
        check(c.toJson(FNode(2, FNode(3, null)), FNode::class.java) == "[2,[3,null]]")
        check(c.toJson(FA(FB(FA(null))), FA::class.java) == "[\"a\",[\"b\",[\"a\",null]]]")
        check(c.toJson(FB(FA(FB(null))), FB::class.java) == "[\"b\",[\"a\",[\"b\",null]]]")

        for (g in listOf(Gson(), GsonBuilder().create())) {
            check(g.toJson(RNode(2, RNode(3, null))) == NODE_JSON)
            check(g.toJson(g.fromJson(NODE_JSON, RNode::class.java)) == NODE_JSON)
            check(g.toJson(RLeft(1, RRight(2, RLeft(3, null)))) == "{\"id\":1,\"right\":{\"id\":2,\"left\":{\"id\":3}}}")
            check(g.toJson(RRight(1, RLeft(2, RRight(3, null)))) == "{\"id\":1,\"left\":{\"id\":2,\"right\":{\"id\":3}}}")
            check(g.toJson(Tagged(2)) == "[\"w\",{\"v\":2}]")
            check(g.toJson(g.fromJson(TAGGED_JSON, Tagged::class.java)) == TAGGED_JSON)
            check(g.toJson(g.getDelegateAdapter(WrappingFactory(), TypeToken.get(Tagged::class.java))
                .toJsonTree(Tagged(4))) == "[\"w\",{\"v\":4}]")
        }

        check(c.sum(FNode(2, FNode(3, null)), FNode::class.java) == c.sum(FNode(2, FNode(3, null)), FNode::class.java))
        for (g in listOf(Gson(), GsonBuilder().create())) {
            check(g.sum(g.fromJson(tree(NODE_JSON), RNode::class.java), RNode::class.java) == g.sum(RNode(2, RNode(3, null)), RNode::class.java))
            check(g.sum(g.fromJson(tree(TAGGED_JSON), Tagged::class.java), Tagged::class.java) == g.sum(Tagged(3), Tagged::class.java))
            g.getDelegateAdapter(WrappingFactory(), TypeToken.get(Tagged::class.java)).write(SumWriter(), Tagged(4))
            g.sum(RLeft(1, RRight(2, RLeft(3, null))), RLeft::class.java)
            g.sum(RRight(1, RLeft(2, RRight(3, null))), RRight::class.java)
        }

        val p = pointGson()
        check(p.toJson(Point(2, 3)) == "[2,3]")
        check(p.fromJson(POINT_JSON, Point::class.java).let { it.x * 10 + it.y } == 23)
        check(p.fromJson(tree(POINT_JSON), Point::class.java).let { it.x * 10 + it.y } == 23)
        check(p.sum(Point(2, 3), Point::class.java) == 5003)
    }

    fun ensure() {}
}
