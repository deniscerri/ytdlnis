package com.deniscerri.ytdl.database.models

import android.os.Parcelable
import com.deniscerri.ytdl.database.enums.Engine
import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonSerializationContext
import com.google.gson.JsonSerializer
import com.google.gson.annotations.JsonAdapter
import java.lang.reflect.Type

/**
 * Settings of a download that only one engine understands, stored in DownloadItem.engineOptions.
 * The JSON carries the engine name so every Gson (room, backups, observe sources) reads it back as the right class.
 */
@JsonAdapter(EngineOptions.Adapter::class)
sealed interface EngineOptions : Parcelable {
    class Adapter : JsonSerializer<EngineOptions>, JsonDeserializer<EngineOptions?> {
        override fun serialize(src: EngineOptions, type: Type, ctx: JsonSerializationContext): JsonElement {
            val engine = when (src) {
                is GalleryDlOptions -> Engine.gallerydl
            }
            return ctx.serialize(src, src.javaClass).asJsonObject.apply { addProperty(KEY, engine.name) }
        }

        override fun deserialize(json: JsonElement, type: Type, ctx: JsonDeserializationContext): EngineOptions? {
            val obj = json.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            return when (obj.get(KEY)?.asString) {
                Engine.gallerydl.name -> ctx.deserialize<GalleryDlOptions>(obj, GalleryDlOptions::class.java)
                else -> null
            }
        }
    }

    private companion object {
        const val KEY = "engine"
    }
}
