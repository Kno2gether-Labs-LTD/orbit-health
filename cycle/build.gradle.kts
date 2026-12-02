plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

kotlin { jvmToolchain(17) }

// Period estimates and "talk to your GP" prompts. Pure JVM and deterministic, never AI. Phone only: Orbit Server never
// holds cycle data, so this module stays out of its build (and its Dockerfile).
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation("junit:junit:4.13.2")
}
