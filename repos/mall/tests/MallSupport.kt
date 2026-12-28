// macrozheng/mall @ dcaa93b — fakes shared by the DynamicSecurityMetadataSource tests.
// The class under test is the upstream mall-security file, compiled unmodified (java-src/).
// Its collaborators are replaced by the smallest fakes that keep its behaviour: the resource table
// (a database in the application) and the DynamicSecurityService bean of mall-admin.
import com.macro.mall.security.component.DynamicSecurityMetadataSource
import com.macro.mall.security.component.DynamicSecurityService
import org.springframework.security.access.ConfigAttribute
import org.springframework.security.access.SecurityConfig
import java.util.concurrent.ConcurrentHashMap

/** The URL pattern of the only resource: it matches every path. */
const val ALL_PATHS = "/**"

/**
 * The `ums_resource` table with one row: resource 1, URL pattern [ALL_PATHS], whose name the tests change.
 * A write is a committed transaction.
 *
 * One pattern that matches every path keeps the test small: for a pattern with a literal segment such as
 * "/brand/" + "**", `AntPathMatcher` (created anew by every call of `getConfigAttributesWithPath`, line 46)
 * compiles a regular expression for the segment on every call, which made every checker time out.
 */
class FakeResourceTable {
    @Volatile var name: String = "r1"
}

/**
 * Mirrors mall-admin `MallSecurityConfig.dynamicSecurityService()` (MallSecurityConfig.java:36-47):
 * every call reads all resources and returns a fresh `ConcurrentHashMap` from URL pattern to "id:name".
 */
class FakeDynamicSecurityService(private val table: FakeResourceTable) : DynamicSecurityService {
    override fun loadDataSource(): MutableMap<String, ConfigAttribute> {
        val map = ConcurrentHashMap<String, ConfigAttribute>()
        map.put(ALL_PATHS, SecurityConfig(StringBuilder().append("1:").append(table.name).toString()))
        return map
    }
}

/**
 * The beans of the admin backend that take part: the `DynamicSecurityMetadataSource` singleton
 * (CommonSecurityConfig.java:49-53), its callers `DynamicAuthorizationManager.check` (line 55, every request)
 * and `UmsResourceController.update` (lines 48-49), and the resource table behind them.
 */
class AdminBackend {
    private val table = FakeResourceTable()
    private val source = DynamicSecurityMetadataSource()

    init {
        // Spring's @Autowired field injection (DynamicSecurityMetadataSource.java:21-22).
        val field = DynamicSecurityMetadataSource::class.java.getDeclaredField("dynamicSecurityService")
        field.isAccessible = true
        field.set(source, FakeDynamicSecurityService(table))
        // The rules live in a static field (line 20). Start every instance from the same state: startup
        // (@PostConstruct load), one request, then a resource change, which leaves the static map null.
        source.loadDataSource()
        source.getConfigAttributesWithPath("/brand/list")
        source.clearDataSource()
    }

    /**
     * The rules that `DynamicAuthorizationManager.check` gets for [path] (DynamicAuthorizationManager.java:55):
     * the attributes joined by commas, "" for none, or the exception the call throws.
     */
    fun rulesFor(path: String): String {
        try {
            val list = source.getConfigAttributesWithPath(path)
            val sb = StringBuilder()
            for (i in 0 until list.size) {
                if (i > 0) sb.append(',')
                val attribute = list.get(i)
                sb.append(if (attribute == null) "null" else attribute.attribute)
            }
            return sb.toString()
        } catch (e: NullPointerException) {
            return "NullPointerException"
        }
    }

    /**
     * `POST /resource/update/1`: the authorization check of the request, then `UmsResourceController.update`
     * (lines 48-49: the database update, then `clearDataSource()`). Returns "ok", "denied: <rules>" when the
     * check gets no rule (`DynamicAuthorizationManager` then denies, lines 63-69) or throws, or the exception
     * that `clearDataSource()` throws.
     */
    fun updateResource(name: String): String {
        val rules = rulesFor("/resource/update/1")
        if (rules.length < 2 || rules[0] != '1' || rules[1] != ':') return StringBuilder().append("denied: ").append(rules).toString()
        table.name = name
        try {
            source.clearDataSource()
        } catch (e: NullPointerException) {
            return "NullPointerException"
        }
        return "ok"
    }

    /** A request whose result the test does not check: it only (re)loads the rules. */
    fun touch() {
        rulesFor("/brand/list")
    }
}
