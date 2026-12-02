plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

kotlin { jvmToolchain(17) }

// The on-phone coach: profile, kit and limits, exercise eligibility, programme building, today's plan, progression
// and proposals (validate, apply, undo). Pure JVM and deterministic, so Orbit Server can reuse the same rules for its
// no-model fallback. The user's goal and activity types live here too (package dev.avijit.orbithealth.coach).
dependencies {
    api(project(":content"))
    // UserProfile and Sex (height, weight, age) shared with the ring and scale modules.
    api(project(":ring-core"))
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    // Tests run the engine over the real starter pack (Review Focus 1: a bodyweight-only kit still gets a full week).
    val starter = rootProject.file("app/src/main/assets/content/starter.json")
    // Absent in the server's Docker build context (only main sources are copied); tests don't run there.
    if (starter.exists()) inputs.file(starter)
    systemProperty("orbit.starterPack", starter.absolutePath)
}
