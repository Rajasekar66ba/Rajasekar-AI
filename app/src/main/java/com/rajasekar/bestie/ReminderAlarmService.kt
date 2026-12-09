package com.rajasekar.bestie

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.AlarmManager
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.Color
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Stores a user-selected alarm audio file inside app-private storage.
 * This avoids depending on temporary document-provider permissions when the
 * app is closed and the alarm fires later.
 */
object ReminderToneStore {
    private const val PREFS = "rajasekar_personal_modules"
    private const val KEY_PATH = "reminder_alarm_tone_path_v1"
    private const val KEY_NAME = "reminder_alarm_tone_name_v1"
    private const val MAX_AUDIO_BYTES = 25L * 1024L * 1024L

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun displayName(context: Context): String =
        preferences(context).getString(KEY_NAME, null) ?: "தொலைபேசியின் இயல்புநிலை அலாரம் ஒலி"

    fun currentUri(context: Context): Uri {
        val path = preferences(context).getString(KEY_PATH, null)
        if (!path.isNullOrBlank()) {
            val file = File(path)
            if (file.exists() && file.isFile && file.length() > 0L) return Uri.fromFile(file)
        }
        return RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: Uri.parse("content://settings/system/alarm_alert")
    }

    fun audioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    fun useDefault(context: Context) {
        preferences(context).edit().remove(KEY_PATH).remove(KEY_NAME).apply()
    }

    fun importAudio(context: Context, source: Uri): String {
        val resolver = context.contentResolver
        val display = runCatching {
            resolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull().orEmpty().ifBlank { "Custom alarm audio" }

        val mime = resolver.getType(source).orEmpty()
        val suppliedExtension = display.substringAfterLast('.', "").lowercase(Locale.US)
        val mimeExtension = android.webkit.MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(mime)?.lowercase(Locale.US).orEmpty()
        val extension = (mimeExtension.ifBlank { suppliedExtension })
            .filter { it.isLetterOrDigit() }
            .take(8)
            .ifBlank { "audio" }

        val directory = File(context.filesDir, "reminder_alarm_audio").apply { mkdirs() }
        val destination = File(directory, "alarm_tone_${System.currentTimeMillis()}.$extension")
        var copied = 0L
        try {
            val input = resolver.openInputStream(source) ?: error("Cannot open selected audio")
            input.use { sourceStream ->
                FileOutputStream(destination).use { targetStream ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = sourceStream.read(buffer)
                        if (count < 0) break
                        copied += count
                        require(copied <= MAX_AUDIO_BYTES) { "Audio file is larger than 25 MB" }
                        targetStream.write(buffer, 0, count)
                    }
                }
            }
            require(copied > 0L && destination.length() > 0L) { "Selected audio is empty" }
        } catch (error: Exception) {
            destination.delete()
            throw error
        }

        // Keep the selected file in private app storage; no cloud upload is performed.
        preferences(context).edit()
            .putString(KEY_PATH, destination.absolutePath)
            .putString(KEY_NAME, display)
            .apply()
        return display
    }
}

/**
 * Plays the selected alarm tone as a looping media-playback foreground service.
 * It is launched by an exact AlarmManager PendingIntent, so it works when the
 * Activity has been closed or its process has been reclaimed by Android.
 */
class ReminderAlarmService : Service() {
    private var mediaPlayer: MediaPlayer? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var currentTitle: String = "RAJASEKAR AI நினைவூட்டல்"
    private var currentNote: String = "நினைவூட்டல் நேரம் வந்துவிட்டது."

    override fun onCreate() {
        super.onCreate()
        createServiceChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAlarm()
            return START_NOT_STICKY
        }

        currentTitle = intent?.getStringExtra(EXTRA_TITLE)
            ?.takeIf { it.isNotBlank() } ?: "RAJASEKAR AI நினைவூட்டல்"
        currentNote = intent?.getStringExtra(EXTRA_NOTE)
            ?.takeIf { it.isNotBlank() } ?: "நினைவூட்டல் நேரம் வந்துவிட்டது."

        val notification = buildOngoingNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        stopPlayer()
        requestAlarmAudioFocus()
        startSelectedTone()
        // The alarm is initiated by AlarmManager. Do not let Android recreate
        // a dismissed alarm service later with a null intent.
        return START_NOT_STICKY
    }

    private fun createServiceChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                SERVICE_CHANNEL_ID,
                "RAJASEKAR AI active alarms",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Ongoing notification while a RAJASEKAR AI alarm is ringing"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildOngoingNotification(): Notification {
        val alarmScreenIntent = Intent(this, ReminderAlarmActivity::class.java)
            .putExtra(EXTRA_TITLE, currentTitle)
            .putExtra(EXTRA_NOTE, currentNote)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            FULL_SCREEN_REQUEST,
            alarmScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, ReminderAlarmService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this,
            STOP_REQUEST,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val snoozeIntent = Intent(this, ReminderSnoozeReceiver::class.java)
            .setAction(ReminderAlarmActions.ACTION_SNOOZE_REQUEST)
            .putExtra(EXTRA_TITLE, currentTitle)
            .putExtra(EXTRA_NOTE, currentNote)
        val snoozePendingIntent = PendingIntent.getBroadcast(
            this,
            SNOOZE_REQUEST,
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, SERVICE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(currentTitle)
            .setContentText(currentNote)
            .setStyle(Notification.BigTextStyle().bigText(currentNote))
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(fullScreenPendingIntent)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .addAction(android.R.drawable.ic_media_pause, "அலாரத்தை நிறுத்து", stopPendingIntent)
            .addAction(android.R.drawable.ic_media_play, "5 நிமிடம் தள்ளிவை", snoozePendingIntent)
            .build()
    }

    private fun requestAlarmAudioFocus() {
        val manager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager = manager
        val attributes = ReminderToneStore.audioAttributes()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS) stopAlarm()
                }
                .setWillPauseWhenDucked(true)
                .build()
            audioFocusRequest = request
            manager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            manager.requestAudioFocus(
                { change -> if (change == AudioManager.AUDIOFOCUS_LOSS) stopAlarm() },
                AudioManager.STREAM_ALARM,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            )
        }
    }

    private fun startSelectedTone() {
        val selected = ReminderToneStore.currentUri(this)
        playUri(selected, false)
    }

    private fun playUri(uri: Uri, usingFallback: Boolean) {
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(ReminderToneStore.audioAttributes())
            player.setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            player.isLooping = true
            player.setOnPreparedListener { prepared ->
                runCatching { prepared.start() }.onFailure {
                    Log.e(TAG, "Could not start alarm audio", it)
                }
            }
            player.setOnErrorListener { failedPlayer, what, extra ->
                Log.e(TAG, "Alarm audio playback error: $what/$extra")
                runCatching { failedPlayer.release() }
                if (!usingFallback) {
                    val fallback = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                    if (fallback != null && fallback != uri) playUri(fallback, true)
                }
                true
            }
            player.setDataSource(this, uri)
            player.prepareAsync()
            mediaPlayer = player
        } catch (error: Exception) {
            runCatching { player.release() }
            Log.e(TAG, "Unable to prepare alarm audio", error)
            if (!usingFallback) {
                val fallback = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                if (fallback != null && fallback != uri) playUri(fallback, true)
            }
        }
    }

    private fun stopPlayer() {
        val old = mediaPlayer
        mediaPlayer = null
        if (old != null) {
            runCatching { if (old.isPlaying) old.stop() }
            runCatching { old.reset() }
            runCatching { old.release() }
        }
    }

    private fun stopAlarm() {
        stopPlayer()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
        stopSelf()
    }

    override fun onDestroy() {
        stopPlayer()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { request -> audioManager?.abandonAudioFocusRequest(request) }
        } else {
            @Suppress("DEPRECATION")
            audioManager?.abandonAudioFocus(null)
        }
        audioFocusRequest = null
        audioManager = null
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "RajasekarAlarm"
        // New channel ID is intentional: Android does not let an app raise an
        // existing channel's importance after it has been created as LOW.
        private const val SERVICE_CHANNEL_ID = "rajasekar_active_alarm_service_v2"
        internal const val NOTIFICATION_ID = 7401
        private const val STOP_REQUEST = 7403
        private const val FULL_SCREEN_REQUEST = 7404
        private const val SNOOZE_REQUEST = 7405
        internal const val ACTION_STOP = "com.rajasekar.bestie.action.STOP_ACTIVE_ALARM"
        internal const val EXTRA_TITLE = "alarm_title"
        internal const val EXTRA_NOTE = "alarm_note"

        fun stop(context: Context) {
            context.stopService(Intent(context, ReminderAlarmService::class.java))
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .cancel(NOTIFICATION_ID)
        }

        fun start(context: Context, reminderId: String, title: String, note: String): Boolean {
            val intent = Intent(context, ReminderAlarmService::class.java)
                .putExtra("reminder_id", reminderId)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_NOTE, note)
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (error: Exception) {
                Log.e(TAG, "Could not start alarm foreground service", error)
                false
            }
        }
    }
}


/**
 * Lock-screen alarm UI. It remains visible while the phone is locked when
 * Android allows full-screen alarm notifications. Either volume key dismisses
 * the active alarm; the Power key remains controlled by Android/system policy.
 */
class ReminderAlarmActivity : Activity() {
    private var alarmTitle: String = "RAJASEKAR AI நினைவூட்டல்"
    private var alarmNote: String = "நினைவூட்டல் நேரம் வந்துவிட்டது."

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        readAlarmExtras(intent)
        prepareLockScreenWindow()
        renderAlarmScreen()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readAlarmExtras(intent)
        renderAlarmScreen()
    }

    private fun readAlarmExtras(source: Intent?) {
        alarmTitle = source?.getStringExtra(ReminderAlarmService.EXTRA_TITLE)
            ?.takeIf { it.isNotBlank() } ?: "RAJASEKAR AI நினைவூட்டல்"
        alarmNote = source?.getStringExtra(ReminderAlarmService.EXTRA_NOTE)
            ?.takeIf { it.isNotBlank() } ?: "நினைவூட்டல் நேரம் வந்துவிட்டது."
    }

    private fun prepareLockScreenWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.rgb(0, 18, 29)
        window.navigationBarColor = Color.rgb(0, 18, 29)
    }

    private fun renderAlarmScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(32), dp(24), dp(32))
            setBackgroundColor(Color.rgb(0, 24, 36))
        }

        val brand = TextView(this).apply {
            text = "RAJASEKAR AI"
            textSize = 18f
            setTextColor(Color.rgb(0, 220, 245))
            gravity = Gravity.CENTER
        }
        val ringing = TextView(this).apply {
            text = "அலாரம் ஒலிக்கிறது"
            textSize = 29f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(30), 0, dp(12))
        }
        val title = TextView(this).apply {
            text = alarmTitle
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val note = TextView(this).apply {
            text = alarmNote
            textSize = 16f
            setTextColor(Color.rgb(180, 205, 218))
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(28))
        }
        val stop = Button(this).apply {
            text = "STOP – அலாரத்தை நிறுத்து"
            textSize = 17f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(210, 45, 55))
            setOnClickListener { stopAlarmAndClose() }
        }
        val snooze = Button(this).apply {
            text = "5 நிமிடம் தள்ளிவை"
            textSize = 16f
            setOnClickListener { snoozeAndClose() }
        }
        val keyHint = TextView(this).apply {
            text = "Volume + / Volume − அழுத்தினாலும் அலாரம் நிற்கும்."
            textSize = 13f
            setTextColor(Color.rgb(145, 176, 192))
            gravity = Gravity.CENTER
            setPadding(0, dp(22), 0, 0)
        }

        root.addView(brand, matchWrap())
        root.addView(ringing, matchWrap())
        root.addView(title, matchWrap())
        root.addView(note, matchWrap())
        root.addView(stop, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(58)))
        root.addView(snooze, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54)).apply {
            topMargin = dp(12)
        })
        root.addView(keyHint, matchWrap())
        setContentView(root)
    }

    private fun stopAlarmAndClose() {
        ReminderAlarmService.stop(this)
        finishAndRemoveTask()
    }

    private fun snoozeAndClose() {
        ReminderAlarmActions.scheduleSnooze(this, alarmTitle, alarmNote, 5)
        finishAndRemoveTask()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode == KeyEvent.KEYCODE_VOLUME_UP)
        ) {
            stopAlarmAndClose()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            stopAlarmAndClose()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        // Back should not silently hide a ringing alarm. Use Stop or Snooze.
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun matchWrap() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )
}

/** Shared Stop/Snooze actions used by the alarm activity and notification. */
object ReminderAlarmActions {
    const val ACTION_SNOOZE_REQUEST = "com.rajasekar.bestie.action.REQUEST_ALARM_SNOOZE"
    const val ACTION_SNOOZE_FIRE = "com.rajasekar.bestie.action.FIRE_ALARM_SNOOZE"

    fun scheduleSnooze(context: Context, title: String, note: String, minutes: Int = 5) {
        val triggerAt = System.currentTimeMillis() + minutes.coerceAtLeast(1) * 60_000L
        val fireIntent = Intent(context, ReminderSnoozeReceiver::class.java)
            .setAction(ACTION_SNOOZE_FIRE)
            .setData(Uri.parse("rajasekarai://snooze/$triggerAt"))
            .putExtra(ReminderAlarmService.EXTRA_TITLE, title)
            .putExtra(ReminderAlarmService.EXTRA_NOTE, note)
        val requestCode = (triggerAt xor (triggerAt ushr 32)).toInt()
        val firePendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            fireIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && alarmManager.canScheduleExactAlarms()) {
                val showIntent = Intent(context, MainActivity::class.java)
                    .putExtra("open_tab", "Reminders")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                val showPendingIntent = PendingIntent.getActivity(
                    context,
                    requestCode xor 0x1357,
                    showIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showPendingIntent), firePendingIntent)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, firePendingIntent)
            }
        }.onFailure {
            android.util.Log.e("RajasekarAlarm", "Could not schedule snooze", it)
        }

        ReminderAlarmService.stop(context)
    }

    fun canUseFullScreenIntent(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 34) return true
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return manager.canUseFullScreenIntent()
    }

    fun fullScreenIntentSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= 34) {
            Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}

/** Receives the notification's Snooze action and the scheduled snooze alarm. */
class ReminderSnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra(ReminderAlarmService.EXTRA_TITLE)
            ?.takeIf { it.isNotBlank() } ?: "RAJASEKAR AI நினைவூட்டல்"
        val note = intent.getStringExtra(ReminderAlarmService.EXTRA_NOTE).orEmpty()
        when (intent.action) {
            ReminderAlarmActions.ACTION_SNOOZE_REQUEST -> {
                ReminderAlarmActions.scheduleSnooze(context, title, note, 5)
            }
            ReminderAlarmActions.ACTION_SNOOZE_FIRE -> {
                ReminderAlarmService.start(context, "snooze", title, note)
            }
        }
    }
}
