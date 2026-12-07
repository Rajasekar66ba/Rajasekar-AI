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
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
    const val CHANNEL_ID = "rajasekar_personal_reminders"
    private const val EXTRA_ID = "reminder_id"
    private const val EXTRA_TITLE = "reminder_title"
    private const val EXTRA_NOTE = "reminder_note"
    private const val EXTRA_REPEAT = "reminder_repeat"
    private const val EXTRA_TRIGGER = "reminder_trigger"

    fun schedule(context: Context, reminder: PersonalReminder) {
        if (!reminder.enabled || reminder.triggerAtMillis <= System.currentTimeMillis()) return
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pendingIntent = broadcastPendingIntent(context, reminder)
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            reminder.triggerAtMillis,
            pendingIntent
        )
    }

    fun cancel(context: Context, id: String) {
        val intent = Intent(context, ReminderReceiver::class.java).setAction("com.rajasekar.bestie.REMINDER.$id")
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            id.hashCode(),
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pendingIntent != null) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }

    private fun broadcastPendingIntent(context: Context, reminder: PersonalReminder): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction("com.rajasekar.bestie.REMINDER.${reminder.id}")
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

    fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Personal reminders",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifications created by your RAJASEKAR AI reminders"
            }
            manager.createNotificationChannel(channel)
        }
    }

    internal fun postNotification(context: Context, id: String, title: String, note: String) {
        createNotificationChannel(context)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val openApp = Intent(context, MainActivity::class.java)
            .putExtra("open_tab", "Reminders")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val contentIntent = PendingIntent.getActivity(
            context,
            id.hashCode(),
            openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        val notification = builder
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(note.ifBlank { "உங்கள் நினைவூட்டல் நேரம் வந்துவிட்டது." })
            .setStyle(Notification.BigTextStyle().bigText(note.ifBlank { "உங்கள் நினைவூட்டல் நேரம் வந்துவிட்டது." }))
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(id.hashCode(), notification)
    }
}

class ReminderReceiver : AndroidBroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("reminder_id") ?: return
        val stored = PersonalModulesStore.loadReminders(context).firstOrNull { it.id == id } ?: return
        if (!stored.enabled) return

        // 1) Always show the notification first.
        ReminderScheduler.postNotification(context, stored.id, stored.title, stored.note)

        // 2) Then update storage / schedule the next occurrence.
        val updated = if (stored.repeatDaily) {
            ReminderScheduler.advanceDaily(stored).also { ReminderScheduler.schedule(context, it) }
        } else {
            // Keep the completed reminder in the list as history, but disable it.
            stored.copy(enabled = false)
        }
        val all = PersonalModulesStore.loadReminders(context).map { if (it.id == id) updated else it }
        PersonalModulesStore.saveReminders(context, all)
    }
}

class ReminderBootReceiver : AndroidBroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val now = System.currentTimeMillis()
        val updated = PersonalModulesStore.loadReminders(context).map { reminder ->
            when {
                !reminder.enabled || reminder.triggerAtMillis > now -> reminder
                reminder.repeatDaily -> ReminderScheduler.advanceDaily(reminder)
                else -> {
                    // One-time reminder that was missed while the phone was off.
                    ReminderScheduler.postNotification(context, reminder.id, reminder.title, reminder.note)
                    reminder.copy(enabled = false)
                }
            }
        }
        PersonalModulesStore.saveReminders(context, updated)
        updated.filter { it.enabled }.forEach { ReminderScheduler.schedule(context, it) }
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
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Cyan)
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

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notice = if (granted) "அறிவிப்புகள் அனுமதிக்கப்பட்டன." else "நினைவூட்டல் சேமிக்கப்பட்டது. அறிவிப்புகளைப் பெற Notifications அனுமதி தேவை."
    }

    fun persist(updated: List<PersonalReminder>) {
        reminders = updated.sortedBy { it.triggerAtMillis }
        PersonalModulesStore.saveReminders(context, reminders)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { ModuleHeader("Reminders", "உங்கள் தனிப்பட்ட நினைவூட்டல்கள்", onBack) }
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
                                ReminderScheduler.schedule(context, reminder)
                                title = ""
                                note = ""
                                repeatDaily = false
                                notice = "நினைவூட்டல் சேமிக்கப்பட்டது."
                                if (Build.VERSION.SDK_INT >= 33 &&
                                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                ) {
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
            val hasPermission = Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!hasPermission) {
                OutlinedButton(
                    onClick = { permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("அறிவிப்புகளை இயக்கு") }
            } else {
                Text("அறிவிப்புகள் இயங்குகின்றன", color = Muted, fontSize = 12.sp)
            }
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
                                if (!enabled) {
                                    ReminderScheduler.cancel(context, reminder.id)
                                    persist(reminders.map { if (it.id == reminder.id) reminder.copy(enabled = false) else it })
                                } else {
                                    val now = System.currentTimeMillis()
                                    val future = when {
                                        reminder.triggerAtMillis > now -> reminder.copy(enabled = true)
                                        reminder.repeatDaily -> ReminderScheduler.advanceDaily(reminder.copy(enabled = true))
                                        else -> null
                                    }
                                    if (future == null) {
                                        notice = "இந்த நேரம் கடந்துவிட்டது. புதிய நினைவூட்டலைச் சேர்க்கவும்."
                                    } else {
                                        persist(reminders.map { if (it.id == reminder.id) future else it })
                                        ReminderScheduler.schedule(context, future)
                                    }
                                }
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
                "குறிப்பு: Android battery management காரணமாக அறிவிப்பு சில நேரங்களில் தேர்ந்தெடுத்த நேரத்தை விடச் சற்று தாமதமாக வரலாம். நினைவூட்டல்கள் இந்தச் சாதனத்திலேயே சேமிக்கப்படும்.",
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
        modifier = Modifier.fillMaxSize(),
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
