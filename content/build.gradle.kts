plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

kotlin { jvmToolchain(17) }

// Content packs: the exercise catalogue, programme and meal templates, media manifest and storefront, as data. Pure
// JVM so the app, Orbit Server and :coach-engine share one model. No user data ever lives in a pack.
dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    // StarterPackTest reads the generated starter pack, proving the Python builder and Models.kt agree.
    val starter = rootProject.file("app/src/main/assets/content/starter.json")
    // Absent in the server's Docker build context (only main sources are copied); tests don't run there.
    if (starter.exists()) inputs.file(starter)
    systemProperty("orbit.starterPack", starter.absolutePath)
    // The curated equipment list; the module's resource copy must match it (absent in the Docker build context).
    systemProperty("orbit.equipmentJson", rootProject.file("tools/equipment.json").absolutePath)
}
