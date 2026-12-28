plugins { `java-gradle-plugin` }
repositories { mavenCentral() }
gradlePlugin {
    plugins {
        create("infra") {
            id = "kotlinx.team.infra"
            implementationClass = "stub.InfraStubPlugin"
        }
    }
}
