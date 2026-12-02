plugins {
    kotlin("jvm")
}

kotlin { jvmToolchain(17) }

// Renpho "55 AA" body-composition scales (e.g. ES-CS20M, device type 00049): codec, decoders and driver.
dependencies {
    api(project(":scale-core"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
