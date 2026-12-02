package dev.avijit.orbithealth.renpho55

/**
 * Turns notification payloads back into whole 55AA frames. Two kinds of split are handled:
 * - AD / AE / AF fragments ([Fragments55]), grouped by group id and ordered by "fragments left";
 * - a frame simply cut across notifications, rebuilt from the length in its header.
 * Bytes before a `55 AA` header are skipped; frames with a bad checksum are dropped (and counted) and the search
 * resumes just after their header, so one corrupted frame never swallows the next. One instance per connection.
 */
class Reassembler55(private val maxPayload: Int = 512) {
    private var pending = ByteArray(0)
    /** Open AD/AE/AF groups by id, oldest first; bounded by [MAX_OPEN_GROUPS], each by its frame size. */
    private val groups = LinkedHashMap<Int, Group>()

    companion object {
        /** A real scale interleaves at most a couple of records; more open groups than this is a misbehaving peer. */
        const val MAX_OPEN_GROUPS = 4
    }

    /** Frames dropped for a bad checksum so far. */
    var badChecksums = 0
        private set

    /** Feeds one notification; returns every frame it completed (often none or one). */
    fun feed(packet: ByteArray): List<ByteArray> {
        if (packet.isEmpty()) return emptyList()
        val midFrame = pending.size >= 2 && pending.u8(0) == Frame55.HEAD0 && pending.u8(1) == Frame55.HEAD1
        if (!midFrame && packet.size >= 3 && Fragments55.isMarker(packet.u8(0))) {
            val whole = fragment(packet) ?: return emptyList()
            return stream(whole)
        }
        return stream(packet)
    }

    /** Fragment groups dropped so far (orphan parts, oversized groups, evicted groups). */
    var droppedFragments = 0
        private set

    /** Open fragment groups (tests). */
    val openGroups: Int get() = groups.size

    /** Drops every buffered byte and open group (call on disconnect). */
    fun reset() {
        pending = ByteArray(0)
        groups.clear()
    }

    private fun fragment(p: ByteArray): ByteArray? {
        val group = p.u8(1)
        val left = p.u8(2)
        if (p.u8(0) == Fragments55.FIRST) {
            val size = left + 1
            groups.remove(group) // a new frame reuses the id: drop any stale parts
            if (size > maxParts) { droppedFragments++; return null }
            while (groups.size >= MAX_OPEN_GROUPS) {
                groups.remove(groups.keys.first()) // oldest first (insertion order)
                droppedFragments++
            }
            groups[group] = Group(size)
        }
        // AE / AF only join a group whose AD arrived first; anything else is an orphan.
        val g = groups[group] ?: run { droppedFragments++; return null }
        g.parts += p
        g.bytes += p.size - 3
        if (g.parts.size > g.size || g.bytes > maxFrameBytes) {
            groups.remove(group)
            droppedFragments++
            return null
        }
        if (g.parts.size < g.size) return null
        groups.remove(group)
        val ordered = g.parts.sortedByDescending { it.u8(2) }
        return ordered.fold(ByteArray(0)) { acc, part -> acc + part.copyOfRange(3, part.size) }
    }

    private class Group(val size: Int) {
        val parts = mutableListOf<ByteArray>()
        var bytes = 0
    }

    /** The largest frame a group may rebuild, and how many 17-byte parts that takes. */
    private val maxFrameBytes = Frame55.HEADER_LEN + maxPayload + 1
    private val maxParts = (maxFrameBytes + Fragments55.CHUNK - 1) / Fragments55.CHUNK

    private fun stream(bytes: ByteArray): List<ByteArray> {
        pending += bytes
        val out = mutableListOf<ByteArray>()
        while (true) {
            val start = headerIndex()
            if (start < 0) {
                // Keep a trailing 0x55: it may be the first half of a header.
                pending = if (pending.isNotEmpty() && pending.u8(pending.size - 1) == Frame55.HEAD0) byteArrayOf(Frame55.HEAD0.toByte()) else ByteArray(0)
                break
            }
            if (start > 0) pending = pending.copyOfRange(start, pending.size)
            if (pending.size < Frame55.HEADER_LEN) break
            val len = pending.u16(3)
            if (len > maxPayload) { pending = pending.copyOfRange(2, pending.size); continue }
            val total = Frame55.HEADER_LEN + len + 1
            if (pending.size < total) break
            val frame = pending.copyOfRange(0, total)
            if (Frame55.isValid(frame)) {
                out += frame
                pending = pending.copyOfRange(total, pending.size)
            } else {
                badChecksums++
                pending = pending.copyOfRange(2, pending.size)
            }
        }
        return out
    }

    private fun headerIndex(): Int {
        for (i in 0 until pending.size - 1) if (pending.u8(i) == Frame55.HEAD0 && pending.u8(i + 1) == Frame55.HEAD1) return i
        return -1
    }
}
