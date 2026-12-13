package com.rajasekar.bestie

import java.util.Calendar
import java.util.Locale

/** Pure Kotlin parser for Tamil, Tanglish and English JARVIS commands. */
internal enum class VoiceCommandType {
    UNKNOWN,
    OPEN_TAB,
    ADD_REMINDER,
    ADD_TASK,
    LIST_REMINDERS,
    LIST_TASKS,
    COMPLETE_TASK,
    STOP_ALARM,
    SNOOZE_ALARM,
    CANCEL_PENDING
}

internal data class VoiceCommand(
    val type: VoiceCommandType,
    val title: String = "",
    val tab: String? = null,
    val dueAtMillis: Long? = null,
    val timeMissing: Boolean = false,
    val timeAmbiguous: Boolean = false,
    val timeError: String? = null,
    val repeatDaily: Boolean = false
)

internal data class VoiceTimeResult(
    val found: Boolean,
    val millis: Long? = null,
    val ambiguous: Boolean = false,
    val error: String? = null
)

internal object VoiceCommandParser {
    private val numericTime = Regex("(?i)(?<![0-9])(\\d{1,2})(?::([0-5]\\d))?\\s*(am|pm)?")

    private val numberWords = listOf(
        "பன்னிரண்டு" to 12, "பதினொன்று" to 11, "பத்து" to 10,
        "ஒன்பது" to 9, "எட்டு" to 8, "ஏழு" to 7, "ஆறு" to 6,
        "ஐந்து" to 5, "நான்கு" to 4, "மூன்று" to 3, "இரண்டு" to 2, "ஒன்று" to 1,
        "pannirendu" to 12, "pathinonnu" to 11, "pathu" to 10,
        "onpathu" to 9, "ettu" to 8, "ezhu" to 7, "aaru" to 6,
        "anju" to 5, "ainju" to 5, "naalu" to 4, "naanku" to 4,
        "moonu" to 3, "moonru" to 3, "rendu" to 2, "onnu" to 1,
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
        "ten" to 10, "eleven" to 11, "twelve" to 12
    )

    fun parse(raw: String, nowMillis: Long = System.currentTimeMillis()): VoiceCommand {
        val text = raw.trim().lowercase(Locale.ROOT)
        if (text.isBlank()) return VoiceCommand(VoiceCommandType.UNKNOWN)

        if (containsAny(text, "cancel voice command", "cancel pending", "ரத்து செய்", "வேண்டாம்")) {
            return VoiceCommand(VoiceCommandType.CANCEL_PENDING)
        }
        if (containsAny(text, "snooze", "தள்ளிவை", "தள்ளி வை")) {
            return VoiceCommand(VoiceCommandType.SNOOZE_ALARM)
        }
        if (containsAny(text, "stop alarm", "alarm stop", "stop ringing", "dismiss alarm", "அலாரத்தை நிறுத்து", "அலாரம் நிறுத்து", "ஒலியை நிறுத்து", "நிறுத்து அலாரம்")) {
            return VoiceCommand(VoiceCommandType.STOP_ALARM)
        }

        // Notes navigation is checked before reminder/task routing so mixed Tamil/Tanglish
        // requests such as "enna notes", "notes sollu" and "note open pannu" open Notes.
        val notesTab = requestedTab(text)
        if (notesTab == "Notes" && (
                containsAny(text, "open", "show", "go to", "note on", "notes sollu", "note sollu", "என்ன notes", "என் notes", "குறிப்புகள் காட்டு", "குறிப்புகள் திற", "குறிப்புகளை காட்டு", "குறிப்புகள் சொல்லு", "குறிப்புகள்") ||
                text.trim() in listOf("notes", "note", "my notes", "என் குறிப்புகள்", "குறிப்புகள்")
            )) {
            return VoiceCommand(VoiceCommandType.OPEN_TAB, tab = "Notes")
        }

        if (isReminderListRequest(text)) return VoiceCommand(VoiceCommandType.LIST_REMINDERS, tab = "Reminders")
        if (isTaskListRequest(text)) return VoiceCommand(VoiceCommandType.LIST_TASKS, tab = "Planner")

        if (isReminderCreation(text)) {
            val wakeCommand = containsAny(text, "wake me", "wake up", "ezhuppu", "எழுப்பு", "எழுப்பி")
            val parsedTime = parseDateTime(raw, defaultMorning = false, nowMillis = nowMillis)
            return VoiceCommand(
                type = VoiceCommandType.ADD_REMINDER,
                title = extractTitle(raw, reminder = true).ifBlank { if (wakeCommand) "எழுப்பும் அலாரம்" else "நினைவூட்டல்" },
                dueAtMillis = parsedTime.millis,
                timeMissing = !parsedTime.found,
                timeAmbiguous = parsedTime.ambiguous,
                timeError = parsedTime.error,
                repeatDaily = containsAny(text, "every day", "daily", "repeat daily", "தினமும்", "ஒவ்வொரு நாளும்")
            )
        }

        if (isTaskCreation(text)) {
            val parsedTime = parseDateTime(raw, defaultMorning = false, nowMillis = nowMillis)
            return VoiceCommand(
                type = VoiceCommandType.ADD_TASK,
                title = extractTitle(raw, reminder = false),
                dueAtMillis = parsedTime.millis,
                timeError = parsedTime.error
            )
        }

        if (isTaskCompletion(text)) {
            val target = stripCommandPhrases(
                raw,
                listOf("hey jarvis", "jarvis", "complete task", "finish task", "mark task", "mark", "task", "done", "completed", "pani mudichu", "பணியை முடி", "பணி முடிந்தது", "முடிந்தது", "செய்துவிட்டேன்")
            ).trim(' ', '.', ',', '!', '?', ':', ';')
            return VoiceCommand(VoiceCommandType.COMPLETE_TASK, title = target, tab = "Planner")
        }

        val openTab = requestedTab(text)
        if (openTab != null && containsAny(text, "open", "show", "go to", "thira", "thir", "open pannu", "திற", "காட்டு", "செல்", "போ")) {
            return VoiceCommand(VoiceCommandType.OPEN_TAB, tab = openTab)
        }
        if (openTab != null && text.trim() in listOf("planner", "reminders", "reminder", "tools", "home", "chat", "profile", "memory", "பிளானர்", "நினைவூட்டல்")) {
            return VoiceCommand(VoiceCommandType.OPEN_TAB, tab = openTab)
        }

        return VoiceCommand(VoiceCommandType.UNKNOWN)
    }

    fun parseDateTime(
        raw: String,
        defaultMorning: Boolean = false,
        nowMillis: Long = System.currentTimeMillis()
    ): VoiceTimeResult {
        // Android speech recognition may return dotted meridiem forms such as
        // "1:53 a.m." / "7 p.m.". Normalize these before time detection so
        // they are treated exactly like the standard AM/PM forms.
        val text = normalizeMeridiem(raw)

        // Relative reminders: "in 10 minutes", "45 mins later", "2 hours-la",
        // and Tamil/Tanglish forms such as "10 நிமிடத்தில்" / "2 மணி நேரத்தில்".
        val relativeDuration = Regex(
            "(?i)(?<![0-9])(\\d{1,3})\\s*(minutes?|mins?|min|நிமிடங்கள்?|நிமிடத்தில்|நிமிடத்துல|நிமிஷங்கள்?|நிமிஷத்தில்|நிமிஷத்துல|hours?|hrs?|hr|மணி நேரங்கள்?|மணி நேரத்தில்|மணிநேரத்தில்|மணி நேரத்துல)"
        ).find(text)
        val hasRelativeCue = containsAny(
            text, "later", "from now", "in ", "கழித்து", "பிறகு", "அப்புறம்", "நேரத்தில்", "நிமிடத்தில்", "நிமிடத்துல", "நிமிஷத்தில்", "நிமிஷத்துல", "மணிநேரத்தில்", "மணி நேரத்துல"
        ) || Regex("(?i)(?:\\s+la\\b|-la\\b)").containsMatchIn(text)
        if (relativeDuration != null && hasRelativeCue) {
            val amount = relativeDuration.groupValues[1].toLongOrNull() ?: 0L
            val unit = relativeDuration.groupValues[2]
            val isHour = unit.contains("hour", true) || unit.contains("hr", true) || (unit.contains("மணி நேர") || unit.contains("மணிநேர"))
            val maxAmount = if (isHour) 168L else 10_080L
            if (amount <= 0L || amount > maxAmount) {
                return VoiceTimeResult(found = true, error = "நேர அளவைச் சரியாகச் சொல்லுங்கள். அதிகபட்சம் 7 நாட்கள் வரை அமைக்கலாம்.")
            }
            val durationMillis = amount * if (isHour) 3_600_000L else 60_000L
            return VoiceTimeResult(found = true, millis = nowMillis + durationMillis)
        }

        val dayOffset = when {
            containsAny(text, "day after tomorrow", "நாளை மறுநாள்", "மறுநாள்") -> 2
            containsAny(text, "tomorrow", "naalaikku", "nalai", "நாளை", "நாளைக்கு") -> 1
            else -> 0
        }
        val daily = containsAny(text, "every day", "daily", "தினமும்", "ஒவ்வொரு நாளும்")
        // A numeric HH:mm value is an explicit time even when the user says "3:20க்கு"
        // without adding the word "மணி". A bare 1..12 hour stays ambiguous until AM/PM
        // or a day-part (காலை/மாலை/இரவு) is stated; never silently guess.
        val hasColonTime = Regex("(?<![0-9])\\d{1,2}:[0-5]\\d(?![0-9])").containsMatchIn(text)
        val hasTimeCue = hasColonTime || containsAny(
            text, " am", "am ", " pm", "pm ", "at ", "mani", "மணி", "o'clock", "மணிக்கு", "காலை", "மாலை", "இரவு", "மதியம்"
        ) || Regex("(?i)\\b(am|pm)\\b").containsMatchIn(text)

        var hour: Int? = null
        var minute = 0
        var amPm: String? = null

        val numeric = numericTime.find(text)
        if (numeric != null && hasTimeCue) {
            hour = numeric.groupValues[1].toIntOrNull()
            minute = numeric.groupValues[2].takeIf { it.isNotBlank() }?.toIntOrNull() ?: 0
            amPm = numeric.groupValues[3].takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT)
        } else if (hasTimeCue) {
            val wordMatch = numberWords.firstOrNull { (word, _) ->
                if (word.any { it in '\u0B80'..'\u0BFF' }) text.contains(word)
                else Regex("(?i)(^|[^a-z])${Regex.escape(word)}([^a-z]|$)").containsMatchIn(text)
            }
            hour = wordMatch?.second
        }

        if (hour == null) return VoiceTimeResult(found = false)
        if (hour !in 0..23 || minute !in 0..59) {
            return VoiceTimeResult(found = true, error = "நேரத்தைச் சரியாகச் சொல்லுங்கள். உதாரணம்: காலை 7:30.")
        }

        val morning = containsAny(text, "morning", "kaalai", "காலை")
        val afternoon = containsAny(text, "afternoon", "mathiyam", "மதியம்")
        val evening = containsAny(text, "evening", "maalai", "மாலை", "night", "iravu", "இரவு")

        if (hour in 1..12 && amPm == null) {
            when {
                morning -> amPm = "am"
                afternoon || evening -> amPm = "pm"
                defaultMorning -> amPm = "am"
                else -> return VoiceTimeResult(found = true, ambiguous = true)
            }
        }

        var hour24 = hour
        if (hour in 1..12) {
            hour24 = when (amPm) {
                "am" -> if (hour == 12) 0 else hour
                "pm" -> if (hour == 12) 12 else hour + 12
                else -> hour
            }
        }

        val calendar = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            add(Calendar.DAY_OF_YEAR, dayOffset)
            set(Calendar.HOUR_OF_DAY, hour24)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (calendar.timeInMillis <= nowMillis && dayOffset == 0) {
            if (daily) {
                calendar.add(Calendar.DAY_OF_YEAR, 1)
            } else {
                return VoiceTimeResult(found = true, error = "இந்த நேரம் கடந்துவிட்டது. நாளை என்று சேர்த்துச் சொல்லுங்கள்.")
            }
        }
        return VoiceTimeResult(found = true, millis = calendar.timeInMillis)
    }

    private fun isReminderCreation(text: String): Boolean = containsAny(
        text,
        "remind me", "remind pannu", "reminder pannu", "reminder venum", "reminder set", "set reminder", "set a reminder", "create reminder",
        "alarm set", "set alarm", "set an alarm", "alarm podu", "wake me", "wake up", "ezhuppu", "nyabagam pannu",
        "நினைவூட்டல் அமை", "நினைவூட்டு", "அலாரம் அமை", "அலாரம் போடு", "என்னை எழுப்பு", "எழுப்பி விடு", "எழுப்பு", "நினைவில் வை",
        "ரிமைண்டர் செட்", "ரிமைண்டரை செட்", "ரிமைண்டர் வை", "ரிமைண்டர் போடு", "அலாரம் செட்", "அலாரத்தை செட்",
        "அலாரம் வை", "அலாரம் போட", "நினைவூட்டலை அமை", "நினைவூட்டல் வை", "நினைவூட்டல் போடு",
        "reminder podu", "reminder vai", "alarm vai", "alarm set pannu", "set alarm for me", "set reminder for me",
        "schedule a reminder", "schedule an alarm", "remind me at", "remind me in", "wake me at", "wake me in"
    )

    private fun isTaskCreation(text: String): Boolean = containsAny(
        text,
        "add task", "add a task", "create task", "new task", "task add", "planner la add", "planner la task",
        "pani ser", "pani add", "velai add", "பணி சேர்", "பணியைச் சேர்", "பணியை சேர்", "புதிய பணி",
        "வேலை சேர்", "பணியைச் சேர்க்க", "திட்டத்தில் பணி",
        "பிளானர்ல டாஸ்க் ஆட் பண்ணு", "பிளானர் ல டாஸ்க் ஆட் பண்ணு",
        "டாஸ்க் ஆட் பண்ணு", "டாஸ்க் சேர்க்க", "பிளானரில் பணி சேர்"
    )

    private fun isTaskCompletion(text: String): Boolean = containsAny(
        text, "complete task", "finish task", "mark task", "task done", "pani mudichu", "பணியை முடி", "பணி முடிந்தது"
    )

    private fun isReminderListRequest(text: String): Boolean =
        containsAny(
            text, "show reminders", "list reminders", "my reminders", "reminders sollu", "reminder sollu",
            "நினைவூட்டல்கள் காட்டு", "நினைவூட்டல் சொல்லு", "என் நினைவூட்டல்கள்", "நினைவூட்டல் பட்டியல்",
            "ரிமைண்டர் சொல்லு", "ரிமைண்டர்கள் சொல்லு", "ரிமைண்டர்ஸ் சொல்லு",
            "ரிமைண்டர் காட்டு", "ரிமைண்டர் பட்டியல்", "என்னுடைய ரிமைண்டர்கள்"
        )

    private fun isTaskListRequest(text: String): Boolean =
        containsAny(
            text, "pending tasks", "pending task", "show tasks", "list tasks", "my tasks", "tasks sollu", "task sollu",
            "பணிகள் காட்டு", "நிலுவைப் பணிகள்", "நிலுவை பணிகள்", "என் பணிகள்",
            "பெண்டிங் டாஸ்க்", "பெண்டிங் டாஸ்க்ஸ்", "பெண்டிங் டாஸ்க் சொல்லு",
            "பெண்டிங் டாஸ்க் என்ன", "பாக்கி டாஸ்க்", "முடிக்காத பணிகள்"
        )

    private fun requestedTab(text: String): String? = when {
        containsAny(text, "notes", "note", "my notes", "என் notes", "என்ன notes", "குறிப்பு", "குறிப்புகள்", "குறிப்பை", "குறிப்புகளை") -> "Notes"
        containsAny(text, "reminders", "reminder", "நினைவூட்டல்", "நினைவூட்டல்கள்") -> "Reminders"
        containsAny(text, "planner", "பிளானர்", "திட்டமிடல்", "பணிகள்") -> "Planner"
        containsAny(text, "tools", "கருவிகள்") -> "Tools"
        containsAny(text, "home", "வீடு", "முகப்பு") -> "Home"
        containsAny(text, "chat", "பேச்சு") -> "Chat"
        containsAny(text, "profile", "சுயவிவரம்") -> "Profile"
        containsAny(text, "memory", "நினைவகம்") -> "Memory"
        else -> null
    }

    private fun extractTitle(raw: String, reminder: Boolean): String {
        val commandPhrases = if (reminder) {
            listOf(
                "hey jarvis", "okay jarvis", "jarvis", "please", "remind me to", "remind me", "remind pannu",
                "set a reminder for", "set a reminder", "set reminder for", "set reminder", "create reminder for",
                "create reminder", "reminder set pannu", "reminder set", "alarm set pannu", "set an alarm for",
                "set an alarm", "set alarm for", "set alarm", "alarm set", "alarm", "reminder",
                "எனக்கு நினைவூட்டு", "நினைவூட்டல் அமை", "நினைவூட்டு", "அலாரம் அமை", "அலாரம் செட்", "அலாரம் வை", "அலாரம் போடு", "அலாரம்", "என்னை எழுப்பு",
                "ரிமைண்டர் செட்", "ரிமைண்டர் வை", "ரிமைண்டர் போடு", "நினைவூட்டல் வை", "நினைவூட்டல் போடு",
                "எழுப்பி விடு", "எழுப்பு", "நினைவில் வை", "nyabagam pannu", "ezhuppu", "wake me up", "wake up"
            )
        } else {
            listOf(
                "hey jarvis", "okay jarvis", "jarvis", "please", "add a new task", "add new task", "add a task",
                "add task", "create a task", "create task", "new task", "task add pannu", "add pannu task",
                "planner la task add pannu", "planner la add pannu", "planner la", "planner", "task", "pani add pannu",
                "pani ser", "velai add pannu", "புதிய பணி", "பணியைச் சேர்க்க", "பணியைச் சேர்", "பணியை சேர்",
                "பிளானர்ல டாஸ்க் ஆட் பண்ணு", "பிளானர் ல டாஸ்க் ஆட் பண்ணு",
                "டாஸ்க் ஆட் பண்ணு", "டாஸ்க் சேர்க்க", "பிளானரில் பணி சேர்",
                "பணி சேர்", "வேலை சேர்", "திட்டத்தில் பணி", "சேர்", "ஆட் பண்ணு"
            )
        }
        var title = stripCommandPhrases(normalizeMeridiem(raw), commandPhrases)
        title = title.replace(numericTime, " ")
        val removable = listOf(
            "tomorrow", "day after tomorrow", "today", "naalaikku", "nalai", "inniku", "indru",
            "every day", "daily", "repeat daily", "morning", "kaalai", "forenoon", "afternoon", "mathiyam",
            "evening", "maalai", "night", "iravu", "am", "pm", "o'clock", "mani ku", "manikku", "mani",
            "at", "on", "by", "ku", "க்கு", "மணிக்கு", "மணி", "நாளை மறுநாள்", "மறுநாள்", "நாளைக்கு", "நாளை",
            "இன்று", "தினமும்", "ஒவ்வொரு நாளும்", "காலை", "மதியம்", "மாலை", "இரவு", "காலையில்", "இரவில்",
            "மணிக்கு", "என்று", "பண்ணு", "பண்ணுங்க", "செய்", "சொல்லு", "க்கு", "டாஸ்க்", "பிளானர்ல",
            "minutes", "minute", "mins", "min", "hours", "hour", "hrs", "hr", "later", "from now", "in", "la",
            "நிமிடங்கள்", "நிமிடம்", "நிமிடத்தில்", "நிமிடத்துல", "நிமிஷங்கள்", "நிமிஷம்", "நிமிஷத்தில்", "நிமிஷத்துல",
            "மணி நேரங்கள்", "மணி நேரம்", "மணி நேரத்தில்", "மணிநேரத்தில்", "மணி நேரத்துல", "கழித்து", "பிறகு", "அப்புறம்"
        )
        removable.forEach { phrase ->
            title = phraseRegex(phrase).replace(title, " ")
        }
        title = title.replace(Regex("\\s+"), " ").trim(' ', '.', ',', '!', '?', ':', ';', '-', '"', '\'')
        return title
    }

    private fun normalizeMeridiem(value: String): String = value
        .lowercase(Locale.ROOT)
        .replace(Regex("(?i)\\ba\\s*\\.\\s*m\\.?"), "am")
        .replace(Regex("(?i)\\bp\\s*\\.\\s*m\\.?"), "pm")
        .replace(Regex("(?i)\\ba\\s+m\\b"), "am")
        .replace(Regex("(?i)\\bp\\s+m\\b"), "pm")

    private fun stripCommandPhrases(raw: String, phrases: List<String>): String {
        var result = raw
        phrases.sortedByDescending { it.length }.forEach { phrase ->
            result = phraseRegex(phrase).replace(result, " ")
        }
        return result
    }

    private fun phraseRegex(phrase: String): Regex = Regex(
        "(?i)(?<![\\p{L}])${Regex.escape(phrase)}(?![\\p{L}])"
    )

    private fun containsAny(text: String, vararg phrases: String): Boolean =
        phrases.any { phrase -> text.contains(phrase, ignoreCase = true) }
}
