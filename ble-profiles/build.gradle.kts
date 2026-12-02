plugins {
    kotlin("jvm")
}

kotlin { jvmToolchain(17) }

// Standard Bluetooth SIG profiles (Heart Rate 0x180D, Weight Scale 0x181D, Blood Pressure 0x1810): spec parsers and
// the device families that let a standard strap, scale or cuff pair beside the ring and the vendor scales. Pure JVM;
// reuses :ring-core's GATT types and :scale-core's ScaleFamily so the app's BLE transport serves them all.
dependencies {
    api(project(":scale-core"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
