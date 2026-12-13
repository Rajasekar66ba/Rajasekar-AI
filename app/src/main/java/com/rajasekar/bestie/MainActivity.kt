package com.rajasekar.bestie

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import java.util.Locale

internal val Navy = Color(0xFF061321)
internal val Panel = Color(0xFF0B2032)
internal val Cyan = Color(0xFF36D9FF)
internal val Muted = Color(0xFF9BB6C8)

class MainActivity : ComponentActivity() {
    private var tts: TextToSpeech? = null
    private val launchTab = mutableStateOf("Home")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        launchTab.value = intent?.getStringExtra("open_tab")?.takeIf { it in listOf("Home", "Reminders", "Planner", "Notes") } ?: "Home"
        tts = TextToSpeech(this) { _ -> }
        setContent { RajasekarApp(initialTab = launchTab.value, onSpeak = { text ->
            val replyLocale = if (text.any { it in '\u0B80'..'\u0BFF' }) {
                Locale("ta", "IN")
            } else {
                Locale("en", "IN")
            }
            val languageStatus = tts?.isLanguageAvailable(replyLocale) ?: TextToSpeech.LANG_NOT_SUPPORTED
            tts?.language = if (languageStatus >= TextToSpeech.LANG_AVAILABLE) replyLocale else Locale("en", "IN")
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "rajasekar-ai")
        }) }
    }

    override fun onResume() {
        super.onResume()
        // Re-arm local reminders when the app returns to foreground or exact-alarm access changes.
        ReminderScheduler.rescheduleAll(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        launchTab.value = intent.getStringExtra("open_tab")?.takeIf { it in listOf("Home", "Reminders", "Planner", "Notes") } ?: "Home"
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}

@Composable
private fun RajasekarApp(initialTab: String, onSpeak: (String) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("rajasekar_ai", 0) }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(initialTab) }
    LaunchedEffect(initialTab) { tab = initialTab }
    var mode by remember { mutableStateOf("Bestie") }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Ready") }
    var voiceLanguage by remember { mutableStateOf(prefs.getString("voice_language", "auto") ?: "auto") }
    var messages by remember {
        mutableStateOf(
            prefs.getString("chat", null)?.let { ChatStore.decode(it) }
                ?: listOf(ChatMessage("assistant", "வணக்கம்! என்ன உதவி வேண்டும்?"))
        )
    }
    var pendingWhatsAppDraft by remember { mutableStateOf<WhatsAppDraft?>(null) }
    var matchingWhatsAppContacts by remember { mutableStateOf<List<WhatsAppContact>>(emptyList()) }
    var selectedWhatsAppContact by remember { mutableStateOf<WhatsAppContact?>(null) }

    BackHandler(enabled = tab == "Reminders" || tab == "Planner" || tab == "Notes") {
        tab = "Tools"
    }

    fun persistChat(updated: List<ChatMessage>) {
        messages = updated
        prefs.edit().putString("chat", ChatStore.encode(updated)).apply()
    }

    fun appendAssistantMessage(text: String) {
        persistChat(messages + ChatMessage("assistant", text))
    }

    fun resolveWhatsAppContacts(draft: WhatsAppDraft) {
        val matches = runCatching {
            WhatsAppAssistant.findContacts(context, draft.recipient)
        }.getOrDefault(emptyList())
        matchingWhatsAppContacts = matches
        selectedWhatsAppContact = if (matches.size == 1) matches.first() else null
        if (matches.isEmpty()) {
            appendAssistantMessage("‘${draft.recipient}’ என்ற பெயரில் phone contact கிடைக்கவில்லை. Contact-ஐச் சேமித்துள்ள பெயரைச் சரிபார்த்து மீண்டும் சொல்லுங்கள்.")
            pendingWhatsAppDraft = null
        } else if (matches.size > 1) {
            appendAssistantMessage("‘${draft.recipient}’ என்ற பெயரில் பல contacts கிடைத்துள்ளன. சரியான contact-ஐத் தேர்ந்தெடுக்கவும்.")
        }
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val draft = pendingWhatsAppDraft
        if (granted && draft != null) {
            resolveWhatsAppContacts(draft)
        } else if (!granted) {
            appendAssistantMessage("WhatsApp-ல் சரியான நபரைத் தேட Contacts அனுமதி தேவை. Android permission-ஐ அனுமதித்த பிறகு மீண்டும் முயற்சிக்கவும்.")
            pendingWhatsAppDraft = null
        }
    }

    // Voice commands are executed locally first. Only normal questions are sent to the Worker.
    // Route BOTH typed chat and spoken transcripts through the same local command engine.
    // Only ordinary conversation/questions are sent to the online AI Worker.
    var activeSpeechRecognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    // Each microphone tap owns one recognition session. Late callbacks from a
    // destroyed recognizer must never start a second (fallback) recording session.
    var recognitionSessionId by remember { mutableIntStateOf(0) }

    fun stopVoiceCapture() {
        recognitionSessionId++ // invalidate every callback already queued by Android
        activeSpeechRecognizer?.let { recognizer ->
            runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
        }
        activeSpeechRecognizer = null
    }

    fun speakAssistant(text: String) {
        // One-shot voice mode: speech output must never leave/restart the microphone.
        stopVoiceCapture()
        onSpeak(text)
    }

    fun submitChatPrompt(rawText: String, fromVoice: Boolean = false) {
        val prompt = rawText.trim()
        if (prompt.isBlank() || busy) return

        input = ""
        if (fromVoice) tab = "Chat"

        val updated = messages + ChatMessage("user", prompt)
        val commandResult = VoiceCommandEngine.execute(context, prompt)

        if (commandResult.handled) {
            persistChat(updated + ChatMessage("assistant", commandResult.response))
            commandResult.openTab?.let { tab = it }
            busy = false
            status = "Ready"
            if (fromVoice || prefs.getBoolean("speak_replies", false)) {
                speakAssistant(commandResult.response)
            }
            return
        }

        // Dynamic WhatsApp requests are parsed by the configured AI Worker, then
        // resolved against the user's contacts and shown for confirmation.
        if (WhatsAppAssistant.looksLikeMessageRequest(prompt)) {
            persistChat(updated)
            busy = true
            status = "Preparing WhatsApp message"
            scope.launch {
                val parsed = Api.ask(
                    context,
                    listOf(ChatMessage("user", prompt)),
                    "WhatsAppAction"
                )
                val draft = WhatsAppAssistant.parseDraft(parsed)
                busy = false
                status = "Ready"
                if (draft == null) {
                    appendAssistantMessage("யாருக்கு message அனுப்ப வேண்டும், என்ன சொல்ல வேண்டும் என்பதைத் தெளிவாகச் சொல்லுங்கள். இன்னும் message அனுப்பப்படவில்லை.")
                } else {
                    pendingWhatsAppDraft = draft
                    selectedWhatsAppContact = null
                    matchingWhatsAppContacts = emptyList()
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                        resolveWhatsAppContacts(draft)
                    } else {
                        contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    }
                }
            }
            return
        }

        // Not a supported local command: continue as a normal AI conversation.
        persistChat(updated)
        busy = true
        status = "Thinking"
        val requestMode = if (fromVoice) "Bestie" else mode
        scope.launch {
            val answer = Api.ask(context, updated, requestMode)
            val finalMessages = updated + ChatMessage("assistant", answer)
            persistChat(finalMessages)
            busy = false
            status = "Ready"
            if (fromVoice || prefs.getBoolean("speak_replies", false)) {
                val spokenAnswer = answer
                    .substringBefore("\n\nதேடலில் கிடைத்த இணைப்புகள்:")
                    .substringBefore("\n\nமேலும் தேட:")
                speakAssistant(spokenAnswer)
            }
        }
    }

    fun processVoiceTranscript(spoken: String) {
        submitChatPrompt(spoken, fromVoice = true)
    }

    fun speechErrorMessage(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "Microphone audio error. Check the microphone and try again."
        SpeechRecognizer.ERROR_CLIENT -> "Voice service stopped. Please tap the microphone again."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech service network error. Check your internet connection."
        SpeechRecognizer.ERROR_NO_MATCH -> "குரல் தெளிவாகக் கேட்கவில்லை. மீண்டும் முயற்சி செய்யுங்கள்."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Voice recognition is busy. Please try again in a moment."
        SpeechRecognizer.ERROR_SERVER -> "Speech service is unavailable. Please try again."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "குரல் கேட்கவில்லை. மீண்டும் பேசுங்கள்."
        else -> "Voice recognition failed (error $error). Please try again."
    }

    fun launchSpeechRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            status = "இந்த phone-ல் speech recognition service கிடைக்கவில்லை. Google app / Speech Services update செய்யுங்கள்."
            return
        }

        fun startRecognition(useOnDevice: Boolean, allowFallback: Boolean) {
            stopVoiceCapture()
            val thisSession = recognitionSessionId

            val recognizer = try {
                if (useOnDevice && android.os.Build.VERSION.SDK_INT >= 31 &&
                    SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(context)
                }
            } catch (_: Exception) {
                if (useOnDevice && allowFallback) {
                    startRecognition(useOnDevice = false, allowFallback = false)
                } else {
                    status = "Speech recognition service could not start."
                }
                return
            }

            activeSpeechRecognizer = recognizer
            status = "Listening"
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (thisSession == recognitionSessionId) status = "Listening"
                }
                override fun onBeginningOfSpeech() {
                    if (thisSession == recognitionSessionId) status = "Listening"
                }
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    if (thisSession == recognitionSessionId) status = "Processing voice…"
                }
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onResults(results: Bundle?) {
                    if (thisSession != recognitionSessionId || activeSpeechRecognizer !== recognizer) return
                    recognitionSessionId++ // close this one-shot session before destroying it
                    activeSpeechRecognizer = null
                    runCatching { recognizer.destroy() }
                    val spoken = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                    if (!spoken.isNullOrBlank()) {
                        processVoiceTranscript(spoken)
                    } else {
                        status = "குரல் தெளிவாகக் கேட்கவில்லை. மீண்டும் முயற்சி செய்யுங்கள்."
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) = Unit

                override fun onError(error: Int) {
                    // Android may deliver a late ERROR after onResults/destroy(). Ignore it.
                    if (thisSession != recognitionSessionId || activeSpeechRecognizer !== recognizer) return
                    recognitionSessionId++
                    activeSpeechRecognizer = null
                    runCatching { recognizer.destroy() }
                    // Silence/no-match is a completed user attempt, not a reason to
                    // silently reopen the microphone with the network recognizer.
                    if (error != SpeechRecognizer.ERROR_NO_MATCH &&
                        error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT && allowFallback) {
                        if (useOnDevice) {
                            status = "On-device voice unavailable. Trying phone speech service…"
                            startRecognition(useOnDevice = false, allowFallback = false)
                        } else {
                            status = "Phone speech service unavailable. Trying offline recognition…"
                            startRecognition(useOnDevice = true, allowFallback = false)
                        }
                    } else {
                        status = speechErrorMessage(error)
                    }
                }
            })

            val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                // Auto mode leaves the language unset so the recognizer can identify Tamil/English.
                if (voiceLanguage != "auto") {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, voiceLanguage)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, voiceLanguage)
                }
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                // Android 14+ supports language detection and in-utterance language switching.
                // These extras are optional: providers without support simply ignore them.
                if (android.os.Build.VERSION.SDK_INT >= 34 && voiceLanguage == "auto") {
                    putExtra("android.speech.extra.ENABLE_LANGUAGE_DETECTION", true)
                    putExtra("android.speech.extra.ENABLE_LANGUAGE_SWITCH", "balanced")
                    putStringArrayListExtra(
                        "android.speech.extra.LANGUAGE_DETECTION_ALLOWED_LANGUAGES",
                        arrayListOf("ta-IN", "en-IN")
                    )
                    putStringArrayListExtra(
                        "android.speech.extra.LANGUAGE_SWITCH_ALLOWED_LANGUAGES",
                        arrayListOf("ta-IN", "en-IN")
                    )
                }
            }
            try {
                recognizer.startListening(speechIntent)
            } catch (_: Exception) {
                if (activeSpeechRecognizer === recognizer) activeSpeechRecognizer = null
                runCatching { recognizer.destroy() }
                if (useOnDevice && allowFallback) {
                    startRecognition(useOnDevice = false, allowFallback = false)
                } else {
                    status = "Speech recognition could not start. Check microphone permission and speech service."
                }
            }
        }

        // Prefer the phone's primary recognizer for multilingual speech; use on-device
        // recognition only as a fallback when the primary service itself fails.
        val canUseOnDevice = android.os.Build.VERSION.SDK_INT >= 31 &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        startRecognition(useOnDevice = false, allowFallback = canUseOnDevice)
    }

    DisposableEffect(Unit) {
        onDispose {
            stopVoiceCapture()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchSpeechRecognition()
        else status = "Microphone permission not granted"
    }

    val launchVoiceInput: () -> Unit = {
        tab = "Chat"
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            launchSpeechRecognition()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Cyan, background = Navy, surface = Panel,
        onBackground = Color.White, onSurface = Color.White
    )) {
        Surface(modifier = Modifier.fillMaxSize(), color = Navy) {
            Column(Modifier.fillMaxSize()) {
                Header(status)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (tab) {
                    "Home" -> HomeScreen(
                        onOpen = { tab = it },
                        onMode = { mode = it; tab = "Chat" },
                        onVoice = { launchVoiceInput() }
                    )
                    "Chat" -> ChatScreen(
                        mode = mode, onMode = { mode = it }, messages = messages,
                        input = input, onInput = { input = it }, busy = busy,
                        onSend = { submitChatPrompt(input) },
                        onMic = { launchVoiceInput() }
                    )
                    "Memory" -> MemoryScreen(messages.size, onClear = {
                        messages = listOf(ChatMessage("assistant", "உரையாடல் வரலாறு அழிக்கப்பட்டது. இப்போது என்ன உதவி வேண்டும்?"))
                        prefs.edit().putString("chat", ChatStore.encode(messages)).apply()
                    })
                    "Tools" -> ToolsScreen(onOpen = { tab = it })
                    "Reminders" -> RemindersScreen(onBack = { tab = "Tools" })
                    "Planner" -> PlannerScreen(onBack = { tab = "Tools" })
                    "Notes" -> NotesScreen()
                    else -> ProfileScreen(
                        speakReplies = prefs.getBoolean("speak_replies", false),
                        onSpeakReplies = { prefs.edit().putBoolean("speak_replies", it).apply() },
                        voiceLanguage = voiceLanguage,
                        onVoiceLanguage = {
                            voiceLanguage = it
                            prefs.edit().putString("voice_language", it).apply()
                        }
                    )
                    }
                }
                NavigationBar(containerColor = Color(0xFF081A2A), contentColor = Cyan) {
                    listOf("Home", "Chat", "Memory", "Tools", "Profile").forEach { item ->
                        NavigationBarItem(
                            selected = tab == item || (item == "Tools" && tab in listOf("Reminders", "Planner", "Notes")),
                            onClick = { tab = item },
                            icon = {
                                Icon(
                                    when (item) {
                                        "Home" -> Icons.Default.Home
                                        "Chat" -> Icons.Default.Chat
                                        "Memory" -> Icons.Default.Psychology
                                        "Tools" -> Icons.Default.GridView
                                        else -> Icons.Default.Person
                                    }, contentDescription = item
                                )
                            },
                            label = { Text(item) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Cyan, selectedTextColor = Cyan,
                                indicatorColor = Color(0xFF15364B), unselectedTextColor = Muted
                            )
                        )
                    }
                }
            }
        }

        val draftForDialog = pendingWhatsAppDraft
        val chosenContact = selectedWhatsAppContact
        if (draftForDialog != null && matchingWhatsAppContacts.size > 1 && chosenContact == null) {
            AlertDialog(
                onDismissRequest = {
                    pendingWhatsAppDraft = null
                    matchingWhatsAppContacts = emptyList()
                },
                title = { Text("Choose contact") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("‘${draftForDialog.recipient}’ என்ற பெயரில் பல contacts உள்ளன.")
                        matchingWhatsAppContacts.forEach { contact ->
                            TextButton(
                                onClick = { selectedWhatsAppContact = contact },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(contact.displayName, color = Color.White)
                                    Text(contact.phoneNumber, color = Muted, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = {
                        pendingWhatsAppDraft = null
                        matchingWhatsAppContacts = emptyList()
                    }) { Text("Cancel") }
                }
            )
        }

        if (draftForDialog != null && chosenContact != null) {
            AlertDialog(
                onDismissRequest = {
                    pendingWhatsAppDraft = null
                    matchingWhatsAppContacts = emptyList()
                    selectedWhatsAppContact = null
                },
                title = { Text("Confirm WhatsApp message") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("To: ${chosenContact.displayName} (${chosenContact.phoneNumber})")
                        Text("Message:")
                        Text(draftForDialog.message, color = Cyan)
                        Text(
                            "Continue opens WhatsApp with this text filled in. You must tap Send in WhatsApp to send it.",
                            color = Muted,
                            fontSize = 12.sp
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val digits = chosenContact.phoneNumber.filter(Char::isDigit)
                        val url = Uri.parse("https://wa.me/$digits?text=${Uri.encode(draftForDialog.message)}")
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, url))
                            appendAssistantMessage("WhatsApp-ல் ${chosenContact.displayName} chat-ஐ message தயார் செய்து திறந்துவிட்டேன். அனுப்ப WhatsApp-ல் Send அழுத்துங்கள்.")
                        } catch (_: Exception) {
                            appendAssistantMessage("WhatsApp chat-ஐ திறக்க முடியவில்லை. WhatsApp install செய்யப்பட்டுள்ளதா, contact number சரியாக உள்ளதா சரிபார்க்கவும்.")
                        }
                        pendingWhatsAppDraft = null
                        matchingWhatsAppContacts = emptyList()
                        selectedWhatsAppContact = null
                    }) { Text("Open WhatsApp") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        pendingWhatsAppDraft = null
                        matchingWhatsAppContacts = emptyList()
                        selectedWhatsAppContact = null
                        appendAssistantMessage("சரி. WhatsApp message ரத்து செய்யப்பட்டது; எதுவும் அனுப்பப்படவில்லை.")
                    }) { Text("Cancel") }
                }
            )
        }
    }
}

@Composable
private fun Header(status: String) {
    Row(
        Modifier.fillMaxWidth().background(Navy).padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("RAJASEKAR AI", color = Cyan, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Your personal JARVIS companion", color = Muted, fontSize = 12.sp)
        }
        Surface(color = Color(0xFF10364A), shape = CircleShape) {
            Text("● $status", color = Cyan, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp), fontSize = 11.sp)
        }
    }
}

@Composable
private fun HomeScreen(onOpen: (String) -> Unit, onMode: (String) -> Unit, onVoice: () -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Box(
                Modifier.fillMaxWidth().background(
                    Brush.verticalGradient(listOf(Color(0xFF103C58), Color(0xFF091827))),
                    RoundedCornerShape(24.dp)
                ).border(1.dp, Cyan.copy(alpha = .45f), RoundedCornerShape(24.dp)).padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("◉", color = Cyan, fontSize = 76.sp)
                    Text("GOOD TO SEE YOU", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("How can I help today?", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onVoice, colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Navy)) {
                        Icon(Icons.Default.Mic, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Talk to JARVIS")
                    }
                }
            }
        }
        item { SectionTitle("AI MODES") }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                listOf(
                    listOf("Bestie" to "Personal companion", "Research" to "Search and understand"),
                    listOf("Planner" to "Tasks and goals", "Writer" to "Messages and emails")
                ).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        row.forEach { (name, desc) ->
                            ModeCard(name, desc, Modifier.weight(1f)) { onMode(name) }
                        }
                    }
                }
            }
        }
        item { SectionTitle("MY ASSISTANT HUB") }
        item {
            val tools = listOf(
                "Reminders" to Icons.Default.Notifications,
                "Planner" to Icons.Default.CalendarMonth,
                "Notes" to Icons.Default.StickyNote2,
                "Finance" to Icons.Default.AccountBalanceWallet,
                "Travel" to Icons.Default.Flight,
                "Goals" to Icons.Default.TrackChanges,
                "Health" to Icons.Default.FavoriteBorder,
                "Files" to Icons.Default.Folder
            )
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                tools.chunked(4).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (name, icon) ->
                            Card(
                                onClick = { onOpen(if (name == "Reminders" || name == "Planner" || name == "Notes") name else "Tools") },
                                modifier = Modifier.weight(1f),
                                colors = CardDefaults.cardColors(containerColor = Panel),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Column(Modifier.fillMaxWidth().padding(vertical = 13.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(icon, null, tint = Cyan)
                                    Spacer(Modifier.height(5.dp))
                                    Text(name, fontSize = 10.sp, color = Color.White)
                                }
                            }
                        }
                        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(15.dp)) {
                    Text("PERSONAL MEMORY", color = Cyan, fontWeight = FontWeight.Bold)
                    Text("Your chat history is stored on this device.", color = Muted, fontSize = 12.sp)
                    TextButton(onClick = { onOpen("Memory") }) { Text("Open memory") }
                }
            }
        }
    }
}

@Composable
private fun ModeCard(name: String, desc: String, modifier: Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick, modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(name.uppercase(), color = Cyan, fontWeight = FontWeight.Bold)
            Text(desc, color = Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun ChatScreen(
    mode: String, onMode: (String) -> Unit, messages: List<ChatMessage>,
    input: String, onInput: (String) -> Unit, busy: Boolean,
    onSend: () -> Unit, onMic: () -> Unit
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        ScrollableTabRow(selectedTabIndex = listOf("Bestie", "Research", "Planner", "Writer").indexOf(mode).coerceAtLeast(0),
            containerColor = Navy, contentColor = Cyan, edgePadding = 0.dp) {
            listOf("Bestie", "Research", "Planner", "Writer").forEach { name ->
                Tab(selected = mode == name, onClick = { onMode(name) }, text = { Text(name) })
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(messages) { msg ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (msg.role == "user") Arrangement.End else Arrangement.Start) {
                    Surface(
                        color = if (msg.role == "user") Color(0xFF124B65) else Panel,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.widthIn(max = 310.dp)
                    ) { ChatBubbleText(msg.content) }
                }
            }
            if (busy) item { Text("JARVIS is thinking…", color = Cyan, modifier = Modifier.padding(8.dp)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            OutlinedTextField(
                value = input, onValueChange = onInput, modifier = Modifier.weight(1f),
                placeholder = { Text("Message JARVIS…", color = Muted) },
                shape = RoundedCornerShape(16.dp), maxLines = 4,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Cyan, unfocusedBorderColor = Muted,
                    focusedTextColor = Color.White, unfocusedTextColor = Color.White
                )
            )
            IconButton(onClick = onMic) { Icon(Icons.Default.Mic, "Voice input", tint = Cyan) }
            IconButton(onClick = onSend, enabled = input.isNotBlank() && !busy) {
                Icon(Icons.Default.Send, "Send", tint = Cyan)
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ChatBubbleText(text: String) {
    val uriHandler = LocalUriHandler.current
    val annotated = remember(text) {
        buildAnnotatedString {
            append(text)
            val urlRegex = Regex("""https?://[^\s<>()]+""")
            urlRegex.findAll(text).forEach { match ->
                val cleanUrl = match.value.trimEnd('.', ',', ';', ':', ')', ']')
                if (cleanUrl.isNotBlank()) {
                    val start = match.range.first
                    val end = start + cleanUrl.length
                    addStringAnnotation("URL", cleanUrl, start, end)
                    addStyle(
                        SpanStyle(color = Cyan, textDecoration = TextDecoration.Underline),
                        start,
                        end
                    )
                }
            }
        }
    }

    ClickableText(
        text = annotated,
        modifier = Modifier.padding(13.dp),
        style = TextStyle(color = Color.White, fontSize = 15.sp),
        onClick = { offset ->
            annotated.getStringAnnotations("URL", offset, offset)
                .firstOrNull()
                ?.let { annotation ->
                    runCatching { uriHandler.openUri(annotation.item) }
                }
        }
    )
}

@Composable
private fun MemoryScreen(count: Int, onClear: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("PERSONAL MEMORY", color = Cyan, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text("Conversation history is saved locally on this phone.", color = Muted)
        InfoCard("Saved chat messages", count.toString())
        InfoCard("Storage", "On this device")
        InfoCard("Cloud memory sync", "Off")
        OutlinedButton(onClick = onClear) { Text("Clear local chat history") }
        Text("Note: This starter version stores chat history locally. Editable long-term personal facts and encrypted backup are planned for later phases.", color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun ToolsScreen(onOpen: (String) -> Unit) {
    val names = listOf(
        Triple("Reminders", "Create and manage personal reminders", true),
        Triple("Planner", "Organize tasks, appointments and goals", true),
        Triple("Notes", "Capture ideas and personal notes", true),
        Triple("Finance", "Track income, expenses and budgets", false),
        Triple("Travel", "Plan trips and save itineraries", false),
        Triple("Shopping", "Build personal shopping lists", false),
        Triple("Health & Fitness", "Keep personal wellness notes", false),
        Triple("Files & Knowledge", "Organize documents and saved information", false)
    )
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("PERSONAL ASSISTANT HUB", color = Cyan, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
        item { Text("உங்கள் தனிப்பட்ட கருவிகள்", color = Muted, fontSize = 12.sp) }
        items(names) { (name, desc, ready) ->
            Card(
                onClick = { if (ready) onOpen(name) },
                enabled = ready,
                colors = CardDefaults.cardColors(
                    containerColor = Panel,
                    disabledContainerColor = Panel
                ),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(Modifier.fillMaxWidth().padding(15.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (ready) Text("OPEN", color = Cyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    Text(desc, color = Muted, fontSize = 12.sp)
                    Text(
                        if (ready) "Ready to use · Local storage"
                        else "Planned for a later development phase",
                        color = if (ready) Cyan else Muted,
                        fontSize = 10.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileScreen(
    speakReplies: Boolean,
    onSpeakReplies: (Boolean) -> Unit,
    voiceLanguage: String,
    onVoiceLanguage: (String) -> Unit
) {
    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(15.dp)) {
        Text("MY PROFILE", color = Cyan, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        InfoCard("Assistant", "RAJASEKAR AI")
        InfoCard("AI reply language", "Tamil or Tanglish → Tamil script; English → English")
        InfoCard("Personal data", "Stored locally in app preferences")
        Text("Voice input language", color = Color.White, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = voiceLanguage == "auto",
                onClick = { onVoiceLanguage("auto") },
                label = { Text("Auto / Mixed") }
            )
            FilterChip(
                selected = voiceLanguage == "ta-IN",
                onClick = { onVoiceLanguage("ta-IN") },
                label = { Text("Tamil") }
            )
            FilterChip(
                selected = voiceLanguage == "en-IN",
                onClick = { onVoiceLanguage("en-IN") },
                label = { Text("English") }
            )
        }
        Text("Tamil + Tanglish + English கலந்து பேச Auto / Mixed தேர்வு செய்யவும். தனி மொழிக்கு Tamil அல்லது English தேர்வு செய்யலாம்.", color = Muted, fontSize = 12.sp)
        Text("Voice commands: ‘Jarvis reminder set pannu’, ‘naalaikku kaalai 7 mani ku ezhuppu’, ‘planner la task add pannu’, ‘pending tasks sollu’, ‘stop alarm’. Unknown questions are sent to Bestie AI and spoken back.", color = Muted, fontSize = 12.sp)
        Text("Voice control starts when you tap the microphone. Always-listening ‘Hey Jarvis’ wake word is a later phase.", color = Muted, fontSize = 11.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Speak replies", color = Color.White)
                Text("Read assistant replies aloud", color = Muted, fontSize = 12.sp)
            }
            Switch(checked = speakReplies, onCheckedChange = onSpeakReplies)
        }
        Text("Privacy: Chat history stays on this device. Messages are sent to your configured Worker when you use online AI.", color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun InfoCard(title: String, value: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Text(title, color = Muted, fontSize = 11.sp)
            Text(value, color = Color.White, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, color = Cyan, fontWeight = FontWeight.Bold, fontSize = 13.sp)
}
