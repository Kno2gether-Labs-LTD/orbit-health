package dev.avijit.orbithealth.server

import dev.avijit.orbithealth.content.ContentSource
import dev.avijit.orbithealth.content.ManifestResult
import java.io.File

/** Content packs from the paired Orbit Server, with this phone's device token over its pinned (or public-CA) client. */
class ServerContentSource(private val client: ServerClient) : ContentSource {
    override suspend fun manifest(etag: String?): ManifestResult = client.contentManifest(etag)
    override suspend fun media(path: String, out: File, maxBytes: Long) = client.contentMedia(path, out, maxBytes)
}
