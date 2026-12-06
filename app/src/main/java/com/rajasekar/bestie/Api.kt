package com.rajasekar.bestie

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class ChatMessage(val role: String, val content: String)

object Api {
    suspend fun ask(context: Context, history: List<ChatMessage>, mode: String): String =
        withContext(Dispatchers.IO) {
            if (BuildConfig.WORKER_URL.isBlank() || BuildConfig.APP_TOKEN.isBlank()) {
                return@withContext "Online AI is not configured yet. Add WORKER_URL and APP_TOKEN in your GitHub Actions settings, then rebuild the APK. Your message remains saved on this phone."
            }
            try {
                val connection = (URL(BuildConfig.WORKER_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 20000
                    readTimeout = 45000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer ${BuildConfig.APP_TOKEN}")
                }
                val messages = JSONArray()
                history.takeLast(20).forEach { item ->
                    messages.put(JSONObject().put("role", item.role).put("content", item.content))
                }
                val body = JSONObject()
                    .put("mode", mode)
                    .put("messages", messages)
                    .toString()
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
                val response = stream.bufferedReader().use { it.readText() }
                if (connection.responseCode !in 200..299) {
                    "AI service error (${connection.responseCode}): ${response.take(300)}"
                } else {
                    val json = JSONObject(response)
                    json.optString("reply").ifBlank {
                        json.optString("response").ifBlank { response.take(1500) }
                    }
                }.also { connection.disconnect() }
            } catch (e: Exception) {
                "I couldn't reach the online AI service. Please check your internet and Worker configuration. (${e.message ?: "connection error"})"
            }
        }
}

object ChatStore {
    fun encode(messages: List<ChatMessage>): String {
        val array = JSONArray()
        messages.takeLast(100).forEach { array.put(JSONObject().put("role", it.role).put("content", it.content)) }
        return array.toString()
    }
    fun decode(raw: String): List<ChatMessage> = runCatching {
        val array = JSONArray(raw)
        (0 until array.length()).map {
            val item = array.getJSONObject(it)
            ChatMessage(item.optString("role", "assistant"), item.optString("content"))
        }
    }.getOrDefault(emptyList())
}
