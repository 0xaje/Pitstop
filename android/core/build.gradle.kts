import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pitstop core: OpenUI Lang (official com.openui:openui-lang parser) + the driver-safety compiler.
// Pure Kotlin, no Android, so every safety rule is unit-tested on the JVM.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        optIn.add("com.openui.lang.OpenUIInternalApi")
    }
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api("com.openui:openui-lang:1.3.0")
    testImplementation(kotlin("test"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // Tests load the same library spec the server exports.
    systemProperty("pitstop.spec", rootDir.resolve("../shared/pitstop.spec.json").canonicalPath)
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
