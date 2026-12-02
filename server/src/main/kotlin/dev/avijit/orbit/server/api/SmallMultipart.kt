package dev.avijit.orbit.server.api

import io.ktor.http.ContentType

/**
 * A minimal `multipart/form-data` reader for a body already read into memory with a size bound (the proof upload).
 * Ktor's own parser enforces its field limit from a background coroutine, which fails the whole call with a 500
 * instead of a clean 413, so small uploads are parsed here instead. Only each part's name and bytes are kept; the
 * first part of each name wins. Returns null for a malformed body.
 */
object SmallMultipart {
    private const val MAX_PARTS = 16
    private const val MAX_HEADER_BYTES = 4 * 1024

    /** The `boundary` parameter of a `multipart/form-data` content type, or null. */
    fun boundary(contentType: String): String? {
        val ct = try { ContentType.parse(contentType) } catch (e: Exception) { return null }
        if (!ct.match(ContentType.MultiPart.FormData)) return null
        return ct.parameter("boundary")?.trim('"')?.takeIf { it.length in 1..70 }
    }

    fun parse(body: ByteArray, boundary: String): Map<String, ByteArray>? {
        val delimiter = "--$boundary".toByteArray(Charsets.ISO_8859_1)
        val next = "\r\n--$boundary".toByteArray(Charsets.ISO_8859_1)
        val headEnd = "\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
        var i = indexOf(body, delimiter, 0).takeIf { it >= 0 } ?: return null
        i += delimiter.size
        val out = LinkedHashMap<String, ByteArray>()
        repeat(MAX_PARTS + 1) {
            if (startsWith(body, i, "--")) return out // the closing delimiter
            if (!startsWith(body, i, "\r\n")) return null
            i += 2
            val hEnd = indexOf(body, headEnd, i).takeIf { it >= 0 && it - i <= MAX_HEADER_BYTES } ?: return null
            val headers = String(body, i, hEnd - i, Charsets.UTF_8)
            val start = hEnd + headEnd.size
            val end = indexOf(body, next, start).takeIf { it >= 0 } ?: return null
            name(headers)?.let { n -> if (n !in out) out[n] = body.copyOfRange(start, end) }
            i = end + next.size
        }
        return null // too many parts
    }

    private fun name(headers: String): String? {
        val disposition = headers.split("\r\n").firstOrNull { it.startsWith("Content-Disposition:", ignoreCase = true) } ?: return null
        // Quoted (browsers, OkHttp) or a bare token (Ktor's client).
        val m = Regex("""(?:^|;)\s*name=(?:"([^"]{1,64})"|([A-Za-z0-9_.-]{1,64}))""").find(disposition.substringAfter(':')) ?: return null
        return m.groupValues[1].ifEmpty { m.groupValues[2] }
    }

    private fun startsWith(b: ByteArray, at: Int, s: String): Boolean =
        at + s.length <= b.size && s.indices.all { b[at + it] == s[it].code.toByte() }

    private fun indexOf(b: ByteArray, pat: ByteArray, from: Int): Int {
        if (pat.isEmpty()) return from
        val first = pat[0]
        var i = from
        val last = b.size - pat.size
        outer@ while (i <= last) {
            if (b[i] != first) { i++; continue }
            for (j in 1 until pat.size) if (b[i + j] != pat[j]) { i++; continue@outer }
            return i
        }
        return -1
    }
}
