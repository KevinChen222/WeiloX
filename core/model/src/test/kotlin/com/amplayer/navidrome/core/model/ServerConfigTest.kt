package com.amplayer.navidrome.core.model

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerConfigTest {

    @Test
    fun serverConfigSupportsDualUrlAndPinnedCert() {
        val capabilities = OpenSubsonicCapabilities(
            isOpenSubsonic = true,
            serverType = "Navidrome",
            serverVersion = "0.55.0",
            formPostVersion = 1,
            transcodeOffsetVersion = 1,
            songLyricsVersion = 2,
            apiKeyAuthenticationVersion = 1,
        )

        val config = ServerConfig(
            id = ServerId("home-nas"),
            name = "Home Navidrome",
            primaryUrl = "http://192.168.1.10:4533/navidrome",
            fallbackUrl = "https://music.example.com/navidrome",
            username = "kevin",
            authMode = AuthMode.OPEN_SUBSONIC_API_KEY,
            isActive = true,
            allowInsecureHttp = true,
            pinnedCertSha256 = "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            musicFolderId = "1",
            capabilities = capabilities,
        )

        assertEquals("home-nas", config.id.value)
        assertEquals(listOf("https://music.example.com/navidrome"), config.fallbackUrls)
        assertTrue(config.hasFallbackUrl)
        val alternates = listOf("https://secondary.example.com/music", "https://tertiary.example.com/music")
        assertEquals(alternates, config.copy(fallbackUrls = alternates).fallbackUrls)
        assertFalse(config.copy(fallbackUrls = emptyList()).hasFallbackUrl)
        assertTrue(config.hasPinnedCertificate)
        assertTrue(config.capabilities.supportsFormPost)
        assertTrue(config.capabilities.supportsTranscodeOffset)
        assertTrue(config.capabilities.supportsSongLyrics)
        assertTrue(config.capabilities.supportsEnhancedSongLyrics)
        assertTrue(config.capabilities.supportsApiKeyAuth)
    }

    @Test
    fun capabilitiesFallbackToExtensionMapVersions() {
        val capabilities = OpenSubsonicCapabilities(
            isOpenSubsonic = true,
            supportedExtensions = persistentMapOf(
                OpenSubsonicCapabilities.EXT_FORM_POST to persistentListOf(1),
                OpenSubsonicCapabilities.EXT_SONG_LYRICS to persistentListOf(1),
                "customExt" to persistentListOf(1, 3),
            ),
        )

        assertTrue(capabilities.supportsFormPost)
        assertFalse(capabilities.supportsTranscodeOffset)
        assertTrue(capabilities.supportsSongLyrics)
        assertFalse(capabilities.supportsEnhancedSongLyrics)
        assertTrue(capabilities.supportsExtension("customExt", minVersion = 3))
        assertFalse(capabilities.supportsExtension("customExt", minVersion = 4))
    }

    @Test
    fun blankServerIdOrBlankRequiredFieldsThrow() {
        assertThrows(IllegalArgumentException::class.java) {
            ServerId("   ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfig(
                id = ServerId("srv-1"),
                name = "Home",
                primaryUrl = "https://nas.local",
                fallbackUrl = "   ",
                username = "user",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ServerConfig(
                id = ServerId("srv-1"),
                name = "Home",
                primaryUrl = "https://nas.local",
                username = "user",
                pinnedCertSha256 = "",
            )
        }
    }

    @Test
    fun localFolderServerIdAndKindAreIdentifiedProperly() {
        val remoteId = ServerId("home-nas")
        val localId = ServerId("${ServerId.LOCAL_PREFIX}folder-1")

        assertEquals("local:", LOCAL_SERVER_ID_PREFIX)
        assertEquals(LOCAL_SERVER_ID_PREFIX, ServerId.LOCAL_PREFIX)
        assertFalse(remoteId.isLocalFolderId)
        assertTrue(localId.isLocalFolderId)

        val defaultRemote = ServerConfig(
            id = remoteId,
            name = "Home",
            primaryUrl = "https://nas.local",
            username = "user",
        )
        assertEquals(ServerKind.SUBSONIC, defaultRemote.kind)
        assertFalse(defaultRemote.isLocalFolder)

        val localServer = ServerConfig(
            id = localId,
            name = "SD Card Music",
            primaryUrl = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
            username = "本地音乐",
            kind = ServerKind.LOCAL_FOLDER,
            isActive = true,
        )
        assertEquals(ServerKind.LOCAL_FOLDER, localServer.kind)
        assertTrue(localServer.isLocalFolder)
    }
}
