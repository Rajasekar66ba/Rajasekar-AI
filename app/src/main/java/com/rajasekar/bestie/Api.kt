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

    /**
     * Sends the recent conversation to the Cloudflare Worker.
     * The chat history remains stored locally by MainActivity.
     */
    suspend fun ask(
        context: Context,
        history: List<ChatMessage>,
        mode: String
    ): String = withContext(Dispatchers.IO) {

        if (BuildConfig.WORKER_URL.isBlank() || BuildConfig.APP_TOKEN.isBlank()) {
            return@withContext "ஆன்லைன் AI இன்னும் அமைக்கப்படவில்லை. GitHub Actions-ல் WORKER_URL மற்றும் BESTIE_APP_TOKEN அமைத்து APK-ஐ மீண்டும் உருவாக்கவும்."
        }

        var connection: HttpURLConnection? = null

        try {
            connection = (URL(BuildConfig.WORKER_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 75_000
                doOutput = true
                useCaches = false
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer ${BuildConfig.APP_TOKEN}")
            }

            // Keep the latest 16 messages to match the Worker context limit.
            val messagesJson = JSONArray()
            history
                .filter { it.role == "user" || it.role == "assistant" }
                // Do not feed old API errors or obviously corrupted repetitive
                // assistant outputs back into the model as conversation context.
                .filterNot { it.role == "assistant" && isCorruptedAssistantMessage(it.content) }
                .takeLast(16)
                .forEach { item ->
                    messagesJson.put(
                        JSONObject()
                            .put("role", item.role)
                            .put("content", item.content.take(4000))
                    )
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
            val responseStream = if (statusCode in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }

            val responseText = responseStream
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()

            val responseJson = runCatching {
                JSONObject(responseText)
            }.getOrNull()

            if (statusCode !in 200..299) {
                return@withContext friendlyHttpError(
                    statusCode = statusCode,
                    json = responseJson
                )
            }

            val reply = responseJson
                ?.optString("reply")
                ?.takeIf { it.isNotBlank() }
                ?: responseJson
                    ?.optString("response")
                    ?.takeIf { it.isNotBlank() }

            if (reply.isNullOrBlank()) {
                return@withContext "மன்னிக்கவும், இப்போது சரியான பதிலை உருவாக்க முடியவில்லை. கேள்வியை மீண்டும் அனுப்பிப் பாருங்கள்."
            }

            val cleanReply = cleanRepeatedOutput(reply)

            if (cleanReply.isBlank()) {
                return@withContext "மன்னிக்கவும், சரியான பதில் கிடைக்கவில்லை. மீண்டும் முயற்சிக்கவும்."
            }

            // The Worker returns search sources separately.
            // Show those sources in the chat instead of silently discarding them.
            val sourcesText = formatSources(responseJson)
            if (sourcesText.isNotBlank()) {
                "$cleanReply\n\n$sourcesText"
            } else {
                cleanReply
            }

        } catch (e: Exception) {
            "ஆன்லைன் AI சேவையை அணுக முடியவில்லை. இணைய இணைப்பையும் Worker அமைப்புகளையும் சரிபார்த்து மீண்டும் முயற்சிக்கவும்."
        } finally {
            connection?.disconnect()
        }
    }

    private fun friendlyHttpError(
        statusCode: Int,
        json: JSONObject?
    ): String {
        val errorCode = json?.optString("error").orEmpty()
        val serverMessage = json?.optString("message").orEmpty()

        return when {
            statusCode == 401 ->
                "AI சேவையின் அங்கீகாரத்தில் சிக்கல் உள்ளது. APP_TOKEN அமைப்பைச் சரிபார்க்கவும்."

            statusCode == 429 ->
                "இப்போது AI பயன்பாட்டு வரம்பு முடிந்துள்ளது. சிறிது நேரம் கழித்து மீண்டும் முயற்சிக்கவும்."

            statusCode == 503 ->
                "Cloudflare AI சேவை இப்போது கிடைக்கவில்லை. Worker-ல் AI binding அமைப்பைச் சரிபார்க்கவும்."

            errorCode == "AI_EMPTY_RESPONSE" ->
                "மன்னிக்கவும், AI இப்போது பதில் உருவாக்கவில்லை. அதே கேள்வியைச் சுருக்கமாக மீண்டும் அனுப்பிப் பாருங்கள்."

            statusCode >= 500 ->
                "AI சேவையில் தற்காலிகப் பிரச்சினை ஏற்பட்டுள்ளது. சிறிது நேரம் கழித்து மீண்டும் முயற்சிக்கவும்."

            serverMessage.isNotBlank() ->
                serverMessage.take(250)

            else ->
                "AI சேவையுடன் தொடர்புகொள்ள முடியவில்லை. மீண்டும் முயற்சிக்கவும். (பிழை $statusCode)"
        }
    }


    private fun isCorruptedAssistantMessage(text: String): Boolean {
        val value = text.trim()
        if (value.isBlank()) return true

        val lower = value.lowercase()
        val knownErrorPrefixes = listOf(
            "ai service error",
            "ai_empty_response",
            "ai service is not configured",
            "i couldn't reach the online ai service",
            "ஆன்லைன் ai சேவையை அணுக முடியவில்லை",
            "மன்னிக்கவும், இப்போது சரியான பதிலை உருவாக்க முடியவில்லை"
        )

        if (knownErrorPrefixes.any { lower.startsWith(it) }) return true
        if (value.length > 12000) return true

        val words = value.split(Regex("\\s+")).filter { it.isNotBlank() }
        var longestRun = 1
        var currentRun = 1

        for (i in 1 until words.size) {
            val previous = words[i - 1].lowercase()
                .trim(',', '.', '!', '?', ':', ';', '।')
            val current = words[i].lowercase()
                .trim(',', '.', '!', '?', ':', ';', '।')

            if (current == previous) {
                currentRun++
                longestRun = maxOf(longestRun, currentRun)
            } else {
                currentRun = 1
            }
        }

        return longestRun >= 5
    }

    /**
     * Prevents obvious runaway repetition from flooding the chat.
     * This is a display safeguard; the model/Worker must still be fixed
     * if it repeatedly generates poor answers.
     */
    private fun cleanRepeatedOutput(raw: String): String {
        val words = raw.trim()
            .replace(Regex("[\\t\\r]+"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }

        if (words.isEmpty()) return ""

        val cleaned = mutableListOf<String>()
        var index = 0

        while (index < words.size) {
            val current = words[index]
            val normalized = current.lowercase()
                .trim(',', '.', '!', '?', ':', ';', '।')

            var runLength = 1
            while (
                index + runLength < words.size &&
                words[index + runLength].lowercase()
                    .trim(',', '.', '!', '?', ':', ';', '।') == normalized
            ) {
                runLength++
            }

            if (runLength >= 5) {
                cleaned.add(current)
                index += runLength
            } else {
                cleaned.add(current)
                index++
            }
        }

        return cleaned.joinToString(" ")
            .take(7000)
            .trim()
    }

    private fun formatSources(json: JSONObject?): String {
        if (json == null) return ""

        val sources = json.optJSONArray("sources")
        val lines = mutableListOf<String>()

        if (sources != null) {
            for (i in 0 until minOf(sources.length(), 4)) {
                val source = sources.optJSONObject(i) ?: continue
                val title = source.optString("title").trim()
                val url = source.optString("url").trim()

                if (url.startsWith("https://") || url.startsWith("http://")) {
                    lines.add("• ${title.ifBlank { "இணைய ஆதாரம்" }}\n$url")
                }
            }
        }

        if (lines.isNotEmpty()) {
            return "ஆதாரங்கள்:\n" + lines.joinToString("\n\n")
        }

        // Do not append raw search URLs to chat bubbles.
        // Android TextView may show the percent-encoded query (for example %E0%AE...),
        // which looks broken to the user. Show source links only when actual
        // search results are available. A proper clickable search button should
        // be implemented separately in the chat UI.
        return ""
    }
}

object ChatStore {

    fun encode(messages: List<ChatMessage>): String {
        val array = JSONArray()
        messages.takeLast(100).forEach { message ->
            array.put(
                JSONObject()
                    .put("role", message.role)
                    .put("content", message.content)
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

            if ((role == "user" || role == "assistant") && content.isNotBlank()) {
                ChatMessage(role, content)
            } else {
                null
            }
        }
    }.getOrDefault(emptyList())
}
