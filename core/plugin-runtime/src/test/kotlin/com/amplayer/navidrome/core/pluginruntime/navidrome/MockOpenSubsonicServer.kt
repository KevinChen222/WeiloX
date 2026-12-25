package com.amplayer.navidrome.core.pluginruntime.navidrome

import java.io.Closeable
import java.net.InetAddress
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

/**
 * Reusable stateful OpenSubsonic 1.16.1 / Navidrome [MockWebServer] fixture supporting both
 * HTTP LAN and self-signed HTTPS TOFU testing, `token_salt` and `api_key` auth, `formPost`,
 * paginated catalog sync, v2/v1/legacy lyrics, playlists with privacy-lock simulation, play queue,
 * scrobbles, and shares.
 */
internal class MockOpenSubsonicServer(
    val serverLabel: String = "home",
    val expectedUsername: String = "alice",
    val expectedPassword: String = "s3cr3t-pass",
    val expectedApiKey: String = "nd-api-key-$serverLabel",
    val useTls: Boolean = false,
    val hostOverride: String = "127.0.0.1",
    @Volatile var serverType: String = "navidrome",
    @Volatile var supportsFormPost: Boolean = true,
    @Volatile var supportsEnhancedLyrics: Boolean = true,
    @Volatile var supportsIndexBasedQueue: Boolean = true,
    @Volatile var failAllWithStatus: Int? = null,
    @Volatile var rejectEnhancedLyricsParam: Boolean = false,
    @Volatile var rejectLyricsBySongIdWith404: Boolean = false,
    @Volatile var forceCreatedPlaylistPublic: Boolean = false,
    @Volatile var forceReplacedPlaylistPublic: Boolean = false,
) : Closeable {

    data class RecordedSubsonicCall(
        val method: String,
        val endpoint: String,
        val rawPath: String,
        val queryParams: Map<String, List<String>>,
        val bodyParams: Map<String, List<String>>,
        val contentType: String?,
    ) {
        val allParams: Map<String, List<String>> = LinkedHashMap<String, List<String>>().apply {
            for ((k, v) in queryParams) put(k, v.toMutableList())
            for ((k, v) in bodyParams) {
                val existing = get(k) as? MutableList<String>
                if (existing != null) existing.addAll(v) else put(k, v.toMutableList())
            }
        }

        fun param(key: String): String? = allParams[key]?.firstOrNull()
        fun params(key: String): List<String> = allParams[key].orEmpty()
    }

    data class MockPlaylist(
        val id: String,
        var name: String,
        var comment: String = "",
        val owner: String,
        var isPublic: Boolean = false,
        val songIds: MutableList<String> = mutableListOf(),
    )

    data class MockShare(
        val id: String,
        val url: String,
        val description: String,
        val username: String,
        val songIds: List<String>,
    )

    private val server = MockWebServer()
    private val heldCertificate: HeldCertificate?
    val certSha256: String?

    val recordedCalls = CopyOnWriteArrayList<RecordedSubsonicCall>()
    val recordedScrobbles = CopyOnWriteArrayList<Map<String, List<String>>>()
    val ratingsBySongId = LinkedHashMap<String, Int>()
    val starredSongIds = LinkedHashSet<String>(listOf("$serverLabel-song-1"))
    val starredAlbumIds = LinkedHashSet<String>(listOf("$serverLabel-alb-1"))
    val starredArtistIds = LinkedHashSet<String>(listOf("$serverLabel-art-1"))

    private val playlistSeq = AtomicInteger(100)
    private val shareSeq = AtomicInteger(200)
    val playlists = LinkedHashMap<String, MockPlaylist>()
    val shares = LinkedHashMap<String, MockShare>()

    var savedQueueSongIds: List<String> = listOf("$serverLabel-song-1", "$serverLabel-song-2")
    var savedQueueCurrentIndex: Int = 1
    var savedQueuePositionMs: Long = 12_345L
    var savedQueueUsedIndexEndpoint: Boolean = false

    val baseUrl: String
        get() {
            val scheme = if (useTls) "https" else "http"
            return "$scheme://$hostOverride:${server.port}"
        }

    init {
        playlists["$serverLabel-pl-1"] = MockPlaylist(
            id = "$serverLabel-pl-1",
            name = "Favorites ($serverLabel)",
            comment = "Initial list",
            owner = expectedUsername,
            isPublic = false,
            songIds = mutableListOf("$serverLabel-song-1", "$serverLabel-song-2"),
        )
        playlists["$serverLabel-pl-public"] = MockPlaylist(
            id = "$serverLabel-pl-public",
            name = "Public Mix ($serverLabel)",
            comment = "Public playlist",
            owner = expectedUsername,
            isPublic = true,
            songIds = mutableListOf("$serverLabel-song-1"),
        )
        shares["$serverLabel-share-1"] = MockShare(
            id = "$serverLabel-share-1",
            url = "https://share.example.test/$serverLabel/existing",
            description = "Existing share ($serverLabel)",
            username = expectedUsername,
            songIds = listOf("$serverLabel-song-1"),
        )

        if (useTls) {
            val certBuilder = HeldCertificate.Builder()
                .commonName(hostOverride)
                .addSubjectAlternativeName(hostOverride)
            if (hostOverride != "127.0.0.1") certBuilder.addSubjectAlternativeName("127.0.0.1")
            if (hostOverride != "localhost") certBuilder.addSubjectAlternativeName("localhost")
            val held = certBuilder.build()
            heldCertificate = held
            certSha256 = sha256Hex(held.certificate.encoded)
            val handshake = HandshakeCertificates.Builder()
                .heldCertificate(held)
                .build()
            server.useHttps(handshake.sslSocketFactory(), false)
        } else {
            heldCertificate = null
            certSha256 = null
        }

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = handleRequest(request)
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    override fun close() {
        runCatching { server.shutdown() }
    }

    private fun handleRequest(request: RecordedRequest): MockResponse {
        val rawPath = request.path.orEmpty()
        val pathOnly = rawPath.substringBefore('?')
        val rawQuery = rawPath.substringAfter('?', "")
        val queryParams = parseFormParams(rawQuery)
        val rawBody = if (request.method.equals("POST", ignoreCase = true)) {
            request.body.readUtf8()
        } else {
            ""
        }
        val bodyParams = if (rawBody.isNotBlank()) parseFormParams(rawBody) else emptyMap()
        val endpoint = pathOnly.substringAfter("/rest/", "").removeSuffix(".view")

        val call = RecordedSubsonicCall(
            method = request.method.orEmpty(),
            endpoint = endpoint,
            rawPath = rawPath,
            queryParams = queryParams,
            bodyParams = bodyParams,
            contentType = request.getHeader("Content-Type"),
        )
        recordedCalls.add(call)

        val forcedFailure = failAllWithStatus
        if (forcedFailure != null) {
            return MockResponse().setResponseCode(forcedFailure).setBody("forced failure $forcedFailure")
        }

        if (endpoint == "getOpenSubsonicExtensions") {
            return jsonOk(buildExtensionsPayload())
        }

        if (!verifyAuth(call)) {
            return jsonSubsonicError(40, "Wrong username or password")
        }

        return synchronized(this) {
            when (endpoint) {
                "ping" -> jsonOk("")
                "tokenInfo" -> jsonOk(""""tokenInfo":{"username":"${esc(expectedUsername)}"}""")
                "getMusicFolders" -> jsonOk(
                    """"musicFolders":{"musicFolder":[{"id":"1","name":"Main ($serverLabel)"},{"id":"2","name":"Hi-Res ($serverLabel)"}]}""",
                )
                "getGenres" -> jsonOk(
                    """"genres":{"genre":[{"value":"Ambient","songCount":2,"albumCount":1},{"value":"Electronic","songCount":1,"albumCount":1}]}""",
                )
                "getArtists" -> jsonOk(
                    """"artists":{"index":[{"name":"A","artist":[${artistJson(1)},${artistJson(2)}]}]}""",
                )
                "getArtist" -> jsonOk(
                    """"artist":${artistJson(1, includeAlbums = true)}""",
                )
                "getArtistInfo2" -> jsonOk(
                    """"artistInfo2":{"biography":"Bio for $serverLabel","musicBrainzId":"mbid-$serverLabel","smallImageUrl":"https://img.example.test/$serverLabel/a1.jpg","similarArtist":[${artistJson(2)}]}""",
                )
                "getAlbumList2" -> {
                    val offset = call.param("offset")?.toIntOrNull() ?: 0
                    val size = call.param("size")?.toIntOrNull() ?: 20
                    val all = listOf(albumJson(1), albumJson(2), albumJson(3))
                    val slice = all.drop(offset).take(size)
                    jsonOk(""""albumList2":{"album":[${slice.joinToString(",")}]}""")
                }
                "getAlbum" -> jsonOk(""""album":${albumJson(1, includeSongs = true)}""")
                "search3" -> {
                    val songOffset = call.param("songOffset")?.toIntOrNull() ?: 0
                    val songCount = call.param("songCount")?.toIntOrNull() ?: 20
                    val allSongs = listOf(songJson(1), songJson(2), songJson(3))
                    val songSlice = allSongs.drop(songOffset).take(songCount)
                    val artistsBlock = if ((call.param("artistCount")?.toIntOrNull() ?: 20) > 0) {
                        """"artist":[${artistJson(1)}],"""
                    } else {
                        ""
                    }
                    val albumsBlock = if ((call.param("albumCount")?.toIntOrNull() ?: 20) > 0) {
                        """"album":[${albumJson(1)}],"""
                    } else {
                        ""
                    }
                    jsonOk(""""searchResult3":{$artistsBlock$albumsBlock"song":[${songSlice.joinToString(",")}]}""")
                }
                "getPlaylists" -> jsonOk(
                    """"playlists":{"playlist":[${playlists.values.joinToString(",") { playlistJson(it, includeEntries = false) }}]}""",
                )
                "getPlaylist" -> {
                    val id = call.param("id").orEmpty()
                    val pl = playlists[id] ?: return@synchronized jsonSubsonicError(70, "Playlist not found")
                    jsonOk(""""playlist":${playlistJson(pl, includeEntries = true)}""")
                }
                "createPlaylist" -> handleCreateOrReplacePlaylist(call)
                "updatePlaylist" -> handleUpdatePlaylist(call)
                "deletePlaylist" -> {
                    val id = call.param("id").orEmpty()
                    playlists.remove(id)
                    jsonOk("")
                }
                "getStarred2" -> jsonOk(
                    """"starred2":{"artist":[${starredArtistIds.joinToString(",") { artistJsonById(it) }}],"album":[${starredAlbumIds.joinToString(",") { albumJsonById(it) }}],"song":[${starredSongIds.joinToString(",") { songJsonById(it) }}]}""",
                )
                "star" -> {
                    call.params("id").forEach { starredSongIds.add(it) }
                    call.params("albumId").forEach { starredAlbumIds.add(it) }
                    call.params("artistId").forEach { starredArtistIds.add(it) }
                    jsonOk("")
                }
                "unstar" -> {
                    call.params("id").forEach { starredSongIds.remove(it) }
                    call.params("albumId").forEach { starredAlbumIds.remove(it) }
                    call.params("artistId").forEach { starredArtistIds.remove(it) }
                    jsonOk("")
                }
                "setRating" -> {
                    val id = call.param("id").orEmpty()
                    val rating = call.param("rating")?.toIntOrNull() ?: 0
                    ratingsBySongId[id] = rating
                    jsonOk("")
                }
                "getLyricsBySongId" -> handleGetLyricsBySongId(call)
                "getLyrics" -> jsonOk(
                    """"lyrics":{"artist":"Artist 1 ($serverLabel)","title":"Track 1 ($serverLabel)","value":"[00:01.00]Legacy line one\n[00:04.50]Legacy line two"}""",
                )
                "scrobble" -> {
                    recordedScrobbles.add(call.allParams)
                    jsonOk("")
                }
                "getPlayQueueByIndex" -> {
                    if (!supportsIndexBasedQueue) {
                        jsonSubsonicError(30, "indexBasedQueue unsupported")
                    } else {
                        val entries = savedQueueSongIds.joinToString(",") { songJsonById(it) }
                        jsonOk(
                            """"playQueueByIndex":{"currentIndex":$savedQueueCurrentIndex,"position":$savedQueuePositionMs,"username":"${esc(expectedUsername)}","changed":"2026-01-01T00:00:00Z","changedBy":"WeiloX","entry":[$entries]}""",
                        )
                    }
                }
                "savePlayQueueByIndex" -> {
                    if (!supportsIndexBasedQueue) {
                        jsonSubsonicError(30, "indexBasedQueue unsupported")
                    } else {
                        savedQueueSongIds = call.params("id")
                        savedQueueCurrentIndex = call.param("currentIndex")?.toIntOrNull() ?: 0
                        savedQueuePositionMs = call.param("position")?.toLongOrNull() ?: 0L
                        savedQueueUsedIndexEndpoint = true
                        jsonOk("")
                    }
                }
                "getPlayQueue" -> {
                    val currentId = savedQueueSongIds.getOrNull(savedQueueCurrentIndex) ?: savedQueueSongIds.firstOrNull().orEmpty()
                    val entries = savedQueueSongIds.joinToString(",") { songJsonById(it) }
                    jsonOk(
                        """"playQueue":{"current":"${esc(currentId)}","position":$savedQueuePositionMs,"username":"${esc(expectedUsername)}","changed":"2026-01-01T00:00:00Z","changedBy":"WeiloX","entry":[$entries]}""",
                    )
                }
                "savePlayQueue" -> {
                    savedQueueSongIds = call.params("id")
                    val currentId = call.param("current")
                    savedQueueCurrentIndex = savedQueueSongIds.indexOf(currentId).coerceAtLeast(0)
                    savedQueuePositionMs = call.param("position")?.toLongOrNull() ?: 0L
                    savedQueueUsedIndexEndpoint = false
                    jsonOk("")
                }
                "getSimilarSongs2" -> jsonOk(""""similarSongs2":{"song":[${songJson(2)},${songJson(3)}]}""")
                "getRandomSongs" -> jsonOk(""""randomSongs":{"song":[${songJson(3)},${songJson(1)}]}""")
                "createShare" -> {
                    val newId = "$serverLabel-share-${shareSeq.incrementAndGet()}"
                    val desc = call.param("description") ?: "Shared from $serverLabel"
                    val ids = call.params("id")
                    val share = MockShare(
                        id = newId,
                        url = "https://share.example.test/$serverLabel/$newId",
                        description = desc,
                        username = expectedUsername,
                        songIds = ids,
                    )
                    shares[newId] = share
                    jsonOk(""""shares":{"share":[${shareJson(share)}]}""")
                }
                "getShares" -> jsonOk(
                    """"shares":{"share":[${shares.values.joinToString(",") { shareJson(it) }}]}""",
                )
                "deleteShare" -> {
                    shares.remove(call.param("id").orEmpty())
                    jsonOk("")
                }
                "getCoverArt" -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "image/png")
                    .setBody("PNG-$serverLabel-${call.param("id")}")
                "stream", "download" -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "audio/flac")
                    .setBody("AUDIO-$endpoint-${call.param("id")}")
                else -> jsonSubsonicError(70, "Unknown endpoint: $endpoint")
            }
        }
    }

    private fun handleCreateOrReplacePlaylist(call: RecordedSubsonicCall): MockResponse {
        val existingId = call.param("playlistId")
        val requestedPublic = call.param("public")?.equals("true", ignoreCase = true) ?: false
        val songIds = call.params("songId").toMutableList()
        if (!existingId.isNullOrBlank()) {
            val pl = playlists[existingId] ?: return jsonSubsonicError(70, "Playlist not found")
            call.param("name")?.takeIf { it.isNotBlank() }?.let { pl.name = it }
            pl.isPublic = if (forceReplacedPlaylistPublic) true else requestedPublic
            pl.songIds.clear()
            pl.songIds.addAll(songIds)
            return jsonOk(""""playlist":${playlistJson(pl, includeEntries = true)}""")
        }
        val newId = "$serverLabel-pl-${playlistSeq.incrementAndGet()}"
        val pl = MockPlaylist(
            id = newId,
            name = call.param("name") ?: "Untitled",
            owner = expectedUsername,
            isPublic = if (forceCreatedPlaylistPublic) true else requestedPublic,
            songIds = songIds,
        )
        playlists[newId] = pl
        return jsonOk(""""playlist":${playlistJson(pl, includeEntries = true)}""")
    }

    private fun handleUpdatePlaylist(call: RecordedSubsonicCall): MockResponse {
        val id = call.param("playlistId").orEmpty()
        val pl = playlists[id] ?: return jsonSubsonicError(70, "Playlist not found")
        call.param("name")?.let { pl.name = it }
        call.param("comment")?.let { pl.comment = it }
        call.param("public")?.let { pl.isPublic = it.equals("true", ignoreCase = true) }
        val removeIndexes = call.params("songIndexToRemove").mapNotNull { it.toIntOrNull() }
        for (idx in removeIndexes) {
            if (idx in pl.songIds.indices) pl.songIds.removeAt(idx)
        }
        pl.songIds.addAll(call.params("songIdToAdd"))
        return jsonOk("")
    }

    private fun handleGetLyricsBySongId(call: RecordedSubsonicCall): MockResponse {
        if (rejectLyricsBySongIdWith404) {
            return MockResponse().setResponseCode(404).setBody("Not Found")
        }
        val enhanced = call.param("enhanced")?.equals("true", ignoreCase = true) == true
        if (enhanced && rejectEnhancedLyricsParam) {
            return MockResponse().setResponseCode(400).setBody("enhanced parameter not supported")
        }
        if (enhanced) {
            // Line 0: "你好 world" -> UTF-8 bytes: "你好" = [0..6), " " = [6..7), "world" = [7..12)
            // Line 1: background vocal "__nd_bg__|v1" + secondary duet "v2"
            return jsonOk(
                """
                "lyricsList":{
                  "structuredLyrics":[
                    {
                      "displayArtist":"Artist 1 ($serverLabel)",
                      "displayTitle":"Track 1 ($serverLabel)",
                      "lang":"zh",
                      "kind":"lyrics",
                      "offset":-150,
                      "synced":true,
                      "agents":[
                        {"id":"v1","role":"person"},
                        {"id":"v2","role":"person"},
                        {"id":"__nd_bg__|v1","role":"person"}
                      ],
                      "line":[
                        {"start":1000,"end":3000,"value":"你好 world"},
                        {"start":3500,"end":6000,"value":"Duet chorus"}
                      ],
                      "cueLine":[
                        {
                          "index":0,
                          "agentId":"v1",
                          "start":1000,
                          "end":3000,
                          "value":"你好 world",
                          "cue":[
                            {"start":1000,"end":1800,"byteStart":0,"byteEnd":6},
                            {"start":1900,"end":3000,"byteStart":7,"byteEnd":12}
                          ]
                        },
                        {
                          "index":1,
                          "agentId":"__nd_bg__|v1",
                          "start":3600,
                          "end":5500,
                          "value":"(ooh)",
                          "cue":[{"start":3600,"end":5500,"value":"(ooh)"}]
                        },
                        {
                          "index":1,
                          "agentId":"v2",
                          "start":3500,
                          "end":6000,
                          "value":"Duet chorus",
                          "cue":[
                            {"start":3500,"end":4500,"value":"Duet "},
                            {"start":4500,"end":6000,"value":"chorus"}
                          ]
                        }
                      ]
                    },
                    {
                      "lang":"en",
                      "kind":"translation",
                      "offset":0,
                      "synced":true,
                      "line":[
                        {"start":1000,"end":3000,"value":"Hello world"},
                        {"start":3500,"end":6000,"value":"Duet chorus translation"}
                      ]
                    }
                  ]
                }
                """.trimIndent(),
            )
        }
        return jsonOk(
            """
            "lyricsList":{
              "structuredLyrics":[
                {
                  "lang":"en",
                  "kind":"lyrics",
                  "offset":0,
                  "synced":true,
                  "line":[
                    {"start":1000,"end":3000,"value":"V1 fallback line 1"},
                    {"start":3500,"end":6000,"value":"V1 fallback line 2"}
                  ]
                }
              ]
            }
            """.trimIndent(),
        )
    }

    private fun buildExtensionsPayload(): String {
        val exts = mutableListOf<String>()
        if (supportsFormPost) exts.add("""{"name":"formPost","versions":[1]}""")
        exts.add("""{"name":"transcodeOffset","versions":[1]}""")
        val lyricVersions = if (supportsEnhancedLyrics) "[1,2]" else "[1]"
        exts.add("""{"name":"songLyrics","versions":$lyricVersions}""")
        if (supportsIndexBasedQueue) exts.add("""{"name":"indexBasedQueue","versions":[1]}""")
        exts.add("""{"name":"apiKeyAuthentication","versions":[1]}""")
        return """"openSubsonicExtensions":[${exts.joinToString(",")}]"""
    }

    private fun verifyAuth(call: RecordedSubsonicCall): Boolean {
        if (call.param("p") != null) return false
        val apiKey = call.param("apiKey")
        if (!apiKey.isNullOrBlank()) {
            return apiKey == expectedApiKey
        }
        val u = call.param("u") ?: return false
        val t = call.param("t") ?: return false
        val s = call.param("s") ?: return false
        if (u != expectedUsername || s.length < 12) return false
        val expectedToken = md5Hex(expectedPassword + s)
        return t.equals(expectedToken, ignoreCase = true)
    }

    private fun jsonOk(bodyFields: String): MockResponse {
        val comma = if (bodyFields.isBlank()) "" else ",$bodyFields"
        val body = """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"${esc(serverType)}","serverVersion":"0.54.0","openSubsonic":true$comma}}"""
        return MockResponse()
            .setResponseCode(200)
            .setHeader("Content-Type", "application/json; charset=utf-8")
            .setBody(body)
    }

    private fun jsonSubsonicError(code: Int, message: String): MockResponse {
        val body = """{"subsonic-response":{"status":"failed","version":"1.16.1","type":"${esc(serverType)}","openSubsonic":true,"error":{"code":$code,"message":"${esc(message)}"}}}"""
        return MockResponse()
            .setResponseCode(200)
            .setHeader("Content-Type", "application/json; charset=utf-8")
            .setBody(body)
    }

    private fun artistJson(index: Int, includeAlbums: Boolean = false): String {
        val albumsField = if (includeAlbums) ""","album":[${albumJson(index)}]""" else ""
        return """{"id":"$serverLabel-art-$index","name":"Artist $index ($serverLabel)","coverArt":"ar-$serverLabel-$index","albumCount":1$albumsField}"""
    }

    private fun artistJsonById(id: String): String {
        val idx = id.substringAfterLast('-').toIntOrNull() ?: 1
        return artistJson(idx)
    }

    private fun albumJson(index: Int, includeSongs: Boolean = false): String {
        val songsField = if (includeSongs) ""","song":[${songJson(1)},${songJson(2)}]""" else ""
        return """{"id":"$serverLabel-alb-$index","name":"Album $index ($serverLabel)","artist":"Artist 1 ($serverLabel)","artistId":"$serverLabel-art-1","coverArt":"al-$serverLabel-$index","songCount":2,"duration":420,"year":2024,"genre":"Ambient"$songsField}"""
    }

    private fun albumJsonById(id: String): String {
        val idx = id.substringAfterLast('-').toIntOrNull() ?: 1
        return albumJson(idx)
    }

    private fun songJson(index: Int): String =
        """{"id":"$serverLabel-song-$index","title":"Track $index ($serverLabel)","album":"Album 1 ($serverLabel)","albumId":"$serverLabel-alb-1","artist":"Artist 1 ($serverLabel)","artistId":"$serverLabel-art-1","track":$index,"discNumber":1,"year":2024,"genre":"Ambient","coverArt":"mf-$serverLabel-$index","duration":210,"bitRate":1411,"samplingRate":96000,"bitDepth":24,"suffix":"flac","contentType":"audio/flac"}"""

    private fun songJsonById(id: String): String {
        val idx = id.substringAfterLast('-').toIntOrNull() ?: 1
        return songJson(idx)
    }

    private fun playlistJson(pl: MockPlaylist, includeEntries: Boolean): String {
        val entriesField = if (includeEntries) {
            ""","entry":[${pl.songIds.joinToString(",") { songJsonById(it) }}]"""
        } else {
            ""
        }
        return """{"id":"${esc(pl.id)}","name":"${esc(pl.name)}","comment":"${esc(pl.comment)}","owner":"${esc(pl.owner)}","public":${pl.isPublic},"songCount":${pl.songIds.size},"duration":${pl.songIds.size * 210},"coverArt":"pl-${esc(pl.id)}"$entriesField}"""
    }

    private fun shareJson(share: MockShare): String =
        """{"id":"${esc(share.id)}","url":"${esc(share.url)}","description":"${esc(share.description)}","username":"${esc(share.username)}","created":"2026-01-01T00:00:00Z","visitCount":3,"entry":[${share.songIds.joinToString(",") { songJsonById(it) }}]}"""

    private fun parseFormParams(raw: String): Map<String, List<String>> {
        if (raw.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, MutableList<String>>()
        for (part in raw.split('&')) {
            if (part.isEmpty()) continue
            val eq = part.indexOf('=')
            val k = URLDecoder.decode(if (eq >= 0) part.substring(0, eq) else part, "UTF-8")
            val v = if (eq >= 0) URLDecoder.decode(part.substring(eq + 1), "UTF-8") else ""
            out.getOrPut(k) { mutableListOf() }.add(v)
        }
        return out
    }

    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")

    companion object {
        fun md5Hex(input: String): String =
            MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString(":") { "%02X".format(it) }
    }
}
