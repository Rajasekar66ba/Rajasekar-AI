package com.rajasekar.bestie

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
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
        return START_STICKY
    }

    private fun createServiceChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                SERVICE_CHANNEL_ID,
                "RAJASEKAR AI active alarms",
                NotificationManager.IMPORTANCE_LOW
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
        val openIntent = Intent(this, MainActivity::class.java)
            .putExtra("open_tab", "Reminders")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPendingIntent = PendingIntent.getActivity(
            this,
            OPEN_REQUEST,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, ReminderAlarmService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this,
            STOP_REQUEST,
            stopIntent,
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
            .setContentIntent(openPendingIntent)
            .addAction(android.R.drawable.ic_media_pause, "நிறுத்து", stopPendingIntent)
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
                    if (change == AudioManager.AUDIOFOCUS_LOSS) stopPlayer()
                }
                .setWillPauseWhenDucked(true)
                .build()
            audioFocusRequest = request
            manager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            manager.requestAudioFocus(
                { change -> if (change == AudioManager.AUDIOFOCUS_LOSS) stopPlayer() },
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
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "RajasekarAlarm"
        private const val SERVICE_CHANNEL_ID = "rajasekar_active_alarm_service_v1"
        private const val NOTIFICATION_ID = 7401
        private const val OPEN_REQUEST = 7402
        private const val STOP_REQUEST = 7403
        private const val ACTION_STOP = "com.rajasekar.bestie.action.STOP_ACTIVE_ALARM"
        private const val EXTRA_TITLE = "alarm_title"
        private const val EXTRA_NOTE = "alarm_note"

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
