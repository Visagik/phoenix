package org.json

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Заглушка org.json для стенда без Android: тот же набор вызовов, что использует UpdateCheck, поверх gson (из каталога Gradle).
 * На телефоне работает настоящий org.json из Android; в тестах Gradle — `org.json:json` (testImplementation).
 */
class JSONException(message: String?) : Exception(message)

class JSONObject(private val o: JsonObject) {
    constructor(source: String) : this(parseObject(source))

    fun isNull(name: String): Boolean = o.get(name).let { it == null || it.isJsonNull }
    fun optString(name: String): String = optString(name, "")
    fun optString(name: String, fallback: String): String {
        val v = o.get(name) ?: return fallback
        return if (v.isJsonNull) "null" else if (v.isJsonPrimitive) v.asString else v.toString()
    }
    fun optLong(name: String): Long {
        val v = o.get(name) ?: return 0L
        return try { if (v.isJsonPrimitive) v.asString.trim().toDouble().toLong() else 0L } catch (_: Exception) { 0L }
    }
    fun optJSONArray(name: String): JSONArray? = o.get(name)?.takeIf { it.isJsonArray }?.asJsonArray?.let { JSONArray(it) }
    fun optJSONObject(name: String): JSONObject? = o.get(name)?.takeIf { it.isJsonObject }?.asJsonObject?.let { JSONObject(it) }

    private companion object {
        fun parseObject(s: String): JsonObject {
            val e: JsonElement = try { JsonParser.parseString(s) } catch (ex: Exception) { throw JSONException(ex.message) }
            if (!e.isJsonObject) throw JSONException("не объект")
            return e.asJsonObject
        }
    }
}

class JSONArray(private val a: JsonArray) {
    fun length(): Int = a.size()
    fun optJSONObject(i: Int): JSONObject? = a.get(i)?.takeIf { it.isJsonObject }?.asJsonObject?.let { JSONObject(it) }
}
