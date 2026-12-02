plugins {
    kotlin("jvm")
}

kotlin { jvmToolchain(17) }

// Bluetooth Fitness Machine Service (FTMS, 0x1826): frame parsers, command encoders, the session accumulator and the
// labelled estimates. Pure JVM with no dependencies, like :ble-profiles. Treadmill first; indoor bike, cross-trainer
// and rower data parsers slot in beside TreadmillDataParser (see MachineDataParser).
dependencies {
    testImplementation("junit:junit:4.13.2")
}
