package dev.avijit.orbithealth.ftms

import java.io.ByteArrayOutputStream

/** A frame: u16 flags, then the fields [body] writes (little-endian). */
fun buildFrame(flags: Int, body: FrameWriter.() -> Unit): ByteArray =
    FrameWriter().apply { u16(flags); body() }.bytes()

class FrameWriter {
    private val out = ByteArrayOutputStream()
    fun u8(v: Int) = out.write(v and 0xFF)
    fun u16(v: Int) { u8(v); u8(v shr 8) }
    fun s16(v: Int) = u16(v and 0xFFFF)
    fun u24(v: Int) { u16(v); u8(v shr 16) }
    fun bytes(): ByteArray = out.toByteArray()
}

/**
 * The live control test of 21 Nov (FINDINGS §9), as synthetic fixtures: timing, characteristic and frame bytes only.
 * No device address or name is kept.
 */
object Replay {
    data class Event(val t: Double, val kind: String, val uuid: String?, val hex: String) {
        val bytes: ByteArray get() = hex.hexBytes()
    }

    private val line = Regex(""""t": ([0-9.]+), "kind": "(\w+)"(?:, "uuid": "(\w+)", "hex": "(\w*)")?""")

    fun load(): List<Event> {
        val text = Replay::class.java.getResource("/fixtures/control_session.jsonl")!!.readText()
        return text.lines().filter { it.isNotBlank() }.map { l ->
            val m = line.find(l) ?: error("bad fixture line: $l")
            Event(m.groupValues[1].toDouble(), m.groupValues[2], m.groupValues[3].ifEmpty { null }, m.groupValues[4])
        }
    }
}
