package com.rajasekar.bestie

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Runs supported personal commands locally. Unknown questions are sent to the AI Worker. */
internal data class VoiceExecutionResult(
    val handled: Boolean,
    val response: String = "",
    val openTab: String? = null
)

internal object VoiceCommandEngine {
    private const val VOICE_PREFS = "rajasekar_voice_commands"
    private const val PENDING_KIND = "pending_kind"
    private const val PENDING_TITLE = "pending_title"
    private const val PENDING_REPEAT = "pending_repeat"

    fun execute(context: Context, spokenText: String): VoiceExecutionResult {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(VOICE_PREFS, Context.MODE_PRIVATE)

        // Execute Android phone actions before parsing reminders/tasks or sending
        // unknown text to the online AI. This connects the phone-control module
        // to the same path used by both typed chat and voice transcripts.
        PhoneControlEngine.execute(appContext, spokenText)?.let { phoneResult ->
            if (phoneResult.handled) return phoneResult
        }

        val command = VoiceCommandParser.parse(spokenText)

        if (command.type == VoiceCommandType.CANCEL_PENDING) {
            clearPending(prefs)
            return VoiceExecutionResult(true, "சரி. நிலுவையில் இருந்த குரல் கட்டளையை ரத்து செய்துவிட்டேன்.")
        }

        // If JARVIS previously asked for a reminder time, interpret the next time-only
        // utterance as the answer. A new explicit command takes priority over the pending slot.
        val pendingTitle = prefs.getString(PENDING_TITLE, null)
        if (!pendingTitle.isNullOrBlank() && command.type != VoiceCommandType.UNKNOWN && command.type != VoiceCommandType.ADD_REMINDER) {
            clearPending(prefs)
        }
        if (!pendingTitle.isNullOrBlank() && command.type == VoiceCommandType.UNKNOWN) {
            val followUpTime = VoiceCommandParser.parseDateTime(spokenText)
            if (followUpTime.millis != null) {
                val repeat = prefs.getBoolean(PENDING_REPEAT, false)
                clearPending(prefs)
                return createReminder(appContext, pendingTitle, followUpTime.millis, repeat)
            }
            if (followUpTime.ambiguous) {
                return VoiceExecutionResult(true, "காலை நேரமா, மாலை நேரமா? உதாரணமாக ‘காலை 7 மணி’ அல்லது ‘மாலை 7 மணி’ என்று சொல்லுங்கள்.")
            }
            if (followUpTime.error != null) {
                return VoiceExecutionResult(true, followUpTime.error)
            }
            // It was not a time answer; clear the old slot and let the normal AI chat handle it.
            clearPending(prefs)
        }

        return when (command.type) {
            VoiceCommandType.UNKNOWN -> VoiceExecutionResult(handled = false)
            VoiceCommandType.OPEN_TAB -> {
                val tab = command.tab ?: "Home"
                VoiceExecutionResult(true, tabOpeningMessage(tab), tab)
            }
            VoiceCommandType.ADD_REMINDER -> {
                when {
                    command.timeError != null -> VoiceExecutionResult(true, command.timeError)
                    command.dueAtMillis != null -> createReminder(appContext, command.title, command.dueAtMillis, command.repeatDaily)
                    else -> {
                        prefs.edit()
                            .putString(PENDING_KIND, "reminder")
                            .putString(PENDING_TITLE, command.title)
                            .putBoolean(PENDING_REPEAT, command.repeatDaily)
                            .apply()
                        val question = if (command.timeAmbiguous) {
                            "${command.title} நினைவூட்டலை காலை நேரத்திலா, மாலை நேரத்திலா அமைக்க வேண்டும்? உதாரணமாக ‘நாளை காலை 7 மணி’ என்று சொல்லுங்கள்."
                        } else {
                            "${command.title} நினைவூட்டலை எந்த தேதி, எந்த நேரத்தில் அமைக்க வேண்டும்? உதாரணமாக ‘நாளை காலை 7 மணி’ என்று சொல்லுங்கள்."
                        }
                        VoiceExecutionResult(true, question, "Reminders")
                    }
                }
            }
            VoiceCommandType.ADD_TASK -> {
                when {
                    command.timeError != null -> VoiceExecutionResult(true, command.timeError, "Planner")
                    command.title.isBlank() -> VoiceExecutionResult(true, "எந்தப் பணியைச் சேர்க்க வேண்டும்? பணியின் பெயரைச் சொல்லுங்கள்.", "Planner")
                    else -> createTask(appContext, command.title, command.dueAtMillis)
                }
            }
            VoiceCommandType.LIST_REMINDERS -> listReminders(appContext)
            VoiceCommandType.LIST_TASKS -> listTasks(appContext)
            VoiceCommandType.COMPLETE_TASK -> completeTask(appContext, command.title)
            VoiceCommandType.STOP_ALARM -> {
                ReminderAlarmService.stop(appContext)
                VoiceExecutionResult(true, "அலாரத்தை நிறுத்திவிட்டேன்.")
            }
            VoiceCommandType.SNOOZE_ALARM -> {
                ReminderAlarmActions.scheduleSnooze(
                    appContext,
                    "RAJASEKAR AI நினைவூட்டல்",
                    "நீ கேட்டபடி ஐந்து நிமிடங்களுக்குப் பிறகு மீண்டும் நினைவூட்டுகிறேன்.",
                    5
                )
                VoiceExecutionResult(true, "சரி. அலாரத்தை ஐந்து நிமிடங்கள் தள்ளிவைத்துவிட்டேன்.")
            }
            VoiceCommandType.CANCEL_PENDING -> {
                clearPending(prefs)
                VoiceExecutionResult(true, "சரி. ரத்து செய்துவிட்டேன்.")
            }
        }
    }

    private fun createReminder(
        context: Context,
        title: String,
        triggerAtMillis: Long,
        repeatDaily: Boolean
    ): VoiceExecutionResult {
        if (triggerAtMillis <= System.currentTimeMillis()) {
            return VoiceExecutionResult(true, "அந்த நேரம் கடந்துவிட்டது. எதிர்கால நேரத்தைச் சொல்லுங்கள்.", "Reminders")
        }
        val safeTitle = title.ifBlank { "JARVIS நினைவூட்டல்" }
        val reminder = PersonalReminder(
            id = UUID.randomUUID().toString(),
            title = safeTitle,
            note = "குரல் மூலம் உருவாக்கப்பட்டது",
            triggerAtMillis = triggerAtMillis,
            repeatDaily = repeatDaily,
            enabled = true
        )
        val schedule = runCatching { ReminderScheduler.schedule(context, reminder) }
            .getOrElse {
                return VoiceExecutionResult(
                    true,
                    "நினைவூட்டலை அமைக்க முடியவில்லை. Android Alarm அனுமதிகளையும் notification அமைப்புகளையும் சரிபார்த்து மீண்டும் முயற்சி செய்யுங்கள்.",
                    "Reminders"
                )
            }
        if (schedule == ReminderScheduler.ScheduleResult.PAST ||
            schedule == ReminderScheduler.ScheduleResult.DISABLED
        ) {
            val message = if (schedule == ReminderScheduler.ScheduleResult.PAST) {
                "அந்த நேரம் கடந்துவிட்டது. வேறு நேரத்தைச் சொல்லுங்கள்."
            } else {
                "நினைவூட்டல் தற்போது முடக்கப்பட்டுள்ளது."
            }
            return VoiceExecutionResult(true, message, "Reminders")
        }
        // Save only after AlarmManager accepted the alarm. This avoids a reminder
        // appearing in the list when scheduling itself failed.
        val reminders = PersonalModulesStore.loadReminders(context)
        PersonalModulesStore.saveReminders(context, reminders + reminder)
        val whenText = formatDateTime(triggerAtMillis)
        val response = when (schedule) {
            ReminderScheduler.ScheduleResult.EXACT -> "சரி. $safeTitle நினைவூட்டலை $whenText அமைத்துவிட்டேன்."
            ReminderScheduler.ScheduleResult.APPROXIMATE -> "நினைவூட்டலைச் சேமித்துவிட்டேன். ஆனால் துல்லிய நேரத்தில் வர, Reminders அமைப்பில் ‘Alarms & reminders’ அனுமதியை இயக்க வேண்டும். நேரம்: $whenText."
            ReminderScheduler.ScheduleResult.PAST -> "அந்த நேரம் கடந்துவிட்டது. வேறு நேரத்தைச் சொல்லுங்கள்."
            ReminderScheduler.ScheduleResult.DISABLED -> "நினைவூட்டல் தற்போது முடக்கப்பட்டுள்ளது."
        }
        val notificationNote = if (ReminderScheduler.notificationsEnabled(context)) "" else " Notifications அனுமதியும் இயக்கப்பட்டிருக்க வேண்டும்."
        return VoiceExecutionResult(true, response + notificationNote, "Reminders")
    }

    private fun createTask(context: Context, title: String, dueAtMillis: Long?): VoiceExecutionResult {
        val task = PlannerTask(
            id = UUID.randomUUID().toString(),
            title = title.trim(),
            notes = "குரல் மூலம் சேர்க்கப்பட்டது",
            dueAtMillis = dueAtMillis ?: 0L,
            priority = "Medium",
            completed = false
        )
        val tasks = PersonalModulesStore.loadTasks(context)
        PersonalModulesStore.saveTasks(context, tasks + task)
        val dueText = dueAtMillis?.let { " காலக்கெடு: ${formatDateTime(it)}." }.orEmpty()
        return VoiceExecutionResult(true, "சரி. ‘${task.title}’ என்ற பணியை Planner-ல் சேர்த்துவிட்டேன்.$dueText", "Planner")
    }

    private fun listReminders(context: Context): VoiceExecutionResult {
        val reminders = PersonalModulesStore.loadReminders(context)
            .filter { it.enabled }
            .sortedBy { it.triggerAtMillis }
            .take(5)
        if (reminders.isEmpty()) {
            return VoiceExecutionResult(true, "இப்போது செயலில் உள்ள நினைவூட்டல்கள் எதுவும் இல்லை.", "Reminders")
        }
        val details = reminders.mapIndexed { index, item ->
            "${index + 1}. ${item.title}, ${formatDateTime(item.triggerAtMillis)}"
        }.joinToString(". ")
        return VoiceExecutionResult(true, "உன்னுடைய அடுத்த நினைவூட்டல்கள்: $details", "Reminders")
    }

    private fun listTasks(context: Context): VoiceExecutionResult {
        val tasks = PersonalModulesStore.loadTasks(context).filterNot { it.completed }.take(7)
        if (tasks.isEmpty()) return VoiceExecutionResult(true, "நிலுவையில் உள்ள பணிகள் எதுவும் இல்லை.", "Planner")
        val details = tasks.mapIndexed { index, task ->
            val due = if (task.dueAtMillis > 0L) ", ${formatDateTime(task.dueAtMillis)}" else ""
            "${index + 1}. ${task.title}$due"
        }.joinToString(". ")
        return VoiceExecutionResult(true, "நிலுவையில் உள்ள பணிகள்: $details", "Planner")
    }

    private fun completeTask(context: Context, target: String): VoiceExecutionResult {
        if (target.isBlank()) return VoiceExecutionResult(true, "எந்தப் பணியை முடித்ததாகக் குறிக்க வேண்டும்? அதன் பெயரைச் சொல்லுங்கள்.", "Planner")
        val tasks = PersonalModulesStore.loadTasks(context)
        val match = tasks.firstOrNull {
            !it.completed && (it.title.contains(target, ignoreCase = true) || target.contains(it.title, ignoreCase = true))
        } ?: return VoiceExecutionResult(true, "‘$target’ என்ற நிலுவைப் பணி கிடைக்கவில்லை. பணியின் பெயரை மீண்டும் சொல்லுங்கள்.", "Planner")
        PersonalModulesStore.saveTasks(context, tasks.map { if (it.id == match.id) it.copy(completed = true) else it })
        return VoiceExecutionResult(true, "சரி. ‘${match.title}’ பணியை முடிந்ததாகக் குறித்துவிட்டேன்.", "Planner")
    }

    private fun clearPending(prefs: android.content.SharedPreferences) {
        prefs.edit().remove(PENDING_KIND).remove(PENDING_TITLE).remove(PENDING_REPEAT).apply()
    }

    private fun tabOpeningMessage(tab: String): String = when (tab) {
        "Reminders" -> "நினைவூட்டல்கள் பகுதியைத் திறக்கிறேன்."
        "Planner" -> "Planner பகுதியைத் திறக்கிறேன்."
        "Notes" -> "உங்கள் Notes பகுதியைத் திறக்கிறேன்."
        "Tools" -> "கருவிகள் பகுதியைத் திறக்கிறேன்."
        "Home" -> "முகப்புப் பக்கத்தைத் திறக்கிறேன்."
        "Chat" -> "Chat பகுதியைத் திறக்கிறேன்."
        "Profile" -> "Profile பகுதியைத் திறக்கிறேன்."
        "Memory" -> "நினைவகப் பகுதியைத் திறக்கிறேன்."
        else -> "திறக்கிறேன்."
    }

    private fun formatDateTime(millis: Long): String =
        SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault()).format(Date(millis))
}
