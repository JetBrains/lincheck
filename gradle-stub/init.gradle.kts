// Build glue for the JMM bug hunt (not part of Lincheck):
//  * substitutes a no-op stub for the unreachable `kotlinx.team.infra` plugin in the lincheck build;
//  * adds `hunterLibs`, which copies the Lincheck jar and its runtime classpath into one directory.
// -Dhunt.home=<kit root> (set by setup.sh); -Dhunt.libsDir overrides the output directory.
val huntHome = System.getProperty("hunt.home") ?: error("-Dhunt.home=<kit root> is required")
val stubDir = "$huntHome/gradle-stub/infra-stub"
val libsDir = System.getProperty("hunt.libsDir") ?: "$huntHome/lincheck-libs"

beforeSettings {
    if (rootDir.name == "lincheck" || rootDir.name == "lincheck-patched" || rootDir.name == "lincheck-src") {
        pluginManagement { includeBuild(stubDir) }
    }
}

allprojects {
    if (rootProject.name == "lincheck" && path == ":lincheck") {
        afterEvaluate {
            tasks.register<Copy>("hunterLibs") {
                dependsOn("jar")
                from(tasks.named("jar"))
                from(configurations.getByName("runtimeClasspath"))
                into(libsDir)
            }
        }
    }
}
