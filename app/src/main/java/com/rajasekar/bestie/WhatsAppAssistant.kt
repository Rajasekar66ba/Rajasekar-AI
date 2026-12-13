package com.rajasekar.bestie

import android.content.Context
import android.provider.ContactsContract
import org.json.JSONObject
import java.util.Locale

internal data class WhatsAppDraft(
    val recipient: String,
    val message: String
)

internal data class WhatsAppContact(
    val displayName: String,
    val phoneNumber: String
)

internal object WhatsAppAssistant {

    /**
     * Only route clear outbound-message requests to the structured action parser.
     * Ordinary conversation mentioning WhatsApp remains normal AI chat.
     */
    fun looksLikeMessageRequest(text: String): Boolean {
        val value = text.lowercase(Locale.ROOT)
        val hasMessageVerb = listOf(
            "message", "msg", "text", "send", "whatsapp", "reply",
            "செய்தி", "மெசேஜ்", "மெசேஜ் பண்ணு", "அனுப்பு", "சொல்லி அனுப்பு", "பதில் அனுப்பு",
            "msg pannu", "message pannu", "text pannu", "reply pannu", "anuppu", "anupu"
        ).any { value.contains(it) }
        val hasRecipientHint = listOf(
            " to ", "-ku", "க்கு", "கிட்ட", "ிடம்", "க்கு ஒரு", "send "
        ).any { value.contains(it) } ||
            Regex("\\b(ku|kku|kitta|idam)\\b").containsMatchIn(value)
        return hasMessageVerb && hasRecipientHint
    }

    fun parseDraft(raw: String): WhatsAppDraft? {
        val jsonText = raw.trim()
            .removePrefix("```json").removePrefix("```")
            .removeSuffix("```").trim()
        val json = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        if (!json.optBoolean("is_message_request", false)) return null
        val recipient = json.optString("recipient").trim()
        val message = json.optString("message").trim()
        if (recipient.isBlank() || message.isBlank()) return null
        return WhatsAppDraft(recipient, message)
    }

    fun findContacts(context: Context, requestedName: String): List<WhatsAppContact> {
        val wanted = normalize(requestedName)
        if (wanted.isBlank()) return emptyList()

        val results = mutableListOf<WhatsAppContact>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )

        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC"
        )?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            if (nameIndex >= 0 && numberIndex >= 0) {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIndex)?.trim().orEmpty()
                    val number = cursor.getString(numberIndex)?.trim().orEmpty()
                    if (name.isBlank() || number.isBlank()) continue
                    val candidate = normalize(name)
                    if (candidate == wanted || candidate.contains(wanted) || wanted.contains(candidate)) {
                        results += WhatsAppContact(name, number)
                    }
                }
            }
        }

        // Prefer exact display-name matches; de-duplicate multiple phone rows for the same number.
        val exact = results.filter { normalize(it.displayName) == wanted }
        return (if (exact.isNotEmpty()) exact else results)
            .distinctBy { it.phoneNumber.filter(Char::isDigit) }
            .take(8)
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
