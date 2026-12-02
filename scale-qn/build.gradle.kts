plugins {
    kotlin("jvm")
}

kotlin { jvmToolchain(17) }

// QN ("Qingniu"/Yolanda) connected scales, used by other Renpho and QN-chip scales: codec, decoders and driver.
// Experimental: written from protocol notes and synthetic frames only, never tried on real hardware.
dependencies {
    api(project(":scale-core"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
