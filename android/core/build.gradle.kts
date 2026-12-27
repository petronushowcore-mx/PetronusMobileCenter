// :core - pure Kotlin/JVM: MCC command layer, Termux command model, bridge JSON parsing, ports (extension points).
// No Android dependency, so the unit tests run on any JVM.
plugins { id("org.jetbrains.kotlin.jvm") }
kotlin { jvmToolchain(17) }
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    // Argon2id (RFC 9106) uses the Bouncy Castle lightweight API (bcprov-jdk18on, MIT).
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    testImplementation("junit:junit:4.13.2")
    // Tests import kotlin.test. Use the JUnit 4 variant matching Kotlin plugin 2.0.21.
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
tasks.test { systemProperty("mcc.projectDir", rootDir.absolutePath) }
