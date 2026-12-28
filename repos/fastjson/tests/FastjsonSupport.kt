// fastjson 1.2.84 — helpers shared by the tests: the bean whose serializer and deserializer are tested, the bean
// descriptions they are built from (built once, as SerializeConfig/ParserConfig do before they cache a serializer),
// and a warm-up that loads, initialises and runs every tested call once outside the explored executions.
import com.alibaba.fastjson.JSONPath
import com.alibaba.fastjson.parser.ParserConfig
import com.alibaba.fastjson.parser.deserializer.JavaBeanDeserializer
import com.alibaba.fastjson.serializer.JavaBeanSerializer
import com.alibaba.fastjson.serializer.SerializeBeanInfo
import com.alibaba.fastjson.util.IdentityHashMap
import com.alibaba.fastjson.util.JavaBeanInfo
import com.alibaba.fastjson.util.TypeUtils

/** A bean with two properties; sorted by name, `id` is field 0 and `userName` is field 1. */
class User {
    var id: Int = 0
    var userName: String? = null
}

/** A bean with one property: the smallest serializer, so that the classic checker reaches deeper interleavings. */
class Tag {
    var id: Int = 0
}

object Fj {
    /** The description `SerializeConfig.createJavaBeanSerializer(User.class)` builds its serializer from. */
    @JvmField val serializeInfo: SerializeBeanInfo = TypeUtils.buildBeanInfo(User::class.java, null, null)

    /** The same for [Tag]. */
    @JvmField val tagInfo: SerializeBeanInfo = TypeUtils.buildBeanInfo(Tag::class.java, null, null)

    /** The description `ParserConfig.createJavaBeanDeserializer(User.class, User.class)` builds its deserializer from. */
    @JvmField val beanInfo: JavaBeanInfo = JavaBeanInfo.build(User::class.java, User::class.java, null)

    @JvmField val parserConfig: ParserConfig = ParserConfig.getGlobalInstance()

    /** Property names looked up by hash in the serializer tests: two fields, a snake-case alias, a miss. */
    fun serializerName(k: Int): String = when (k) {
        0 -> "id"
        1 -> "userName"
        2 -> "user_name"
        else -> "x"
    }

    /** JSON keys for `smartMatch`: snake case of `userName`, upper case of `id`, a miss. */
    fun smartKey(k: Int): String = when (k) {
        0 -> "user_name"
        1 -> "ID"
        else -> "x"
    }

    init {
        val ser = JavaBeanSerializer(serializeInfo)
        for (k in 0..3) ser.getFieldSerializer(TypeUtils.fnv1a_64(serializerName(k)))
        val tagSer = JavaBeanSerializer(tagInfo)
        tagSer.getFieldSerializer(TypeUtils.fnv1a_64("id")); tagSer.getFieldSerializer(TypeUtils.fnv1a_64("Id"))

        val deser = JavaBeanDeserializer(parserConfig, beanInfo)
        for (k in 0..2) deser.smartMatch(smartKey(k))
        for (k in 0..3) deser.getFieldDeserializer(TypeUtils.fnv1a_64(serializerName(k)))

        val map = java.util.HashMap<String, Any>()
        map["a"] = 2
        val path = JSONPath("$.a")
        check(path.eval(map) == 2 && path.contains(map))

        val ihm = IdentityHashMap<Any, Int>(1)
        val key = Any()
        ihm.put(key, 2); ihm.get(key); ihm.get(Any())
    }

    fun ensure() {}
}
