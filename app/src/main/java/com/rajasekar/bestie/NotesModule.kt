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
