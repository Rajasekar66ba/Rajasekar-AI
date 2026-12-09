package com.rajasekar.bestie

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.BroadcastReceiver as AndroidBroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.provider.Settings
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

// -----------------------------------------------------------------------------
// Local-only models and storage. Nothing in these modules is sent to the Worker.
// -----------------------------------------------------------------------------

data class PersonalReminder(
    val id: String,
    val title: String,
    val note: String,
    val triggerAtMillis: Long,
    val repeatDaily: Boolean = false,
    val enabled: Boolean = true
)

data class PlannerTask(
    val id: String,
    val title: String,
    val notes: String,
    val dueAtMillis: Long = 0L,
    val priority: String = "Medium",
    val completed: Boolean = false
)

object PersonalModulesStore {
    private const val PREFS = "rajasekar_personal_modules"
    private const val REMINDERS_KEY = "reminders_v1"
    private const val TASKS_KEY = "planner_tasks_v1"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun loadReminders(context: Context): List<PersonalReminder> = runCatching {
        val array = JSONArray(prefs(context).getString(REMINDERS_KEY, "[]"))
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            val title = item.optString("title")
            if (id.isBlank() || title.isBlank()) return@mapNotNull null
            PersonalReminder(
                id = id,
                title = title,
                note = item.optString("note"),
                triggerAtMillis = item.optLong("triggerAtMillis"),
                repeatDaily = item.optBoolean("repeatDaily"),
                enabled = item.optBoolean("enabled", true)
            )
        }.sortedBy { it.triggerAtMillis }
    }.getOrDefault(emptyList())

    fun saveReminders(context: Context, reminders: List<PersonalReminder>) {
        val array = JSONArray()
        reminders.forEach { reminder ->
            array.put(
                JSONObject()
                    .put("id", reminder.id)
                    .put("title", reminder.title)
                    .put("note", reminder.note)
                    .put("triggerAtMillis", reminder.triggerAtMillis)
                    .put("repeatDaily", reminder.repeatDaily)
                    .put("enabled", reminder.enabled)
            )
        }
        prefs(context).edit().putString(REMINDERS_KEY, array.toString()).apply()
    }

    fun loadTasks(context: Context): List<PlannerTask> = runCatching {
        val array = JSONArray(prefs(context).getString(TASKS_KEY, "[]"))
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            val title = item.optString("title")
            if (id.isBlank() || title.isBlank()) return@mapNotNull null
            PlannerTask(
                id = id,
                title = title,
                notes = item.optString("notes"),
                dueAtMillis = item.optLong("dueAtMillis"),
                priority = item.optString("priority", "Medium"),
                completed = item.optBoolean("completed")
            )
        }.sortedWith(compareBy<PlannerTask> { it.completed }.thenBy { if (it.dueAtMillis == 0L) Long.MAX_VALUE else it.dueAtMillis })
    }.getOrDefault(emptyList())

    fun saveTasks(context: Context, tasks: List<PlannerTask>) {
        val array = JSONArray()
        tasks.forEach { task ->
            array.put(
                JSONObject()
                    .put("id", task.id)
                    .put("title", task.title)
                    .put("notes", task.notes)
                    .put("dueAtMillis", task.dueAtMillis)
                    .put("priority", task.priority)
                    .put("completed", task.completed)
            )
        }
        prefs(context).edit().putString(TASKS_KEY, array.toString()).apply()
    }
}

// -----------------------------------------------------------------------------
// Reminder scheduling and notifications. Uses inexact allow-while-idle alarms;
// exact-alarm special access is intentionally not required.
// -----------------------------------------------------------------------------

object ReminderScheduler {
    const val CHANNEL_ID = "rajasekar_personal_reminders_alarm_v3"
    private const val ACTION_PREFIX = "com.rajasekar.bestie.REMINDER."
    private const val EXTRA_ID = "reminder_id"
    private const val EXTRA_TITLE = "reminder_title"
    private const val EXTRA_NOTE = "reminder_note"
    private const val EXTRA_REPEAT = "reminder_repeat"
    private const val EXTRA_TRIGGER = "reminder_trigger"

    enum class ScheduleResult { EXACT, APPROXIMATE, PAST, DISABLED }

    private fun alarmManager(context: Context) =
        context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager(context).canScheduleExactAlarms()

    fun exactAlarmSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun notificationSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun notificationsEnabled(context: Context): Boolean {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = manager.getNotificationChannel(CHANNEL_ID)
            if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) return false
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return true
    }

    /**
     * Uses an exact alarm when Android's special Alarms & reminders access is granted.
     * Otherwise schedules an inexact fallback and tells the UI not to promise exact timing.
     */
    fun schedule(context: Context, reminder: PersonalReminder): ScheduleResult {
        if (!reminder.enabled) return ScheduleResult.DISABLED
        if (reminder.triggerAtMillis <= System.currentTimeMillis()) return ScheduleResult.PAST

        createNotificationChannel(context)
        val manager = alarmManager(context)
        val pendingIntent = broadcastPendingIntent(context, reminder)

        return try {
            if (canScheduleExact(context)) {
                val openReminders = Intent(context, MainActivity::class.java)
                    .putExtra("open_tab", "Reminders")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                val showIntent = PendingIntent.getActivity(
                    context,
                    0,
                    openReminders,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val alarmClockInfo = AlarmManager.AlarmClockInfo(
                    reminder.triggerAtMillis,
                    showIntent
                )
                // AlarmClockInfo is a user-visible exact alarm and can wake the device.
                manager.setAlarmClock(alarmClockInfo, pendingIntent)
                ScheduleResult.EXACT
            } else {
                // Android 12+ may defer this by up to an hour (or longer under power restrictions).
                manager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    reminder.triggerAtMillis,
                    pendingIntent
                )
                ScheduleResult.APPROXIMATE
            }
        } catch (_: SecurityException) {
            // Permission may be revoked between the check and scheduling.
            runCatching {
                manager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    reminder.triggerAtMillis,
                    pendingIntent
                )
            }
            ScheduleResult.APPROXIMATE
        }
    }

    fun rescheduleAll(context: Context) {
        val now = System.currentTimeMillis()
        val reminders = PersonalModulesStore.loadReminders(context)
        val updated = reminders.map { reminder ->
            when {
                !reminder.enabled -> reminder
                reminder.triggerAtMillis > now -> reminder
                reminder.repeatDaily -> {
                    // If today's alert was missed (for example, notifications were disabled),
                    // try to deliver it when the app returns, then schedule the next day.
                    postNotification(context, reminder.id, reminder.title, reminder.note)
                    advanceDaily(reminder)
                }
                else -> {
                    // A one-time alarm may have fired while notification permission was off.
                    // Retry delivery when the app returns; only mark complete after posting.
                    val delivered = postNotification(context, reminder.id, reminder.title, reminder.note)
                    if (delivered) reminder.copy(enabled = false) else reminder
                }
            }
        }
        if (updated != reminders) PersonalModulesStore.saveReminders(context, updated)
        updated.filter { it.enabled && it.triggerAtMillis > now }.forEach { schedule(context, it) }
    }

    fun cancel(context: Context, id: String) {
        val intent = Intent(context, ReminderReceiver::class.java).setAction(ACTION_PREFIX + id)
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            id.hashCode(),
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pendingIntent != null) {
            alarmManager(context).cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }

    private fun broadcastPendingIntent(context: Context, reminder: PersonalReminder): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction(ACTION_PREFIX + reminder.id)
            .putExtra(EXTRA_ID, reminder.id)
            .putExtra(EXTRA_TITLE, reminder.title)
            .putExtra(EXTRA_NOTE, reminder.note)
            .putExtra(EXTRA_REPEAT, reminder.repeatDaily)
            .putExtra(EXTRA_TRIGGER, reminder.triggerAtMillis)
        return PendingIntent.getBroadcast(
            context,
            reminder.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun advanceDaily(reminder: PersonalReminder): PersonalReminder {
        val next = Calendar.getInstance().apply {
            timeInMillis = reminder.triggerAtMillis
            do {
                add(Calendar.DAY_OF_YEAR, 1)
            } while (timeInMillis <= System.currentTimeMillis())
        }
        return reminder.copy(triggerAtMillis = next.timeInMillis)
    }

    private val reminderVibrationPattern = longArrayOf(0L, 500L, 250L, 500L)

    private fun reminderAlarmSound(): Uri =
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

    private fun reminderAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            // Use the phone's ALARM volume stream, not the general notification volume.
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

    fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Reminder alarm tone",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Audible alarm-tone reminders from RAJASEKAR AI"
                enableVibration(true)
                vibrationPattern = reminderVibrationPattern
                setSound(reminderAlarmSound(), reminderAudioAttributes())
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            // v3 is a NEW channel. Existing Android channels keep their old sound
            // configuration, even when createNotificationChannel() is called again.
            manager.createNotificationChannel(channel)
        }
    }

    internal fun postNotification(context: Context, id: String, title: String, note: String): Boolean {
        // The alarm receiver runs even if the Activity/process is not currently open.
        // Start a dedicated media-playback foreground service so the selected audio
        // can ring until the user presses Stop in the ongoing notification.
        if (ReminderAlarmService.start(context, id, title, note)) return true

        // Fallback: if the OS refuses the foreground-service start, still show an
        // audible high-priority notification instead of silently losing the reminder.
        createNotificationChannel(context)
        if (!notificationsEnabled(context)) return false
        val openApp = Intent(context, MainActivity::class.java)
            .putExtra("open_tab", "Reminders")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val contentIntent = PendingIntent.getActivity(
            context,
            id.hashCode(),
            openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val message = note.ifBlank { "உங்கள் நினைவூட்டல் நேரம் வந்துவிட்டது." }
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .setCategory(Notification.CATEGORY_ALARM)
            .setPriority(Notification.PRIORITY_HIGH)
            .build()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(id.hashCode(), notification)
        return true
    }
}

class ReminderReceiver : AndroidBroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("reminder_id") ?: return
        val stored = PersonalModulesStore.loadReminders(context).firstOrNull { it.id == id } ?: return
        if (!stored.enabled) return

        // Ignore an obsolete alarm if the user edited/rescheduled this reminder.
        if (stored.triggerAtMillis > System.currentTimeMillis() + 2_000L) {
            ReminderScheduler.schedule(context, stored)
            return
        }

        val delivered = ReminderScheduler.postNotification(context, stored.id, stored.title, stored.note)
        if (stored.repeatDaily) {
            val next = ReminderScheduler.advanceDaily(stored)
            val all = PersonalModulesStore.loadReminders(context).map { if (it.id == id) next else it }
            PersonalModulesStore.saveReminders(context, all)
            ReminderScheduler.schedule(context, next)
        } else if (delivered) {
            val all = PersonalModulesStore.loadReminders(context).map {
                if (it.id == id) it.copy(enabled = false) else it
            }
            PersonalModulesStore.saveReminders(context, all)
        }
        // If notifications are blocked, keep a one-time reminder pending. It will be
        // retried by rescheduleAll() after the user grants notification access.
    }
}

class ReminderBootReceiver : AndroidBroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        val supported = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED ||
            action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        if (!supported) return
        ReminderScheduler.rescheduleAll(context)
    }
}

// -----------------------------------------------------------------------------
// Shared date/time picker helpers
// -----------------------------------------------------------------------------

private fun showDateTimePicker(context: Context, initialMillis: Long, onSelected: (Long) -> Unit) {
    val calendar = Calendar.getInstance().apply { timeInMillis = initialMillis }
    DatePickerDialog(
        context,
        { _, year, month, day ->
            calendar.set(Calendar.YEAR, year)
            calendar.set(Calendar.MONTH, month)
            calendar.set(Calendar.DAY_OF_MONTH, day)
            TimePickerDialog(
                context,
                { _, hour, minute ->
                    calendar.set(Calendar.HOUR_OF_DAY, hour)
                    calendar.set(Calendar.MINUTE, minute)
                    calendar.set(Calendar.SECOND, 0)
                    calendar.set(Calendar.MILLISECOND, 0)
                    onSelected(calendar.timeInMillis)
                },
                calendar.get(Calendar.HOUR_OF_DAY),
                calendar.get(Calendar.MINUTE),
                false
            ).show()
        },
        calendar.get(Calendar.YEAR),
        calendar.get(Calendar.MONTH),
        calendar.get(Calendar.DAY_OF_MONTH)
    ).show()
}

private fun formatModuleDate(millis: Long): String =
    SimpleDateFormat("EEE, dd MMM yyyy • hh:mm a", Locale.getDefault()).format(Date(millis))

@Composable
private fun ModuleHeader(title: String, subtitle: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = Cyan)
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = Cyan, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun ModuleCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), content = { content() })
    }
}

@Composable
fun RemindersScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var reminders by remember { mutableStateOf(PersonalModulesStore.loadReminders(context)) }
    var title by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var selectedTime by remember { mutableStateOf(System.currentTimeMillis() + 60 * 60 * 1000L) }
    var repeatDaily by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var exactAlarmAllowed by remember { mutableStateOf(ReminderScheduler.canScheduleExact(context)) }
    var notificationsAllowed by remember { mutableStateOf(ReminderScheduler.notificationsEnabled(context)) }
    var fullScreenAlarmAllowed by remember { mutableStateOf(ReminderAlarmActions.canUseFullScreenIntent(context)) }
    var selectedToneName by remember { mutableStateOf(ReminderToneStore.displayName(context)) }
    var previewRingtone by remember { mutableStateOf<android.media.Ringtone?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            previewRingtone?.stop()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsAllowed = ReminderScheduler.notificationsEnabled(context)
        notice = if (granted) "அறிவிப்பு அனுமதி வழங்கப்பட்டது. நினைவூட்டல் நேரத்தில் அறிவிப்பு வரும்." else "அறிவிப்பு அனுமதி வழங்கப்படவில்லை. அமைப்புகளில் Notifications-ஐ இயக்கவும்."
    }

    val exactAlarmSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        exactAlarmAllowed = ReminderScheduler.canScheduleExact(context)
        notificationsAllowed = ReminderScheduler.notificationsEnabled(context)
        ReminderScheduler.rescheduleAll(context)
        notice = if (exactAlarmAllowed) {
            "துல்லியமான நினைவூட்டல் அனுமதி இயக்கப்பட்டது. சேமித்த நினைவூட்டல்கள் மீண்டும் அமைக்கப்பட்டன."
        } else {
            "துல்லியமான நினைவூட்டல் அனுமதி இன்னும் வழங்கப்படவில்லை."
        }
    }

    val fullScreenAlarmSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        fullScreenAlarmAllowed = ReminderAlarmActions.canUseFullScreenIntent(context)
    }

    val audioPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { selectedUri ->
        if (selectedUri != null) {
            runCatching {
                selectedToneName = ReminderToneStore.importAudio(context, selectedUri)
                notice = "அலாரம் ஒலி மாற்றப்பட்டது. புதிய நினைவூட்டல்களுக்கும் ஏற்கெனவே அமைத்த நினைவூட்டல்களுக்கும் இது பயன்படுத்தப்படும்."
            }.onFailure {
                notice = "இந்த audio file-ஐ திறக்க முடியவில்லை. MP3, M4A, WAV அல்லது OGG file தேர்வு செய்யவும்."
            }
        }
    }

    fun persist(updated: List<PersonalReminder>) {
        reminders = updated.sortedBy { it.triggerAtMillis }
        PersonalModulesStore.saveReminders(context, reminders)
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { ModuleHeader("Reminders", "உங்கள் தனிப்பட்ட நினைவூட்டல்கள்", onBack) }
        item {
            ModuleCard {
                Text("அலாரம் ஒலி", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("தற்போதைய ஒலி: $selectedToneName", color = Cyan, fontSize = 13.sp)
                Text("உங்கள் தொலைபேசியில் உள்ள audio file-ஐ தேர்வு செய்து அலாரம் ஒலியாக அமைக்கலாம்.", color = Muted, fontSize = 12.sp)
                OutlinedButton(
                    onClick = { audioPicker.launch(arrayOf("audio/*")) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("தொலைபேசியிலிருந்து ஒலி தேர்வு") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            ReminderToneStore.useDefault(context)
                            selectedToneName = ReminderToneStore.displayName(context)
                            previewRingtone?.stop()
                            previewRingtone = null
                            notice = "தொலைபேசியின் இயல்புநிலை அலாரம் ஒலி தேர்ந்தெடுக்கப்பட்டது."
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("இயல்புநிலை ஒலி") }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                previewRingtone?.stop()
                                val ringtone = RingtoneManager.getRingtone(
                                    context,
                                    ReminderToneStore.currentUri(context)
                                ) ?: error("No ringtone available")
                                ringtone.audioAttributes = ReminderToneStore.audioAttributes()
                                ringtone.play()
                                previewRingtone = ringtone
                                notice = "தேர்ந்தெடுத்த அலாரம் ஒலியை இப்போது கேட்கலாம்."
                            }.onFailure {
                                notice = "இந்த ஒலியை Preview செய்ய முடியவில்லை. வேறு audio file தேர்வு செய்யவும்."
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("ஒலியைச் சோதிக்க") }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !exactAlarmAllowed) {
            item {
                ModuleCard {
                    Text("துல்லியமான நேரத்தில் நினைவூட்ட", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("Android-ல் ‘Alarms & reminders’ அனுமதி இல்லாமல் அறிவிப்பு ஒரு மணி நேரம் வரை தாமதமாகலாம்.", color = Muted, fontSize = 12.sp)
                    OutlinedButton(
                        onClick = { exactAlarmSettingsLauncher.launch(ReminderScheduler.exactAlarmSettingsIntent(context)) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("அலாரம் & நினைவூட்டல்கள் அனுமதியை இயக்கு") }
                }
            }
        }
        if (!notificationsAllowed) {
            item {
                ModuleCard {
                    Text("அறிவிப்புகள் அனுமதி தேவை", color = Color.White, fontWeight = FontWeight.Bold)
                    Text("நினைவூட்டல் நேரத்தில் notification வர, இந்த app-க்கான Notifications அனுமதியை இயக்கவும்.", color = Muted, fontSize = 12.sp)
                    OutlinedButton(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                runCatching { context.startActivity(ReminderScheduler.notificationSettingsIntent(context)) }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Notifications அமைப்புகளைத் திற") }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 34 && !fullScreenAlarmAllowed) {
            item {
                ModuleCard {
                    Text("திரை பூட்டப்பட்டிருந்தாலும் அலாரம் திரை காட்ட", color = Color.White, fontWeight = FontWeight.Bold)
                    Text(
                        "Android 14 அல்லது அதற்கு மேல், முழுத்திரை அலாரம் அனுமதியை இயக்கினால் அலாரம் வரும் போது STOP / SNOOZE திரை திறக்க முடியும்.",
                        color = Muted,
                        fontSize = 12.sp
                    )
                    OutlinedButton(
                        onClick = {
                            fullScreenAlarmSettingsLauncher.launch(
                                ReminderAlarmActions.fullScreenIntentSettingsIntent(context)
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Full-screen alarm அனுமதியை இயக்கு") }
                }
            }
        }

        item {
            ModuleCard {
                Text("புதிய நினைவூட்டல்", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Spacer(Modifier.size(8.dp))
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("எதை நினைவூட்ட வேண்டும்?") },
                    singleLine = true
                )
                Spacer(Modifier.size(8.dp))
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("குறிப்பு (விருப்பம்)") },
                    minLines = 2,
                    maxLines = 3
                )
                Spacer(Modifier.size(8.dp))
                OutlinedButton(
                    onClick = {
                        showDateTimePicker(context, selectedTime) { selectedTime = it }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.CalendarMonth, null)
                    Spacer(Modifier.size(8.dp))
                    Text(formatModuleDate(selectedTime))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = repeatDaily, onCheckedChange = { repeatDaily = it })
                    Text("தினமும் மீண்டும் நினைவூட்டு", color = Color.White, fontSize = 13.sp)
                }
                Button(
                    onClick = {
                        when {
                            title.isBlank() -> notice = "நினைவூட்டலுக்கான தலைப்பை உள்ளிடவும்."
                            selectedTime <= System.currentTimeMillis() -> notice = "எதிர்கால தேதி மற்றும் நேரத்தைத் தேர்ந்தெடுக்கவும்."
                            else -> {
                                val reminder = PersonalReminder(
                                    id = UUID.randomUUID().toString(),
                                    title = title.trim(),
                                    note = note.trim(),
                                    triggerAtMillis = selectedTime,
                                    repeatDaily = repeatDaily
                                )
                                persist(reminders + reminder)
                                val scheduleResult = ReminderScheduler.schedule(context, reminder)
                                title = ""
                                note = ""
                                repeatDaily = false
                                notice = when (scheduleResult) {
                                    ReminderScheduler.ScheduleResult.EXACT -> "நினைவூட்டல் சேமிக்கப்பட்டது. தேர்ந்தெடுத்த நேரத்தில் அறிவிப்பு வரும்."
                                    ReminderScheduler.ScheduleResult.APPROXIMATE -> "நினைவூட்டல் சேமிக்கப்பட்டது. ஆனால் துல்லிய நேரத்திற்கு கீழே உள்ள ‘அலாரம் & நினைவூட்டல்கள்’ அனுமதியை இயக்கவும்."
                                    ReminderScheduler.ScheduleResult.PAST -> "தேர்ந்தெடுத்த நேரம் கடந்துவிட்டது. எதிர்கால நேரத்தைத் தேர்ந்தெடுக்கவும்."
                                    ReminderScheduler.ScheduleResult.DISABLED -> "நினைவூட்டல் முடக்கப்பட்டுள்ளது."
                                }
                                exactAlarmAllowed = ReminderScheduler.canScheduleExact(context)
                                notificationsAllowed = ReminderScheduler.notificationsEnabled(context)
                                if (Build.VERSION.SDK_INT >= 33 && !notificationsAllowed) {
                                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.NotificationsActive, null)
                    Spacer(Modifier.size(8.dp))
                    Text("நினைவூட்டலைச் சேமி")
                }
                if (notice.isNotBlank()) {
                    Text(notice, color = Cyan, fontSize = 12.sp)
                }
            }
        }

        item {
            Text(
                text = when {
                    !notificationsAllowed -> "அறிவிப்புகள் முடக்கப்பட்டுள்ளன"
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !exactAlarmAllowed -> "அறிவிப்புகள் அனுமதி உள்ளது; துல்லியமான நேர அனுமதி தேவை"
                    else -> "அறிவிப்புகளும் துல்லியமான நினைவூட்டல்களும் இயங்கத் தயாராக உள்ளன"
                },
                color = if (notificationsAllowed && (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || exactAlarmAllowed)) Cyan else Muted,
                fontSize = 12.sp
            )
        }

        item {
            Text("சேமித்த நினைவூட்டல்கள் (${reminders.size})", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }

        if (reminders.isEmpty()) {
            item { Text("இன்னும் நினைவூட்டல்கள் இல்லை. மேலே புதிய நினைவூட்டலைச் சேர்க்கலாம்.", color = Muted, fontSize = 13.sp) }
        } else {
            items(reminders, key = { it.id }) { reminder ->
                ModuleCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(reminder.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                            if (reminder.note.isNotBlank()) Text(reminder.note, color = Muted, fontSize = 12.sp)
                            Text(formatModuleDate(reminder.triggerAtMillis), color = Cyan, fontSize = 12.sp)
                            if (reminder.repeatDaily) Text("தினமும் மீண்டும் வரும்", color = Muted, fontSize = 11.sp)
                            if (!reminder.enabled) Text("முடிந்தது / நிறுத்தப்பட்டது", color = Muted, fontSize = 11.sp)
                        }
                        Switch(
                            checked = reminder.enabled,
                            onCheckedChange = { enabled ->
                                val updated = reminder.copy(enabled = enabled)
                                persist(reminders.map { if (it.id == reminder.id) updated else it })
                                if (enabled) {
                                    val future = if (updated.triggerAtMillis > System.currentTimeMillis()) updated
                                    else if (updated.repeatDaily) ReminderScheduler.advanceDaily(updated)
                                    else updated.copy(enabled = false)
                                    persist(reminders.map { if (it.id == reminder.id) future else it })
                                    val result = ReminderScheduler.schedule(context, future)
                                    if (result == ReminderScheduler.ScheduleResult.APPROXIMATE) {
                                        notice = "நினைவூட்டல் அமைக்கப்பட்டது; துல்லிய நேரத்துக்கு அலாரம் அனுமதியை இயக்கவும்."
                                    }
                                } else ReminderScheduler.cancel(context, reminder.id)
                            }
                        )
                        IconButton(onClick = {
                            ReminderScheduler.cancel(context, reminder.id)
                            persist(reminders.filterNot { it.id == reminder.id })
                        }) {
                            Icon(Icons.Default.Delete, "Delete reminder", tint = Color(0xFFFF8A80))
                        }
                    }
                }
            }
        }
        item {
            Text(
                "குறிப்பு: App-ஐ Home அல்லது Recent Apps-ல் இருந்து மூடியிருந்தாலும் அலாரம் இயங்கும். Android Settings-ல் Force stop செய்தால் மட்டும் அந்த அலாரம் ரத்து செய்யப்படும். iQOO-வில் Auto-start மற்றும் Background activity அனுமதிகளை இயக்கவும். நினைவூட்டல்கள் இந்தச் சாதனத்திலேயே சேமிக்கப்படும்.",
                color = Muted,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
fun PlannerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var tasks by remember { mutableStateOf(PersonalModulesStore.loadTasks(context)) }
    var title by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var selectedDue by remember { mutableStateOf(0L) }
    var priority by remember { mutableStateOf("Medium") }
    var editingId by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("All") }
    var notice by remember { mutableStateOf("") }

    fun persist(updated: List<PlannerTask>) {
        tasks = updated.sortedWith(
            compareBy<PlannerTask> { it.completed }
                .thenBy { if (it.dueAtMillis == 0L) Long.MAX_VALUE else it.dueAtMillis }
        )
        PersonalModulesStore.saveTasks(context, tasks)
    }

    val visibleTasks = when (filter) {
        "Open" -> tasks.filterNot { it.completed }
        "Done" -> tasks.filter { it.completed }
        else -> tasks
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { ModuleHeader("Planner", "பணிகள், சந்திப்புகள் மற்றும் இலக்குகள்", onBack) }
        item {
            ModuleCard {
                Text(if (editingId == null) "புதிய பணி" else "பணியைத் திருத்து", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Spacer(Modifier.size(8.dp))
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("பணி / இலக்கு") },
                    singleLine = true
                )
                Spacer(Modifier.size(8.dp))
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("விவரங்கள் (விருப்பம்)") },
                    minLines = 2,
                    maxLines = 3
                )
                Spacer(Modifier.size(8.dp))
                OutlinedButton(
                    onClick = {
                        val initial = if (selectedDue > 0L) selectedDue else System.currentTimeMillis() + 24 * 60 * 60 * 1000L
                        showDateTimePicker(context, initial) { selectedDue = it }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.CalendarMonth, null)
                    Spacer(Modifier.size(8.dp))
                    Text(if (selectedDue > 0L) formatModuleDate(selectedDue) else "காலக்கெடு சேர்க்க (விருப்பம்)")
                }
                Text("முன்னுரிமை", color = Muted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Low", "Medium", "High").forEach { value ->
                        FilterChip(
                            selected = priority == value,
                            onClick = { priority = value },
                            label = { Text(when (value) { "Low" -> "குறைவு"; "High" -> "அதிகம்"; else -> "நடுத்தரம்" }) }
                        )
                    }
                }
                Button(
                    onClick = {
                        if (title.isBlank()) {
                            notice = "பணியின் பெயரை உள்ளிடவும்."
                        } else {
                            val item = PlannerTask(
                                id = editingId ?: UUID.randomUUID().toString(),
                                title = title.trim(),
                                notes = notes.trim(),
                                dueAtMillis = selectedDue,
                                priority = priority,
                                completed = tasks.firstOrNull { it.id == editingId }?.completed ?: false
                            )
                            val updated = if (editingId == null) tasks + item
                            else tasks.map { if (it.id == editingId) item else it }
                            persist(updated)
                            title = ""
                            notes = ""
                            selectedDue = 0L
                            priority = "Medium"
                            editingId = null
                            notice = "பணி சேமிக்கப்பட்டது."
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Add, null)
                    Spacer(Modifier.size(8.dp))
                    Text(if (editingId == null) "பணியைச் சேர்" else "மாற்றங்களைச் சேமி")
                }
                if (editingId != null) {
                    TextButton(onClick = {
                        editingId = null
                        title = ""
                        notes = ""
                        selectedDue = 0L
                        priority = "Medium"
                    }) { Text("திருத்தத்தை ரத்து செய்") }
                }
                if (notice.isNotBlank()) Text(notice, color = Cyan, fontSize = 12.sp)
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("All", "Open", "Done").forEach { value ->
                    FilterChip(
                        selected = filter == value,
                        onClick = { filter = value },
                        label = { Text(when (value) { "Open" -> "நிலுவை"; "Done" -> "முடிந்தவை"; else -> "அனைத்தும்" }) }
                    )
                }
            }
        }
        item {
            Text("பணிகள் (${visibleTasks.size})", color = Cyan, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        if (visibleTasks.isEmpty()) {
            item { Text("இங்கே பணிகள் எதுவும் இல்லை. மேலே புதிய பணியைச் சேர்க்கலாம்.", color = Muted, fontSize = 13.sp) }
        } else {
            items(visibleTasks, key = { it.id }) { task ->
                ModuleCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = task.completed,
                            onCheckedChange = { completed ->
                                persist(tasks.map { if (it.id == task.id) it.copy(completed = completed) else it })
                            }
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                task.title,
                                color = if (task.completed) Muted else Color.White,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (task.notes.isNotBlank()) Text(task.notes, color = Muted, fontSize = 12.sp)
                            if (task.dueAtMillis > 0L) Text("காலக்கெடு: ${formatModuleDate(task.dueAtMillis)}", color = Cyan, fontSize = 11.sp)
                            Text(
                                "முன்னுரிமை: ${when (task.priority) { "High" -> "அதிகம்"; "Low" -> "குறைவு"; else -> "நடுத்தரம்" }}",
                                color = Muted,
                                fontSize = 11.sp
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            TextButton(onClick = {
                                editingId = task.id
                                title = task.title
                                notes = task.notes
                                selectedDue = task.dueAtMillis
                                priority = task.priority
                                notice = "பணியைத் திருத்தலாம்."
                            }) { Text("திருத்து", color = Cyan, fontSize = 11.sp) }
                            IconButton(onClick = { persist(tasks.filterNot { it.id == task.id }) }) {
                                Icon(Icons.Default.Delete, "Delete task", tint = Color(0xFFFF8A80))
                            }
                        }
                    }
                }
            }
        }
        item {
            Text(
                "உங்கள் Planner பணிகள் இந்தத் தொலைபேசியில் மட்டுமே சேமிக்கப்படும். Cloud sync இல்லை.",
                color = Muted,
                fontSize = 11.sp
            )
        }
    }
}
