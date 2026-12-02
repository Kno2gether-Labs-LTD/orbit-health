package dev.avijit.orbithealth.ui.coach

import dev.avijit.orbithealth.coach.platform.InsightEvent
import dev.avijit.orbithealth.sync.InsightEventDto
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** You › Coach › Your record: grouped by ISO week, exported in the wire shape (Task A4). */
class RecordMathTest {
    private fun e(uid: String, at: String, kind: String) = InsightEvent(uid, Instant.parse(at), kind, "PARTNER", mapOf("n" to "1"))

    @Test fun eventsGroupByIsoWeekNewestFirstAndExportAsTheWireShape() {
        val events = listOf(
            e("a", "2026-11-22T23:30:00Z", InsightEventDto.MISS), // Sunday: the week of 16 Nov
            e("b", "2026-11-23T00:10:00Z", InsightEventDto.MISS), // Monday: a new week
            e("c", "2026-11-24T08:00:00Z", InsightEventDto.CHECK_IN),
        )
        val weeks = RecordMath.weeks(events, ZoneOffset.UTC)
        assertEquals(listOf(LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 16)), weeks.map { it.first })
        assertEquals(mapOf(InsightEventDto.CHECK_IN to 1, InsightEventDto.MISS to 1), weeks.first().second)
        val back = Json.decodeFromString(ListSerializer(InsightEventDto.serializer()), RecordMath.export(events))
        assertEquals(listOf("a", "b", "c"), back.map { it.uid })
        assertEquals("PARTNER", back.first().mode)
    }
}

class RecordExportFileTest {
    @Test fun theExportIsAJsonFileInTheCachesExportsFolder() {
        val dir = java.nio.file.Files.createTempDirectory("rec").toFile()
        val f = RecordMath.writeExport(dir, listOf(InsightEvent("a", Instant.parse("2026-11-23T08:00:00Z"), InsightEventDto.CHECK_IN, "GUIDE", emptyMap())))
        assertEquals("exports", f.parentFile.name)
        assertEquals(listOf("a"), Json.decodeFromString(ListSerializer(InsightEventDto.serializer()), f.readText()).map { it.uid })
        dir.deleteRecursively()
    }
}
