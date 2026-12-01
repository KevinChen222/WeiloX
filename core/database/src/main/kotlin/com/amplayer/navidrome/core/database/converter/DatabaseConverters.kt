package com.amplayer.navidrome.core.database.converter

import androidx.room.TypeConverter
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Room type converters for compact structured collections stored inline on entities.
 */
class DatabaseConverters {

    @TypeConverter
    fun fromStringList(value: List<String>?): String {
        if (value.isNullOrEmpty()) return EMPTY_LIST_JSON
        return json.encodeToString(stringListSerializer, value)
    }

    @TypeConverter
    fun toStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank() || raw == EMPTY_LIST_JSON) return emptyList()
        return runCatching {
            json.decodeFromString(stringListSerializer, raw)
        }.getOrDefault(emptyList())
    }

    @TypeConverter
    fun fromDiscTitlesMap(value: Map<Int, String>?): String {
        if (value.isNullOrEmpty()) return EMPTY_MAP_JSON
        return json.encodeToString(intStringMapSerializer, value)
    }

    @TypeConverter
    fun toDiscTitlesMap(raw: String?): Map<Int, String> {
        if (raw.isNullOrBlank() || raw == EMPTY_MAP_JSON) return emptyMap()
        return runCatching {
            json.decodeFromString(intStringMapSerializer, raw)
        }.getOrDefault(emptyMap())
    }

    private companion object {
        const val EMPTY_LIST_JSON = "[]"
        const val EMPTY_MAP_JSON = "{}"

        val json = Json {
            ignoreUnknownKeys = true
        }
        val stringListSerializer = ListSerializer(String.serializer())
        val intStringMapSerializer = MapSerializer(Int.serializer(), String.serializer())
    }
}
