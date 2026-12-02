package dev.avijit.orbit.server.api

import dev.avijit.orbit.server.content.BadMediaPath
import dev.avijit.orbit.server.content.ContentStore
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path

/**
 * Device-authenticated content-pack endpoints (each also answers under `/api/v1/...`). Packs hold no user data.
 *
 * - `GET /v1/content/manifest` → the current pack's `manifest.json` ([dev.avijit.orbithealth.content.ContentPack]) with
 *   an `ETag` that hashes the manifest (a forced re-import of the same version gets a new one); `If-None-Match` with
 *   that tag → 304. 404 `no_content` before any `content import`.
 * - `GET /v1/content/media/{path}` → a file from the current pack's `media/` directory: a manifest path
 *   `media/x.mp4` is fetched as `/v1/content/media/x.mp4`. Single byte ranges (`Range: bytes=a-b`, `a-`, `-n`) get
 *   206 with `Content-Range`; an unsatisfiable range is 416. Traversal (`..`, backslashes, absolute paths) is 400
 *   `bad_path`; a missing file is 404 `not_found`.
 */
fun Route.contentRoutes(content: ContentStore) {
    for (prefix in listOf("/v1", "/api/v1")) {
        get("$prefix/content/manifest") { manifest(content) }
        get("$prefix/content/media/{path...}") { media(content) }
    }
}

private suspend fun RoutingContext.manifest(content: ContentStore) {
    val (bytes, etag) = content.manifestWithTag() ?: throw ApiError(HttpStatusCode.NotFound, "no_content")
    call.response.header(HttpHeaders.ETag, etag)
    call.response.header(HttpHeaders.CacheControl, "no-cache")
    val inm = call.request.headers[HttpHeaders.IfNoneMatch]
    if (inm != null && inm.split(',').map { it.trim().removePrefix("W/") }.any { it == etag || it == "*" }) {
        call.respond(HttpStatusCode.NotModified)
        return
    }
    call.respondBytes(bytes, ContentType.Application.Json)
}

private suspend fun RoutingContext.media(content: ContentStore) {
    val path = call.parameters.getAll("path").orEmpty().joinToString("/")
    val file = try {
        content.mediaFile(path)
    } catch (e: BadMediaPath) {
        throw ApiError(HttpStatusCode.BadRequest, "bad_path")
    } ?: throw ApiError(HttpStatusCode.NotFound, "not_found")
    val size = Files.size(file)
    val type = contentTypeOf(file)
    call.response.header(HttpHeaders.AcceptRanges, "bytes")
    when (val range = call.request.headers[HttpHeaders.Range]?.let { parseRange(it, size) }) {
        null -> call.respond(FileSlice(file, 0, size, type, HttpStatusCode.OK))
        ByteRange.Unsatisfiable -> {
            call.response.header(HttpHeaders.ContentRange, "bytes */$size")
            call.respond(HttpStatusCode.RequestedRangeNotSatisfiable)
        }
        is ByteRange.Slice -> {
            call.response.header(HttpHeaders.ContentRange, "bytes ${range.first}-${range.last}/$size")
            call.respond(FileSlice(file, range.first, range.last - range.first + 1, type, HttpStatusCode.PartialContent))
        }
    }
}

internal sealed interface ByteRange {
    /** Inclusive [first]..[last], both inside the file. */
    data class Slice(val first: Long, val last: Long) : ByteRange
    data object Unsatisfiable : ByteRange
}

/**
 * One `bytes=` range of a [size]-byte file; [ByteRange.Unsatisfiable] when it starts past the end; null for anything
 * else (multiple ranges, other units, junk), which is served whole (allowed by RFC 9110).
 */
internal fun parseRange(header: String, size: Long): ByteRange? {
    val spec = header.trim().takeIf { it.startsWith("bytes=") }?.removePrefix("bytes=")?.trim() ?: return null
    if (',' in spec) return null
    val dash = spec.indexOf('-').takeIf { it >= 0 } ?: return null
    val a = spec.substring(0, dash).trim()
    val b = spec.substring(dash + 1).trim()
    return when {
        a.isEmpty() -> {
            val n = b.toLongOrNull()?.takeIf { it > 0 } ?: return null
            if (size == 0L) ByteRange.Unsatisfiable else ByteRange.Slice(size - minOf(n, size), size - 1)
        }
        else -> {
            val start = a.toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val end = if (b.isEmpty()) size - 1 else b.toLongOrNull()?.takeIf { it >= start } ?: return null
            if (start >= size) ByteRange.Unsatisfiable else ByteRange.Slice(start, minOf(end, size - 1))
        }
    }
}

private fun contentTypeOf(file: Path): ContentType = when (file.fileName.toString().substringAfterLast('.', "").lowercase()) {
    "mp4" -> ContentType.Video.MP4
    "jpg", "jpeg" -> ContentType.Image.JPEG
    "png" -> ContentType.Image.PNG
    "webp" -> ContentType("image", "webp")
    "json" -> ContentType.Application.Json
    else -> ContentType.Application.OctetStream
}

/** [length] bytes of [file] from [offset], streamed in 64 KB chunks. */
private class FileSlice(
    private val file: Path,
    private val offset: Long,
    private val length: Long,
    override val contentType: ContentType,
    override val status: HttpStatusCode,
) : OutgoingContent.WriteChannelContent() {
    override val contentLength: Long get() = length

    override suspend fun writeTo(channel: ByteWriteChannel) {
        val buf = ByteArray(64 * 1024)
        RandomAccessFile(file.toFile(), "r").use { raf ->
            raf.seek(offset)
            var left = length
            while (left > 0) {
                val n = withContext(Dispatchers.IO) { raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt()) }
                if (n < 0) break
                channel.writeFully(buf, 0, n)
                left -= n
            }
        }
    }
}
