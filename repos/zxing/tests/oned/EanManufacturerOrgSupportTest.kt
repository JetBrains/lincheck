// ZXing core 3.5.4 — com.google.zxing.oned.EANManufacturerOrgSupport, the GS1 prefix table behind the country
// metadata of EAN-13/UPC-A results (UPCEANReader.java:238). Lazy initialisation: lookupCountryIdentifier() calls the
// synchronized initIfNeeded(), which fills two plain ArrayLists (106 ranges) when they are empty, and then reads
// the lists without the lock (EANManufacturerOrgSupport.java:35-62). The class is package-private.
// No operation runs before the parallel part, so the first lookups race on the initialisation.
package com.google.zxing.oned

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "code", gen = IntGen::class, conf = "0:2")
class EanManufacturerOrgSupportTest {
    private val support = EANManufacturerOrgSupport()

    /** Product codes with the prefixes 001 (US/CA, first range), 300 (FR, fourth) and 380 (BG, fifth). */
    @Operation fun lookup(@Param(name = "code") k: Int): String? = support.lookupCountryIdentifier(
        when (k) {
            0 -> "0012345678905"
            1 -> "3001234567891"
            else -> "3801234567892"
        }
    )

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
            addCustomScenario {
                parallel {
                    thread { actor(EanManufacturerOrgSupportTest::lookup, 0) }
                    thread { actor(EanManufacturerOrgSupportTest::lookup, 2) }
                }
                post { actor(EanManufacturerOrgSupportTest::lookup, 1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
