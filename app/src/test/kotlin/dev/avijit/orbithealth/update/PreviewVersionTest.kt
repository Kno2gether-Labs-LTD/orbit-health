package dev.avijit.orbithealth.update

import org.junit.Assert.assertEquals
import org.junit.Test

/** The 0.10.0-preview build's own version name in the update check (BuildConfig.VERSION_NAME is the current version). */
class PreviewVersionTest {
    private fun release(v: SemVer) = ReleaseInfo("v$v", v, "Orbit Health $v", "", "https://example.org/r", "https://example.org/a.apk", 1, "https://example.org/a.apk.sha256")

    @Test fun thePreviewNameParsesAsAPreRelease() {
        assertEquals(SemVer(0, 10, 0, "preview"), SemVer.parse("0.10.0-preview"))
    }

    @Test fun noOlderReleaseIsOfferedAndTheFullReleaseIs() {
        assertEquals(UpdateDecision.UpToDate, UpdateDecision.of(release(SemVer(0, 9, 0)), "0.10.0-preview"))
        assertEquals(UpdateDecision.UpToDate, UpdateDecision.of(release(SemVer(0, 9, 9)), "0.10.0-preview"))
        val full = release(SemVer(0, 10, 0))
        assertEquals(UpdateDecision.Available(full), UpdateDecision.of(full, "0.10.0-preview"))
    }
}
