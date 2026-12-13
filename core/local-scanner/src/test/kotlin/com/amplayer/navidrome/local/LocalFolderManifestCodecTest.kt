package com.amplayer.navidrome.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFolderManifestCodecTest {

    private val legacySafUri =
        "content://com.android.externalstorage.documents/tree/primary%3AMusic"
    private val secondSafUri =
        "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FLossless"
    private val directFileUri = "file:///storage/emulated/0/CloudMusic"

    @Test
    fun `decodes legacy single SAF and file URIs transparently with backward compatibility`() {
        val safEntries = LocalFolderManifestCodec.decode(legacySafUri)
        assertEquals(1, safEntries.size)
        assertEquals(legacySafUri, safEntries[0].uri)
        assertEquals("Music", safEntries[0].displayName)
        assertTrue(safEntries[0].enabled)
        assertFalse(LocalFolderManifestCodec.isManifest(legacySafUri))

        val fileEntries = LocalFolderManifestCodec.decode(directFileUri)
        assertEquals(1, fileEntries.size)
        assertEquals(directFileUri, fileEntries[0].uri)
        assertEquals("CloudMusic", fileEntries[0].displayName)
        assertTrue(fileEntries[0].enabled)

        val rawPathEntries = LocalFolderManifestCodec.decode("/sdcard/HiRes/")
        assertEquals(1, rawPathEntries.size)
        assertEquals("HiRes", rawPathEntries[0].displayName)
    }

    @Test
    fun `addFolder appends additional folders without wiping existing legacy folder`() {
        val afterSecond = LocalFolderManifestCodec.addFolder(
            rawPrimaryUrl = legacySafUri,
            folderUri = secondSafUri,
            nowMs = 1_700_000_001L,
        )
        assertTrue(LocalFolderManifestCodec.isManifest(afterSecond))

        val decoded = LocalFolderManifestCodec.decode(afterSecond)
        assertEquals(2, decoded.size)
        assertEquals(legacySafUri, decoded[0].uri)
        assertEquals("Music", decoded[0].displayName)
        assertEquals(secondSafUri, decoded[1].uri)
        assertEquals("Lossless", decoded[1].displayName)
        assertTrue(decoded.all { it.enabled })

        // Re-adding an existing URI deduplicates instead of duplicating
        val afterDuplicate = LocalFolderManifestCodec.addFolder(
            rawPrimaryUrl = afterSecond,
            folderUri = secondSafUri,
            nowMs = 1_700_000_002L,
        )
        assertEquals(2, LocalFolderManifestCodec.decode(afterDuplicate).size)
    }

    @Test
    fun `setFolderEnabled and removeFolder preserve remaining folders and survive round-trip`() {
        val twoFolders = LocalFolderManifestCodec.addFolder(
            rawPrimaryUrl = legacySafUri,
            folderUri = secondSafUri,
            nowMs = 100L,
        )
        val threeFolders = LocalFolderManifestCodec.addFolder(
            rawPrimaryUrl = twoFolders,
            folderUri = directFileUri,
            displayName = "网易云无损",
            nowMs = 200L,
        )

        val withSecondDisabled = LocalFolderManifestCodec.setFolderEnabled(
            rawPrimaryUrl = threeFolders,
            folderUri = secondSafUri,
            enabled = false,
        )
        val decodedDisabled = LocalFolderManifestCodec.decode(withSecondDisabled)
        assertEquals(3, decodedDisabled.size)
        assertTrue(decodedDisabled[0].enabled)
        assertFalse(decodedDisabled[1].enabled)
        assertTrue(decodedDisabled[2].enabled)
        assertEquals("网易云无损", decodedDisabled[2].displayName)
        assertEquals(listOf(legacySafUri, directFileUri), LocalFolderManifestCodec.enabledFolders(withSecondDisabled).map { it.uri })

        // Re-adding a disabled folder re-enables it in place
        val reEnabled = LocalFolderManifestCodec.addFolder(withSecondDisabled, secondSafUri)
        assertEquals(3, LocalFolderManifestCodec.enabledFolders(reEnabled).size)

        // Removing a single folder keeps the other two intact
        val afterRemove = LocalFolderManifestCodec.removeFolder(withSecondDisabled, legacySafUri)
        val remaining = LocalFolderManifestCodec.decode(afterRemove)
        assertEquals(listOf(secondSafUri, directFileUri), remaining.map { it.uri })
        assertFalse(remaining[0].enabled)
        assertTrue(remaining[1].enabled)

        // Removing all folders produces a valid non-blank empty manifest
        val emptyManifest = LocalFolderManifestCodec.removeFolder(
            LocalFolderManifestCodec.removeFolder(afterRemove, secondSafUri),
            directFileUri,
        )
        assertTrue(emptyManifest.isNotBlank())
        assertTrue(LocalFolderManifestCodec.isManifest(emptyManifest))
        assertTrue(LocalFolderManifestCodec.decode(emptyManifest).isEmpty())
    }

    @Test
    fun `replaceFolder swaps only target URI in place`() {
        val manifest = LocalFolderManifestCodec.addFolder(legacySafUri, secondSafUri, nowMs = 10L)
        val replaced = LocalFolderManifestCodec.replaceFolder(
            rawPrimaryUrl = manifest,
            oldUri = legacySafUri,
            newUri = directFileUri,
            nowMs = 20L,
        )
        val entries = LocalFolderManifestCodec.decode(replaced)
        assertEquals(listOf(directFileUri, secondSafUri), entries.map { it.uri })
        assertEquals("CloudMusic", entries[0].displayName)
        assertEquals("Lossless", entries[1].displayName)
        val old = LocalFolderManifestCodec.decode(manifest)
        assertEquals(old.map { it.rootId }, entries.map { it.rootId })
        val reordered = LocalFolderManifestCodec.decode(LocalFolderManifestCodec.encode(entries.reversed()))
        assertEquals(entries.map { it.rootId }.reversed(), reordered.map { it.rootId })
    }

    @Test
    fun `legacy manifest adopts a deterministic root ID and invalid manifests cannot clear the catalog`() {
        val legacyManifest = """${LocalFolderManifestCodec.MANIFEST_PREFIX}[{"uri":"$legacySafUri","displayName":"Old name"}]"""
        val old = LocalFolderManifestCodec.decodeForScan(legacyManifest).single()
        assertEquals(LocalFolderManifestCodec.decode(legacySafUri).single().rootId, old.rootId)
        assertEquals(old.rootId, LocalFolderManifestCodec.decodeForScan(LocalFolderManifestCodec.encode(listOf(old))).single().rootId)
        assertTrue(runCatching { LocalFolderManifestCodec.decodeForScan("${LocalFolderManifestCodec.MANIFEST_PREFIX}{") }.isFailure)
        assertTrue(LocalFolderManifestCodec.decodeForScan(LocalFolderManifestCodec.encode(emptyList())).isEmpty())
    }

    @Test
    fun `handles blank and malformed manifest payloads safely without throwing`() {
        assertTrue(LocalFolderManifestCodec.decode(null).isEmpty())
        assertTrue(LocalFolderManifestCodec.decode("   ").isEmpty())
        assertTrue(LocalFolderManifestCodec.decode("${LocalFolderManifestCodec.MANIFEST_PREFIX}{not valid json").isEmpty())
    }

    @Test
    fun `mergeWithStats aligns scanned counts with manifest order and disabled states`() {
        val manifest = LocalFolderManifestCodec.setFolderEnabled(
            rawPrimaryUrl = LocalFolderManifestCodec.addFolder(legacySafUri, secondSafUri),
            folderUri = secondSafUri,
            enabled = false,
        )
        val scanned = listOf(
            LocalFolderStats(
                uri = legacySafUri,
                displayName = "Music",
                subtitlePath = "Music",
                enabled = true,
                songCount = 42,
                status = LocalFolderScanStatus.READY,
                lastScannedAtEpochMs = 999L,
            ),
            LocalFolderStats(
                uri = secondSafUri,
                displayName = "Lossless",
                subtitlePath = "Download/Lossless",
                enabled = true,
                songCount = 15,
                status = LocalFolderScanStatus.READY,
            ),
        )

        val merged = LocalFolderManifestCodec.mergeWithStats(manifest, scanned)
        assertEquals(2, merged.size)
        assertEquals(42, merged[0].songCount)
        assertEquals(LocalFolderScanStatus.READY, merged[0].status)
        assertEquals(0, merged[1].songCount)
        assertEquals(LocalFolderScanStatus.DISABLED, merged[1].status)
    }

    @Test
    fun `formats language-neutral folder paths and recognizes auto-derived server names`() {
        assertEquals("Music", LocalFolderManifestCodec.formatSingleFolderPath(legacySafUri))
        assertEquals(
            "1234-5678:Music",
            LocalFolderManifestCodec.formatSingleFolderPath(
                "content://com.android.externalstorage.documents/tree/1234-5678%3AMusic",
            ),
        )
        assertEquals("/sdcard/Music", LocalFolderManifestCodec.formatSingleFolderPath("file:///sdcard/Music"))

        val singleName = LocalFolderManifestCodec.deriveServerName(legacySafUri)
        assertEquals("本地 · Music", singleName)
        assertTrue(LocalFolderManifestCodec.isAutoDerivedServerName(singleName, legacySafUri))
        assertTrue(LocalFolderManifestCodec.isAutoDerivedServerName(" $singleName ", legacySafUri))
        assertFalse(LocalFolderManifestCodec.isAutoDerivedServerName("My Lossless Shelf", legacySafUri))

        val two = LocalFolderManifestCodec.addFolder(legacySafUri, secondSafUri)
        assertEquals("本地音乐（2 个目录）", LocalFolderManifestCodec.deriveServerName(two))
        assertTrue(LocalFolderManifestCodec.isAutoDerivedServerName("本地音乐（2 个目录）", two))
        assertFalse(LocalFolderManifestCodec.isAutoDerivedServerName(singleName, two))
        assertEquals("Music +1", LocalFolderManifestCodec.extractFriendlyFolderName(two))

        val empty = LocalFolderManifestCodec.encode(emptyList())
        assertEquals("本地音乐", LocalFolderManifestCodec.deriveServerName(empty))
        assertTrue(LocalFolderManifestCodec.isAutoDerivedServerName("本地音乐", empty))
    }
}
