package com.amplayer.navidrome.core.model

/** A CUE track stored in the existing local Song.path column. The URI stays opaque. */
data class LocalCuePlaybackPath(
    val sourceUri: String,
    val startMs: Long,
    val endMs: Long?,
) {
    init {
        require(sourceUri.isNotBlank())
        require(startMs in 0..MAX_POSITION_MS)
        require(endMs == null || endMs in (startMs + 1)..MAX_POSITION_MS)
    }

    fun encode(): String = "$PREFIX$startMs:${endMs ?: ""}:$sourceUri"

    companion object {
        private const val PREFIX = "local-cue:v1:"
        private const val MAX_POSITION_MS = Long.MAX_VALUE / 1_000 // Media3 converts ms to us.

        fun decode(path: String?): LocalCuePlaybackPath? {
            if (path == null || !path.startsWith(PREFIX)) return null
            val fields = path.removePrefix(PREFIX).split(':', limit = 3)
            if (fields.size != 3 || fields[2].isBlank()) return null
            val start = fields[0].toLongOrNull()?.takeIf { it in 0..MAX_POSITION_MS } ?: return null
            val end = fields[1].takeIf { it.isNotEmpty() }?.let {
                it.toLongOrNull()?.takeIf { ms -> ms in (start + 1)..MAX_POSITION_MS } ?: return null
            }
            return LocalCuePlaybackPath(fields[2], start, end)
        }

        fun sourceUri(path: String?): String? = decode(path)?.sourceUri ?: path
    }
}
