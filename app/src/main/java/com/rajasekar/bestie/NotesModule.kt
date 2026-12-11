package com.rajasekar.bestie

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

internal data class PersonalNote(
    val id: String,
    val title: String,
    val content: String,
    val updatedAt: Long
)

/** Notes are stored only in this app's private SharedPreferences on the phone. */
internal object NotesStore {
    private const val PREFS = "rajasekar_personal_notes"
    private const val KEY_NOTES = "notes_v1"

    fun load(context: Context): List<PersonalNote> = runCatching {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_NOTES, "[]") ?: "[]"
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            val title = item.optString("title")
            if (id.isBlank() || title.isBlank()) return@mapNotNull null
            PersonalNote(
                id = id,
                title = title,
                content = item.optString("content"),
                updatedAt = item.optLong("updatedAt")
            )
        }.sortedByDescending { it.updatedAt }
    }.getOrDefault(emptyList())

    fun save(context: Context, notes: List<PersonalNote>) {
        val array = JSONArray()
        notes.forEach { note ->
            array.put(
                JSONObject()
                    .put("id", note.id)
                    .put("title", note.title)
                    .put("content", note.content)
                    .put("updatedAt", note.updatedAt)
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_NOTES, array.toString()).apply()
    }
}


/** Local chat/voice note commands. Notes never leave the phone. */
internal object NotesCommandEngine {
    private const val PREFS = "rajasekar_notes_commands"
    private const val PENDING_STEP = "pending_step"
    private const val PENDING_TITLE = "pending_title"

    fun execute(context: Context, rawText: String): VoiceExecutionResult? {
        val text = rawText.trim()
        if (text.isBlank()) return null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val step = prefs.getString(PENDING_STEP, null)
        val normalized = text.lowercase(Locale.ROOT)

        if (normalized in listOf("cancel", "cancel note", "ரத்து", "வேண்டாம்")) {
            if (step != null) {
                prefs.edit().remove(PENDING_STEP).remove(PENDING_TITLE).apply()
                return VoiceExecutionResult(true, "சரி. Note உருவாக்குவதை ரத்து செய்துவிட்டேன்.")
            }
        }

        if (isListRequest(normalized)) {
            val notes = NotesStore.load(context)
            if (notes.isEmpty()) return VoiceExecutionResult(true, "இன்னும் Notes எதுவும் சேமிக்கப்படவில்லை.", "Notes")
            val summary = notes.take(8).joinToString(". ") { note ->
                val body = note.content.take(100)
                if (body.isBlank()) note.title else "${note.title}: $body"
            }
            return VoiceExecutionResult(true, "சேமித்த Notes: $summary", "Notes")
        }

        val deletePrefix = listOf("delete note", "remove note", "குறிப்பை நீக்கு", "நோட்டை நீக்கு")
            .firstOrNull { normalized.startsWith(it) }
        if (deletePrefix != null) {
            val target = text.drop(deletePrefix.length).trim().trim(':', '-', ' ')
            if (target.isBlank()) return VoiceExecutionResult(true, "எந்த Note-ஐ நீக்க வேண்டும்? பெயரைச் சொல்லுங்கள்.", "Notes")
            val notes = NotesStore.load(context)
            val match = notes.firstOrNull { it.title.equals(target, true) || it.title.contains(target, true) }
                ?: return VoiceExecutionResult(true, "‘$target’ என்ற Note கிடைக்கவில்லை.", "Notes")
            NotesStore.save(context, notes.filterNot { it.id == match.id })
            return VoiceExecutionResult(true, "‘${match.title}’ Note-ஐ நீக்கிவிட்டேன்.", "Notes")
        }

        // One-shot form: "save note title: Shopping content: Buy milk".
        val inline = Regex("""(?is)^(?:please\s+)?(?:save|add|create)\s+note\s+(?:title\s*[:=-]?\s*)?(.+?)\s+(?:content|details|note)\s*[:=-]\s*(.+)$""")
            .find(text)
        if (inline != null) {
            val title = inline.groupValues[1].trim().trim(':', '-', ' ')
            val content = inline.groupValues[2].trim()
            return saveNote(context, title, content)
        }

        if (step == "TITLE") {
            val title = text.removePrefixIgnoreCase("title").trim().trim(':', '-', ' ')
            if (title.isBlank()) return VoiceExecutionResult(true, "Note-க்கு ஒரு title சொல்லுங்கள்.", "Notes")
            prefs.edit().putString(PENDING_TITLE, title).putString(PENDING_STEP, "CONTENT").apply()
            return VoiceExecutionResult(true, "சரி. ‘$title’ என்ற title வைத்துவிட்டேன். இப்போது Note content என்ன?", "Notes")
        }
        if (step == "CONTENT") {
            val title = prefs.getString(PENDING_TITLE, null).orEmpty()
            prefs.edit().remove(PENDING_STEP).remove(PENDING_TITLE).apply()
            return saveNote(context, title, text)
        }

        if (isCreateRequest(normalized)) {
            val titleMatch = Regex("""(?is)\btitle\s*[:=-]?\s*(.+?)(?:\s+\b(?:content|details)\b\s*[:=-]?\s*(.*))?$""").find(text)
            if (titleMatch != null && titleMatch.groupValues[1].isNotBlank() && titleMatch.groupValues[2].isNotBlank()) {
                return saveNote(context, titleMatch.groupValues[1].trim(), titleMatch.groupValues[2].trim())
            }
            if (titleMatch != null && titleMatch.groupValues[1].isNotBlank()) {
                val title = titleMatch.groupValues[1].trim()
                prefs.edit().putString(PENDING_TITLE, title).putString(PENDING_STEP, "CONTENT").apply()
                return VoiceExecutionResult(true, "சரி. ‘$title’ என்ற title வைத்துவிட்டேன். இப்போது Note content என்ன?", "Notes")
            }
            prefs.edit().putString(PENDING_STEP, "TITLE").apply()
            return VoiceExecutionResult(true, "எந்த Note-ஐ சேர்க்க வேண்டும்? அதன் title-ஐச் சொல்லுங்கள்.", "Notes")
        }
        return null
    }

    private fun isCreateRequest(text: String): Boolean = listOf(
        "save note", "add note", "create note", "new note", "remember this", "save this note",
        "note save", "குறிப்பு சேமி", "குறிப்பை சேமி", "புதிய குறிப்பு", "நினைவில் வை"
    ).any { text.contains(it) }

    private fun isListRequest(text: String): Boolean = listOf(
        "show notes", "show my notes", "list notes", "my notes", "read notes", "குறிப்புகளைக் காட்டு", "என் குறிப்புகள்"
    ).any { text.contains(it) }

    private fun saveNote(context: Context, title: String, content: String): VoiceExecutionResult {
        val cleanTitle = title.trim()
        val cleanContent = content.trim()
        if (cleanTitle.isBlank() || cleanContent.isBlank()) {
            return VoiceExecutionResult(true, "Note title மற்றும் content இரண்டும் தேவை. மீண்டும் சொல்லுங்கள்.", "Notes")
        }
        val now = System.currentTimeMillis()
        val notes = NotesStore.load(context)
        val existing = notes.firstOrNull { it.title.equals(cleanTitle, ignoreCase = true) }
        val updated = if (existing == null) {
            notes + PersonalNote(UUID.randomUUID().toString(), cleanTitle, cleanContent, now)
        } else {
            notes.map { if (it.id == existing.id) it.copy(content = cleanContent, updatedAt = now) else it }
        }
        NotesStore.save(context, updated)
        return VoiceExecutionResult(true, "சரி. ‘$cleanTitle’ Note இந்த phone-ல் சேமிக்கப்பட்டது.", "Notes")
    }

    private fun String.removePrefixIgnoreCase(prefix: String): String =
        if (startsWith(prefix, ignoreCase = true)) drop(prefix.length) else this
}

@Composable
internal fun NotesScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var notes by remember { mutableStateOf(NotesStore.load(context)) }
    var search by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var editingId by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<PersonalNote?>(null) }

    fun persist(updated: List<PersonalNote>) {
        notes = updated.sortedByDescending { it.updatedAt }
        NotesStore.save(context, notes)
    }

    val visibleNotes = notes.filter {
        search.isBlank() ||
            it.title.contains(search, ignoreCase = true) ||
            it.content.contains(search, ignoreCase = true)
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("NOTES & KNOWLEDGE", color = Cyan, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text("உங்கள் குறிப்புகள் இந்த போனில் மட்டும் சேமிக்கப்படும்.", color = Muted, fontSize = 12.sp)

        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Search notes") }
        )
        OutlinedTextField(
            value = title,
            onValueChange = { title = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Title") }
        )
        OutlinedTextField(
            value = content,
            onValueChange = { content = it },
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
            label = { Text("Write your note") }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val cleanTitle = title.trim()
                    if (cleanTitle.isNotEmpty()) {
                        val now = System.currentTimeMillis()
                        val existingId = editingId
                        val updated = if (existingId == null) {
                            notes + PersonalNote(UUID.randomUUID().toString(), cleanTitle, content.trim(), now)
                        } else {
                            notes.map {
                                if (it.id == existingId) it.copy(title = cleanTitle, content = content.trim(), updatedAt = now)
                                else it
                            }
                        }
                        persist(updated)
                        title = ""
                        content = ""
                        editingId = null
                    }
                },
                enabled = title.isNotBlank()
            ) {
                Text(if (editingId == null) "Save note" else "Update note")
            }
            if (editingId != null) {
                OutlinedButton(onClick = {
                    title = ""
                    content = ""
                    editingId = null
                }) { Text("Cancel") }
            }
        }

        Text("SAVED NOTES (${visibleNotes.size})", color = Cyan, fontWeight = FontWeight.Bold)
        if (visibleNotes.isEmpty()) {
            Text(
                if (search.isBlank()) "இன்னும் குறிப்புகள் இல்லை. மேலே புதிய குறிப்பைச் சேமிக்கவும்."
                else "இந்தத் தேடலுக்கு குறிப்புகள் கிடைக்கவில்லை.",
                color = Muted,
                fontSize = 13.sp
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(visibleNotes, key = { it.id }) { note ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Panel),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    note.title,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = {
                                    title = note.title
                                    content = note.content
                                    editingId = note.id
                                }) {
                                    Icon(Icons.Default.Edit, contentDescription = "Edit note", tint = Cyan)
                                }
                                IconButton(onClick = { deleteTarget = note }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete note", tint = Color(0xFFFF8A80))
                                }
                            }
                            if (note.content.isNotBlank()) {
                                Text(note.content, color = Color.White, fontSize = 14.sp)
                                Spacer(Modifier.height(5.dp))
                            }
                            Text(
                                "Updated ${SimpleDateFormat("dd MMM yyyy, h:mm a", Locale.getDefault()).format(Date(note.updatedAt))}",
                                color = Muted,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }
        }
    }

    deleteTarget?.let { note ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete note?") },
            text = { Text("“${note.title}” will be removed from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    persist(notes.filterNot { it.id == note.id })
                    if (editingId == note.id) {
                        title = ""
                        content = ""
                        editingId = null
                    }
                    deleteTarget = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            }
        )
    }
}
