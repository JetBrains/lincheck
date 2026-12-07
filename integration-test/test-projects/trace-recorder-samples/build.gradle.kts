import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    // Keep equal to lincheck's `kotlinVersion`: the trace goldens depend on the compiler's bytecode.
    kotlin("jvm") version "2.2.0"
}

group = "org.examples"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")
    testImplementation(kotlin("test"))
    testImplementation(kotlin("reflect"))
}

tasks.test {
    useJUnitPlatform()
}

kotlin {
    jvmToolchain(17)
}

tasks.withType<KotlinCompile> {
    compilerOptions.freeCompilerArgs.add("-Xcontext-parameters")
}
