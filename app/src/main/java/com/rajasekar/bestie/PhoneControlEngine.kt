package com.rajasekar.bestie

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.provider.Settings
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import androidx.core.content.ContextCompat
import java.util.Locale

/** Local, allow-listed Android phone actions. Unknown phrases are left for normal chat. */
internal object PhoneControlEngine {
    private data class AppTarget(val names: List<String>, val packageName: String)

    private val appTargets = listOf(
        AppTarget(listOf("whatsapp", "வாட்ஸ்அப்", "வாட்சப்"), "com.whatsapp"),
        AppTarget(listOf("youtube", "யூடியூப்"), "com.google.android.youtube"),
        AppTarget(listOf("chrome", "குரோம்"), "com.android.chrome"),
        AppTarget(listOf("gmail", "ஜிமெயில்"), "com.google.android.gm"),
        AppTarget(listOf("maps", "google maps", "மேப்ஸ்"), "com.google.android.apps.maps"),
        AppTarget(listOf("instagram", "இன்ஸ்டாகிராம்"), "com.instagram.android"),
        AppTarget(listOf("facebook", "ஃபேஸ்புக்"), "com.facebook.katana"),
        AppTarget(listOf("spotify", "ஸ்பாட்டிஃபை"), "com.spotify.music")
    )

    fun execute(context: Context, rawText: String): VoiceExecutionResult? {
        val text = normalize(rawText)
        if (text.isBlank()) return null

        if (containsAny(
                text,
                "volume up", "increase volume", "turn up volume", "sound increase", "volume increase",
                "make volume louder", "louder", "volume high", "increase media volume", "media volume up", "sound up", "volume konjam increase", "volume athigama", "satham athigama",
                "சத்தம் கூட்டு", "சத்தத்தை கூட்டு", "சத்தம் அதிகம்", "சத்தத்தை அதிகப்படுத்து",
                "வால்யூம் கூட்டு", "வால்யூம் அதிகப்படுத்து", "ஒலி அதிகப்படுத்து", "ஒலியை கூட்டு"
            )) {
            return adjustMediaVolume(context, increase = true)
        }
        if (containsAny(
                text,
                "volume down", "decrease volume", "turn down volume", "sound decrease", "volume decrease",
                "make volume lower", "quieter", "volume low", "decrease media volume", "media volume down", "sound down", "volume konjam decrease", "volume kammi", "satham kammi",
                "சத்தம் குறை", "சத்தத்தை குறை", "சத்தம் குறைத்துவிடு", "வால்யூம் குறை",
                "வால்யூம் குறைத்துவிடு", "ஒலி குறை", "ஒலியை குறை"
            )) {
            return adjustMediaVolume(context, increase = false)
        }
        if (containsAny(text, "mute", "silence phone", "phone silent", "மியூட்", "சைலண்ட் போடு", "சத்தம் நிறுத்து")) {
            adjustVolume(context, AudioManager.ADJUST_MUTE)
            return result("சரி. Media volume mute செய்துவிட்டேன்.", "Media volume muted.")
        }

        if (containsAny(text, "wifi settings", "wi-fi settings", "open wifi", "வைஃபை செட்டிங்", "வைபை செட்டிங்")) {
            return launchSettings(context, Settings.ACTION_WIFI_SETTINGS, "Wi-Fi settings", "வைஃபை அமைப்புகளைத் திறக்கிறேன்.")
        }
        if (containsAny(text, "bluetooth settings", "open bluetooth", "ப்ளூடூத் செட்டிங்", "ப்ளூடூத் அமைப்பு")) {
            return launchSettings(context, Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth settings", "Bluetooth அமைப்புகளைத் திறக்கிறேன்.")
        }
        if (containsAny(text, "open settings", "phone settings", "செட்டிங் திற", "அமைப்புகளை திற", "அமைப்புகள் திற")) {
            return launchSettings(context, Settings.ACTION_SETTINGS, "Settings", "Phone settings திறக்கிறேன்.")
        }
        if (containsAny(text, "open camera", "launch camera", "கேமரா திற", "கேமராவை திற")) {
            return launchIntent(context, Intent("android.media.action.IMAGE_CAPTURE"), "Camera", "கேமராவைத் திறக்கிறேன்.")
        }
        if (containsAny(text, "open dialer", "open phone", "phone dialer", "டயலர் திற", "போன் திற")) {
            return launchIntent(context, Intent(Intent.ACTION_DIAL), "Phone dialer", "Phone dialer திறக்கிறேன்.")
        }

        if (containsAny(text, "turn on flashlight", "flashlight on", "torch on", "torch podu", "டார்ச் போடு", "லைட் போடு", "பிளாஷ் லைட் போடு")) {
            return setTorch(context, true)
        }
        if (containsAny(text, "turn off flashlight", "flashlight off", "torch off", "torch niruthu", "டார்ச் ஆஃப்", "லைட் அணை", "டார்ச் அணை")) {
            return setTorch(context, false)
        }

        val hasOpenVerb = containsAny(text, "open", "launch", "start", "திற", "திறந்து விடு", "ஓபன்", "open pannu", "திற பண்ணு")
        val app = appTargets.firstOrNull { target ->
            target.names.any { name -> text == name || (text.contains(name) && hasOpenVerb) }
        }
        if (app != null) return launchApp(context, app.packageName, app.names.first())

        return null
    }

    private fun normalize(value: String): String = value.lowercase(Locale.ROOT)
        .replace(Regex("[.,!?;:]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun containsAny(text: String, vararg phrases: String): Boolean = phrases.any { text.contains(it) }

    private fun result(ta: String, en: String): VoiceExecutionResult =
        VoiceExecutionResult(true, if (ta.isNotBlank()) ta else en)

    /**
     * Change media volume by a clearly noticeable 10% of the device's media range.
     * A single ADJUST_RAISE/LOWER step can be too small on some OEM volume curves.
     */
    private fun adjustMediaVolume(context: Context, increase: Boolean): VoiceExecutionResult {
        return try {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val stream = AudioManager.STREAM_MUSIC
            val before = audio.getStreamVolume(stream)
            val maximum = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
            val step = (maximum * 0.15f).toInt().coerceAtLeast(1)
            val target = if (increase) (before + step).coerceAtMost(maximum) else (before - step).coerceAtLeast(0)

            if (target == before) {
                val state = if (increase) "maximum" else "minimum"
                VoiceExecutionResult(true, "Media volume ஏற்கனவே $state நிலையில் உள்ளது ($before/$maximum).")
            } else {
                // setStreamVolume requires MODIFY_AUDIO_SETTINGS in AndroidManifest.
                audio.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
                var actual = audio.getStreamVolume(stream)

                // Some OEM audio stacks ignore a direct set. Fall back to explicit
                // stream steps, then read back the actual value before reporting success.
                if (actual == before) {
                    val direction = if (increase) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                    repeat(kotlin.math.abs(target - before).coerceAtMost(maximum)) {
                        audio.adjustStreamVolume(stream, direction, AudioManager.FLAG_SHOW_UI)
                    }
                    actual = audio.getStreamVolume(stream)
                }

                if (actual == before) {
                    VoiceExecutionResult(true, "Android volume மாற்றத்தை ஏற்கவில்லை. Settings → Sound & vibration-ல் Media volume-ஐச் சரிபார்க்கவும்.")
                } else {
                    val percent = ((actual * 100f) / maximum).toInt()
                    VoiceExecutionResult(
                        true,
                        if (increase) "சரி. Media volume அதிகரித்தது. இப்போது $percent% ($actual/$maximum)."
                        else "சரி. Media volume குறைந்தது. இப்போது $percent% ($actual/$maximum)."
                    )
                }
            }
        } catch (_: SecurityException) {
            VoiceExecutionResult(true, "Media volume மாற்ற அனுமதி கிடைக்கவில்லை. AndroidManifest-ல் MODIFY_AUDIO_SETTINGS permission சேர்க்கப்பட்டுள்ளதா சரிபார்க்கவும்.")
        } catch (_: Exception) {
            VoiceExecutionResult(true, "Media volume-ஐ மாற்ற முடியவில்லை. மீண்டும் முயற்சி செய்யுங்கள்.")
        }
    }

    // Used by the mute command. Keep this separate from the percentage-based
    // media volume step so mute/unmute semantics remain controlled by Android.
    private fun adjustVolume(context: Context, direction: Int) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            direction,
            AudioManager.FLAG_SHOW_UI
        )
    }

    private fun launchSettings(context: Context, action: String, label: String, tamil: String): VoiceExecutionResult =
        launchIntent(context, Intent(action), label, tamil)

    private fun launchIntent(context: Context, intent: Intent, label: String, tamil: String): VoiceExecutionResult {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // Start the activity directly. resolveActivity() can return null on
            // newer Android versions when package visibility hides the handler,
            // even though Android is still able to launch the system activity.
            context.startActivity(intent)
            VoiceExecutionResult(true, tamil)
        } catch (_: android.content.ActivityNotFoundException) {
            VoiceExecutionResult(true, "$label திறக்க முடியவில்லை. இந்த phone-ல் அந்த வசதி கிடைக்கவில்லை.")
        } catch (_: SecurityException) {
            VoiceExecutionResult(true, "$label திறக்க Android அனுமதி கிடைக்கவில்லை.")
        } catch (_: Exception) {
            VoiceExecutionResult(true, "$label திறக்க முடியவில்லை. மீண்டும் முயற்சி செய்யுங்கள்.")
        }
    }

    private fun launchApp(context: Context, packageName: String, label: String): VoiceExecutionResult {
        return try {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (intent == null) {
                VoiceExecutionResult(true, "$label app இந்த phone-ல் install செய்யப்படவில்லை.")
            } else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                VoiceExecutionResult(true, "$label திறக்கிறேன்.")
            }
        } catch (_: Exception) {
            VoiceExecutionResult(true, "$label திறக்க முடியவில்லை.")
        }
    }

    private fun setTorch(context: Context, enabled: Boolean): VoiceExecutionResult {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return VoiceExecutionResult(true, "Torch பயன்படுத்த Camera permission தேவை. Phone Settings → Apps → RAJASEKAR AI → Permissions → Camera அனுமதியை இயக்குங்கள்.")
        }
        return try {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return VoiceExecutionResult(true, "இந்த phone-ல் flashlight கிடைக்கவில்லை.")
            manager.setTorchMode(cameraId, enabled)
            VoiceExecutionResult(true, if (enabled) "சரி. Torch இயக்கிவிட்டேன்." else "சரி. Torch அணைத்துவிட்டேன்.")
        } catch (_: SecurityException) {
            VoiceExecutionResult(true, "Torch-க்கு Camera permission தேவை. App permissions-ல் அனுமதியை இயக்குங்கள்.")
        } catch (_: Exception) {
            VoiceExecutionResult(true, "Torch-ஐ மாற்ற முடியவில்லை. மீண்டும் முயற்சி செய்யுங்கள்.")
        }
    }
}
