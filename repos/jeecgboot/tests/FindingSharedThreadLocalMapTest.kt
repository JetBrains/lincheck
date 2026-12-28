// jeecgboot/JeecgBoot @ 909c804 — org.jeecg.config.mybatis.ThreadLocalDataHelper, the "thread-local" store behind
// @DynamicTable: every thread's ThreadLocal points at one static ConcurrentHashMap, so two concurrent requests see
// (and clear) each other's dynamic table name and version.
import org.jeecg.config.mybatis.ThreadLocalDataHelper
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSharedThreadLocalMapTest {
    init {
        // The store is static: start every execution from an empty map (ThreadLocalDataHelper.java:56-59).
        ThreadLocalDataHelper.clear()
    }

    /**
     * One request to a controller method annotated `@DynamicTable("sys_role_index")`:
     * `DynamicTableAspect.around` (DynamicTableAspect.java:43-51) stores the `X-Version` header and the table name,
     * proceeds into a mapper call whose SQL names `sys_role_index`, and clears the store; during the call the table-name
     * handler of `MybatisPlusSaasConfig` (lines 144-157) resolves the table. A Vue 3 client sends `X-Version: v3`,
     * a Vue 2 client sends no header. Returns the table the SQL is sent to.
     */
    @Operation
    fun request(vue3: Boolean): String {
        val version: String? = if (vue3) "v3" else null
        ThreadLocalDataHelper.put(VERSION, version)
        ThreadLocalDataHelper.put(DYNAMIC_TABLE_NAME, TABLE)
        val resolved = resolveTableName(TABLE)
        ThreadLocalDataHelper.clear()
        return resolved
    }

    // MybatisPlusSaasConfig.dynamicTableNameInnerInterceptor's handler, lines 146-157, with ObjectUtil.isNotEmpty
    // spelled out for the two value types it sees here (String and null).
    private fun resolveTableName(tableName: String): String {
        val dynamicTableName: String? = ThreadLocalDataHelper.get(DYNAMIC_TABLE_NAME)
        if (dynamicTableName != null && dynamicTableName.isNotEmpty() && dynamicTableName == tableName) {
            val version: Any? = ThreadLocalDataHelper.get(VERSION)
            if (version != null && version != "") {
                return tableName + "_" + version
            }
        }
        return tableName
    }

    // A Vue 3 and a Vue 2 client call the same @DynamicTable endpoint at the same time.
    // Sequentially the Vue 3 request always reads sys_role_index_v3 and the Vue 2 request sys_role_index.
    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingSharedThreadLocalMapTest::request, true) }
                    thread { actor(FindingSharedThreadLocalMapTest::request, false) }
                }
                post { actor(FindingSharedThreadLocalMapTest::request, true) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // CommonConstant.java:421 and 426 (and VERSION_V3 = "v3", line 423); DynamicTableConstant.SYS_ROLE_INDEX
        // (DynamicTableConstant.java:15) is the table of the (commented-out)
        // @DynamicTable uses in SysRoleIndexController and SysPermissionController.
        const val VERSION = "X-Version"
        const val DYNAMIC_TABLE_NAME = "DYNAMIC_TABLE_NAME"
        const val TABLE = "sys_role_index"

        init {
            // Class initialisation of the store and of hutool's ObjectUtil outside the analysed executions.
            ThreadLocalDataHelper.put(VERSION, "warm-up")
            ThreadLocalDataHelper.get<Any>(VERSION)
            ThreadLocalDataHelper.clear()
        }
    }
}
