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

    @Suppress("UNUSED_PARAMETER")
    suspend fun ask(
        context: Context,
        history: List<ChatMessage>,
        mode: String
    ): String = withContext(Dispatchers.IO) {

        if (BuildConfig.WORKER_URL.isBlank() || BuildConfig.APP_TOKEN.isBlank()) {
            return@withContext "ஆன்லைன் AI இன்னும் அமைக்கப்படவில்லை. GitHub Actions-ல் WORKER_URL மற்றும் BESTIE_APP_TOKEN அமைப்புகளைச் சரிபார்த்து APK-ஐ மீண்டும் உருவாக்கவும்."
        }

        var connection: HttpURLConnection? = null

        try {
            // Do not send old error bubbles or obviously corrupted assistant replies
            // back to the model as if they were useful conversation context.
            val cleanHistory = history
                .filter { it.role == "user" || it.role == "assistant" }
                .filterNot { it.role == "assistant" && isBadAssistantReply(it.content) }
                .map { item ->
                    if (item.role == "assistant") {
                        // Keep the conversational answer, not the appended source-link footer.
                        val content = item.content
                            .substringBefore("\n\nதேடலில் கிடைத்த இணைப்புகள்:")
                            .substringBefore("\n\nமேலும் தேட:")
                        item.copy(content = content)
                    } else {
                        item
                    }
                }
                .filter { it.content.isNotBlank() }
                .takeLast(16)

            val messagesJson = JSONArray()
            cleanHistory.forEach { item ->
                messagesJson.put(
                    JSONObject()
                        .put("role", item.role)
                        .put("content", item.content.take(3500))
                )
            }

            connection = (URL(BuildConfig.WORKER_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 90_000
                doOutput = true
                useCaches = false
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer ${BuildConfig.APP_TOKEN}")
            }

            val requestBody = JSONObject()
                .put("mode", mode)
                .put("messages", messagesJson)
                .toString()

            connection.outputStream.use { output ->
                output.write(requestBody.toByteArray(Charsets.UTF_8))
                output.flush()
            }

            val statusCode = connection.responseCode
            val stream = if (statusCode in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }

            val responseText = stream
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()

            val responseJson = runCatching {
                JSONObject(responseText)
            }.getOrNull()

            if (statusCode !in 200..299) {
                return@withContext friendlyError(statusCode, responseJson)
            }

            val reply = responseJson
                ?.optString("reply")
                ?.takeIf { it.isNotBlank() }
                ?: responseJson
                    ?.optString("message")
                    ?.takeIf { it.isNotBlank() }

            if (reply.isNullOrBlank()) {
                return@withContext "மன்னிக்கவும், இப்போது சரியான பதில் கிடைக்கவில்லை. மீண்டும் முயற்சி செய்யவும்."
            }

            val output = StringBuilder(cleanModelText(reply))

            val sources = responseJson?.optJSONArray("sources")
            val sourceText = formatSources(sources)
            if (sourceText.isNotBlank()) {
                output.append("\n\n").append(sourceText)
            } else {
                val links = responseJson?.optJSONArray("searchLinks")
                val linkText = formatSearchLinks(links)
                if (linkText.isNotBlank()) {
                    output.append("\n\n").append(linkText)
                }
            }

            output.toString().trim()

        } catch (e: Exception) {
            when (e) {
                is java.net.SocketTimeoutException ->
                    "தேடல் அல்லது AI பதில் வருவதற்கு அதிக நேரம் ஆகிறது. மீண்டும் முயற்சி செய்யவும்."
                else ->
                    "ஆன்லைன் AI சேவையை அணுக முடியவில்லை. இணைய இணைப்பையும் Worker அமைப்பையும் சரிபார்த்து மீண்டும் முயற்சி செய்யவும்."
            }
        } finally {
            connection?.disconnect()
        }
    }

    private fun isBadAssistantReply(text: String): Boolean {
        val value = text.trim()
        if (value.isBlank() || value.length > 12_000) return true

        val badMarkers = listOf(
            "AI service error",
            "AI_EMPTY_RESPONSE",
            "AI_SERVICE_ERROR",
            "finishReason",
            "no credits remaining",
            "couldn't reach the online AI",
            "Online AI is not configured",
            "Empty AI response"
        )
        if (badMarkers.any { value.contains(it, ignoreCase = true) }) return true

        // Drop obvious accidental word loops; do not remove normal repeated Tamil words.
        val words = value.split(Regex("\\s+")).filter { it.isNotBlank() }
        var run = 1
        for (i in 1 until words.size) {
            val previous = words[i - 1].trim(',', '.', '!', '?', ':', ';').lowercase()
            val current = words[i].trim(',', '.', '!', '?', ':', ';').lowercase()
            run = if (current == previous) run + 1 else 1
            if (run >= 7) return true
        }
        return false
    }

    private fun cleanModelText(text: String): String {
        return text
            .replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\*\\*(.*?)\\*\\*"), "$1")
            .replace(Regex("(?m)^#{1,6}\\s*"), "")
            .replace(Regex("(?m)^\\s*\\*\\s+"), "• ")
            .replace(Regex("(?m)^\\s*-\\s+"), "• ")
            .trim()
    }

    private fun formatSources(sources: JSONArray?): String {
        if (sources == null || sources.length() == 0) return ""

        val lines = mutableListOf<String>()
        for (i in 0 until minOf(sources.length(), 6)) {
            val source = sources.optJSONObject(i) ?: continue
            val title = source.optString("title").trim()
            val url = source.optString("url").trim()
            val snippet = source.optString("snippet").trim()

            if (!url.startsWith("https://") && !url.startsWith("http://")) continue

            val type = when (source.optString("type")) {
                "bus" -> "பேருந்து"
                "train" -> "ரயில்"
                "flight" -> "விமானம்"
                else -> "இணையம்"
            }

            lines.add(
                buildString {
                    append("• [$type] ")
                    append(title.ifBlank { "தேடல் முடிவு" })
                    if (snippet.isNotBlank()) {
                        append("\n")
                        append(snippet.take(280))
                    }
                    append("\n")
                    append(url)
                }
            )
        }

        return if (lines.isEmpty()) "" else "தேடலில் கிடைத்த இணைப்புகள்:\n\n" + lines.joinToString("\n\n")
    }

    private fun formatSearchLinks(links: JSONArray?): String {
        if (links == null || links.length() == 0) return ""

        val lines = mutableListOf<String>()
        for (i in 0 until minOf(links.length(), 3)) {
            val item = links.optJSONObject(i) ?: continue
            val type = item.optString("type")
            val url = item.optString("url")
            if (!url.startsWith("https://") && !url.startsWith("http://")) continue

            val label = when (type) {
                "bus" -> "பேருந்து தேடல்"
                "train" -> "ரயில் தேடல்"
                "flight" -> "விமானத் தேடல்"
                else -> "இணையத் தேடல்"
            }
            lines.add("• $label\n$url")
        }

        return if (lines.isEmpty()) "" else "மேலும் தேட:\n\n" + lines.joinToString("\n\n")
    }

    private fun friendlyError(code: Int, json: JSONObject?): String {
        return when (code) {
            401 -> "AI சேவையின் அங்கீகாரத்தில் சிக்கல் உள்ளது. GitHub BESTIE_APP_TOKEN மற்றும் Cloudflare APP_TOKEN ஒன்றாக உள்ளதா சரிபார்க்கவும்."
            429 -> "இன்றைய AI பயன்பாட்டு வரம்பு முடிந்திருக்கலாம். சிறிது நேரம் கழித்து மீண்டும் முயற்சி செய்யவும்."
            503 -> "Cloudflare AI சேவை இப்போது கிடைக்கவில்லை. Worker-ல் AI binding அமைப்பைச் சரிபார்க்கவும்."
            else -> {
                val message = json?.optString("message").orEmpty()
                if (message.isNotBlank()) message.take(240)
                else "AI சேவையில் தற்காலிகப் பிரச்சினை ஏற்பட்டுள்ளது. மீண்டும் முயற்சி செய்யவும். (பிழை $code)"
            }
        }
    }
}

object ChatStore {

    fun encode(messages: List<ChatMessage>): String {
        val array = JSONArray()
        messages.takeLast(100).forEach {
            array.put(
                JSONObject()
                    .put("role", it.role)
                    .put("content", it.content)
            )
        }
        return array.toString()
    }

    fun decode(raw: String): List<ChatMessage> = runCatching {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val role = item.optString("role")
            val content = item.optString("content")

            if ((role == "user" || role == "assistant") &&
                content.isNotBlank() &&
                !(role == "assistant" && (
                    content.contains("AI service error", true) ||
                    content.contains("finishReason", true) ||
                    content.contains("no credits remaining", true) ||
                    content.contains("Empty AI response", true)
                ))
            ) {
                ChatMessage(role, content)
            } else {
                null
            }
        }.takeLast(100)
    }.getOrDefault(emptyList())
}
