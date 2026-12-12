package com.rajasekar.bestie

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Xml
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper

internal data class LocalKnowledgeFile(
    val id: String,
    val name: String,
    val mimeType: String,
    val extractedText: String,
    val addedAt: Long
)

/** Extracted text and metadata stay in this app's private on-device preferences. */
internal object FilesKnowledgeStore {
    private const val PREFS = "rajasekar_files_knowledge"
    private const val KEY_FILES = "files_v1"
    private const val MAX_FILE_BYTES = 15 * 1024 * 1024
    private const val MAX_TEXT_CHARS = 250_000

    fun load(context: Context): List<LocalKnowledgeFile> = runCatching {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_FILES, "[]") ?: "[]"
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val id = item.optString("id")
            val name = item.optString("name")
            if (id.isBlank() || name.isBlank()) return@mapNotNull null
            LocalKnowledgeFile(
                id = id,
                name = name,
                mimeType = item.optString("mimeType"),
                extractedText = item.optString("text").take(MAX_TEXT_CHARS),
                addedAt = item.optLong("addedAt")
            )
        }.sortedByDescending { it.addedAt }
    }.getOrDefault(emptyList())

    private fun save(context: Context, files: List<LocalKnowledgeFile>) {
        val array = JSONArray()
        files.forEach { file ->
            array.put(
                JSONObject()
                    .put("id", file.id)
                    .put("name", file.name)
                    .put("mimeType", file.mimeType)
                    .put("text", file.extractedText.take(MAX_TEXT_CHARS))
                    .put("addedAt", file.addedAt)
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_FILES, array.toString()).apply()
    }

    fun delete(context: Context, id: String) {
        save(context, load(context).filterNot { it.id == id })
    }

    fun import(context: Context, uri: Uri): LocalKnowledgeFile {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            ?: "Selected document"
        val mime = resolver.getType(uri).orEmpty()
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_FILE_BYTES) { "File is larger than 15 MB. Please choose a smaller file." }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: error("Could not open the selected file.")

        val extracted = when (extension) {
            "pdf" -> extractPdf(context, bytes)
            "docx" -> extractDocx(bytes)
            "txt", "md", "csv", "json", "xml", "html", "htm" -> extractText(extension, bytes)
            else -> error("Unsupported file type. Choose PDF, DOCX, TXT, MD, CSV, JSON, XML or HTML.")
        }.trim().take(MAX_TEXT_CHARS)

        if (extracted.isBlank()) error("No readable text was found in this file.")
        val item = LocalKnowledgeFile(
            id = UUID.randomUUID().toString(),
            name = name,
            mimeType = mime.ifBlank { extension },
            extractedText = extracted,
            addedAt = System.currentTimeMillis()
        )
        save(context, load(context) + item)
        return item
    }

    private fun extractText(extension: String, bytes: ByteArray): String {
        val raw = bytes.toString(Charsets.UTF_8)
        return if (extension == "html" || extension == "htm") {
            raw.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
                .replace(Regex("(?s)<[^>]+>"), " ")
                .replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replace(Regex("\\s+"), " ")
        } else raw
    }

    private fun extractDocx(bytes: ByteArray): String {
        val zip = ZipInputStream(ByteArrayInputStream(bytes))
        var documentXml: ByteArray? = null
        zip.use { stream ->
            while (true) {
                val entry = stream.nextEntry ?: break
                if (entry.name == "word/document.xml") {
                    val output = ByteArrayOutputStream()
                    stream.copyTo(output)
                    documentXml = output.toByteArray()
                    break
                }
            }
        }
        val xml = documentXml ?: error("The DOCX document body could not be read.")
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(xml), "UTF-8")
        val result = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "t") {
                result.append(parser.nextText()).append(' ')
            } else if (event == XmlPullParser.END_TAG && parser.name == "p") {
                result.append('\n')
            }
            event = parser.next()
        }
        return result.toString()
    }

    private fun extractPdf(context: Context, bytes: ByteArray): String {
        PDFBoxResourceLoader.init(context)
        PDDocument.load(ByteArrayInputStream(bytes)).use { document ->
            return PDFTextStripper().getText(document)
        }
    }
}

internal object FilesKnowledgeEngine {
    fun execute(context: Context, rawText: String): VoiceExecutionResult? {
        val text = rawText.trim()
        val normalized = text.lowercase(Locale.ROOT)
        val files = FilesKnowledgeStore.load(context)
        val listPhrases = listOf("show my files", "list my files", "my documents", "என் கோப்புகள் காட்டு", "கோப்புகள் காட்டு")
        if (listPhrases.any { normalized == it || normalized.contains(it) }) {
            if (files.isEmpty()) return VoiceExecutionResult(true, "இன்னும் எந்த document-ம் சேர்க்கப்படவில்லை. Tools → Files & Knowledge-ல் file தேர்வு செய்யுங்கள்.", "Files")
            return VoiceExecutionResult(true, "உங்கள் phone-ல் சேமித்துள்ள files: " + files.take(12).joinToString(", ") { it.name }, "Files")
        }

        val searchPrefixes = listOf("search my files for ", "search files for ", "find in my files ", "ask my files: ", "என் கோப்புகளில் ")
        val prefix = searchPrefixes.firstOrNull { normalized.startsWith(it) }
        if (prefix != null) {
            val query = text.drop(prefix.length).trim().trimEnd('?', '.', ' ')
            if (query.isBlank()) return VoiceExecutionResult(true, "எந்த வார்த்தை அல்லது விஷயத்தைத் தேட வேண்டும்?", "Files")
            if (files.isEmpty()) return VoiceExecutionResult(true, "முதலில் Tools → Files & Knowledge-ல் document சேர்க்கவும்.", "Files")
            val terms = query.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+"))
                .filter { it.length > 1 }.distinct().take(8)
            val matches = files.flatMap { file ->
                file.extractedText.split(Regex("(?<=[.!?\\n])\\s+"))
                    .filter { sentence -> terms.any { sentence.contains(it, ignoreCase = true) } }
                    .take(3).map { "${file.name}: ${it.trim().take(420)}" }
            }.take(6)
            val answer = if (matches.isEmpty()) "சேர்த்த documents-ல் ‘$query’ என்ற தகவல் கிடைக்கவில்லை. வேறு keyword முயற்சி செய்யுங்கள்."
                else "உங்கள் documents-ல் கிடைத்த தகவல்:\n" + matches.joinToString("\n\n")
            return VoiceExecutionResult(true, answer, "Files")
        }

        val summaryPrefix = listOf("summarize file ", "summary of file ", "read file ")
            .firstOrNull { normalized.startsWith(it) }
        if (summaryPrefix != null) {
            val requested = text.drop(summaryPrefix.length).trim().trimEnd('.', ' ')
            val file = files.firstOrNull { it.name.contains(requested, ignoreCase = true) }
                ?: return VoiceExecutionResult(true, "‘$requested’ என்ற file கிடைக்கவில்லை. ‘show my files’ என்று கேட்டு பெயரைப் பாருங்கள்.", "Files")
            val preview = file.extractedText.take(1800)
            return VoiceExecutionResult(true, "${file.name} – document text:\n$preview", "Files")
        }
        return null
    }
}

@Composable
internal fun FilesKnowledgeScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf(FilesKnowledgeStore.load(context)) }
    var search by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Files are stored on this phone only. No automatic cloud upload.") }
    var busy by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            scope.launch {
                busy = true
                status = "Reading document…"
                val result = withContext(Dispatchers.IO) {
                    runCatching { FilesKnowledgeStore.import(context, uri) }
                }
                files = FilesKnowledgeStore.load(context)
                status = result.fold(
                    { "Added: ${it.name}" },
                    { it.message ?: "Could not read this file." }
                )
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) { files = FilesKnowledgeStore.load(context) }
    val visible = files.filter {
        search.isBlank() || it.name.contains(search, true) || it.extractedText.contains(search, true)
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("FILES & KNOWLEDGE", color = Cyan, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text("PDF, DOCX, TXT, MD, CSV, JSON, XML and HTML files", color = Muted, fontSize = 12.sp)
        Button(onClick = { picker.launch(arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "text/plain", "text/markdown", "text/csv", "application/json", "application/xml", "text/xml", "text/html")) }, enabled = !busy) {
            Icon(Icons.Default.FolderOpen, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(if (busy) "Reading…" else "Choose a document")
        }
        Text(status, color = Muted, fontSize = 11.sp)
        OutlinedTextField(value = search, onValueChange = { search = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search files and contents") })
        Text("SAVED DOCUMENTS (${visible.size})", color = Cyan, fontWeight = FontWeight.Bold)
        if (visible.isEmpty()) {
            Text(if (search.isBlank()) "No documents yet. Choose a file to add it." else "No matching document text found.", color = Muted, fontSize = 13.sp)
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(visible, key = { it.id }) { file ->
                    Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(file.name, color = Color.White, fontWeight = FontWeight.Bold)
                                    Text("${file.extractedText.length} characters · on-device", color = Muted, fontSize = 10.sp)
                                }
                                IconButton(onClick = {
                                    FilesKnowledgeStore.delete(context, file.id)
                                    files = FilesKnowledgeStore.load(context)
                                    status = "Removed ${file.name} from this phone."
                                }) { Icon(Icons.Default.Delete, contentDescription = "Remove file", tint = Color(0xFFFF8A80)) }
                            }
                            Text(file.extractedText.take(260), color = Muted, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}
