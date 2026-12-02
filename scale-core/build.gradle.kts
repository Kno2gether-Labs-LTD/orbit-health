plugins {
    kotlin("jvm")
}

kotlin { jvmToolchain(17) }

// Body-composition scales: the ScaleFamily / ScaleDriver contract and the open body-composition model. Pure JVM, like
// :ring-core, whose GATT types (GattProfile, RingTransport, RingAdvertisement) it reuses so the app's BLE transport
// serves rings and scales alike.
dependencies {
    api(project(":ring-core"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
