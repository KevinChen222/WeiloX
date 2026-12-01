package com.amplayer.navidrome.core.subsonic.dto

import kotlinx.serialization.Serializable

@Serializable
internal data class LyricsListDto(
    val structuredLyrics: List<StructuredLyricsDto> = emptyList(),
)

@Serializable
internal data class StructuredLyricsDto(
    val displayArtist: String? = null,
    val displayTitle: String? = null,
    val lang: String? = null,
    val offset: Long? = null,
    val synced: Boolean = false,
    val kind: String? = null,
    val agents: List<StructuredLyricAgentDto> = emptyList(),
    val line: List<StructuredLyricLineDto> = emptyList(),
    val cueLine: List<StructuredLyricCueLineDto> = emptyList(),
)

@Serializable
internal data class StructuredLyricAgentDto(
    val id: String? = null,
    val role: String? = null,
    val name: String? = null,
)

@Serializable
internal data class StructuredLyricLineDto(
    val start: Long? = null,
    val end: Long? = null,
    val value: String? = null,
    val agent: String? = null,
    val role: String? = null,
    val words: List<StructuredLyricWordDto> = emptyList(),
    val syllables: List<StructuredLyricWordDto> = emptyList(),
)

@Serializable
internal data class StructuredLyricCueLineDto(
    val index: Int? = null,
    val start: Long? = null,
    val end: Long? = null,
    val value: String? = null,
    val agentId: String? = null,
    val agent: String? = null,
    val role: String? = null,
    val cue: List<StructuredLyricCueDto> = emptyList(),
)

@Serializable
internal data class StructuredLyricCueDto(
    val start: Long? = null,
    val end: Long? = null,
    val byteStart: Int? = null,
    val byteEnd: Int? = null,
    val value: String? = null,
    val text: String? = null,
)

@Serializable
internal data class StructuredLyricWordDto(
    val start: Long? = null,
    val end: Long? = null,
    val value: String? = null,
    val text: String? = null,
)

@Serializable
internal data class LegacyLyricsDto(
    val artist: String? = null,
    val title: String? = null,
    val value: String? = null,
)
