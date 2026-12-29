package uz.bilol.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import androidx.core.app.NotificationCompat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

class BilolWakeService : Service() {

    companion object {
        const val CHANNEL_ID = "bilol_wake_channel"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "uz.bilol.assistant.STOP_WAKE"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var mediaPlayer: MediaPlayer? = null

    private var isDestroyedFlag = false
    private var isBusySpeaking = false
    private var awaitCommandUntilMs = 0L

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BilolAI::WakeListenLock")
        wakeLock?.setReferenceCounted(false)
        wakeLock?.acquire(60 * 60 * 1000L)

        val notif = buildNotification("Bilol eshitmoqda... ('Bilol' deb chaqiring)")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        mainHandler.postDelayed({ startListeningCycle() }, 400)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            SecurePrefs.setWakeEnabled(this, false)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 180)
            mainHandler.postDelayed({ tg.release() }, 250)
        } catch (_: Exception) {}
    }

    private fun startListeningCycle() {
        if (isDestroyedFlag || isBusySpeaking) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            updateNotification("Google ovoz xizmati topilmadi")
            return
        }
        try {
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                    setRecognitionListener(listener)
                }
            }
            val recIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uz-UZ")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1200L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
            }
            speechRecognizer?.startListening(recIntent)
        } catch (e: Exception) {
            updateNotification("Qayta urinilmoqda: ${e.message?.take(25)}")
            scheduleRestart(1200)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (isDestroyedFlag || isBusySpeaking) return
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.postDelayed(restartRunnable, delayMs)
    }

    private val restartRunnable = Runnable {
        try {
            wakeLock?.let { if (!it.isHeld) it.acquire(60 * 60 * 1000L) }
            speechRecognizer?.cancel()
        } catch (_: Exception) {}
        startListeningCycle()
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onError(error: Int) {
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                updateNotification("Mikrofon ruxsati berilmagan!")
                return
            }
            if (error == SpeechRecognizer.ERROR_AUDIO || error == SpeechRecognizer.ERROR_SERVER) {
                updateNotification("Ovoz xatosi ($error) — qayta ulanmoqda")
            }
            val delay = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1200L else 550L
            scheduleRestart(delay)
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val heard = matches.firstOrNull()?.trim().orEmpty()
            if (heard.isNotEmpty()) {
                updateNotification("Eshitildi: ${heard.take(36)}")
                handleHeardText(heard, matches.joinToString(" ").lowercase(Locale.getDefault()))
            } else {
                scheduleRestart(350)
            }
        }
    }

    private fun handleHeardText(raw: String, allVariantsLow: String) {
        val wakeWords = listOf(
            "bilol", "bilo", "bilal", "belol", "pilol", "bill", "bila",
            "билол", "било", "билал", "белол", "білол"
        )
        val hasWake = wakeWords.any { allVariantsLow.contains(it) }
        val isCheck = allVariantsLow.contains("eshityapsan") || allVariantsLow.contains("eshityapsiz") || allVariantsLow.contains("слышишь")
        val waitingCommand = System.currentTimeMillis() < awaitCommandUntilMs

        if (!hasWake && !waitingCommand) {
            scheduleRestart(350)
            return
        }

        awaitCommandUntilMs = 0L
        beep()

        val cleaned = raw.replace(Regex("(?i)\\b(biloljon|bilol|bilal|bilo|belol|билол|било)\\b"), "").trim(' ', ',', '.', '!')
        if (cleaned.isEmpty() || isCheck) {
            isBusySpeaking = true
            updateNotification("Javob bermoqda...")
            playServerTtsAsync("Eshityapman, aka! Nima xizmat?") {
                awaitCommandUntilMs = System.currentTimeMillis() + 10000L
                isBusySpeaking = false
                updateNotification("Savolingizni ayting...")
                scheduleRestart(250)
            }
            return
        }

        isBusySpeaking = true
        updateNotification("Javob olinmoqda: ${cleaned.take(32)}")
        askServerAsync(cleaned)
    }

    private fun playServerTtsAsync(text: String, onDone: () -> Unit) {
        Thread {
            try {
                val baseUrl = SecurePrefs.getServerUrl(this)
                val secret = SecurePrefs.getVoiceSecret(this)
                val bodyJson = JSONObject().put("text", text).toString()
                val reqBuilder = Request.Builder()
                    .url("$baseUrl/tts")
                    .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                if (secret.isNotEmpty()) reqBuilder.addHeader("Authorization", "Bearer $secret")

                http.newCall(reqBuilder.build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    val b64 = if (resp.isSuccessful) JSONObject(raw).optString("audio_b64", "") else ""
                    mainHandler.post {
                        if (b64.isNotEmpty()) playMp3Base64(b64, onDone) else {
                            updateNotification("TTS javob kelmadi (${resp.code})")
                            onDone()
                        }
                    }
                }
            } catch (_: Exception) {
                mainHandler.post {
                    updateNotification("Serverga ulanib bo'lmadi")
                    onDone()
                }
            }
        }.start()
    }

    private fun askServerAsync(question: String) {
        Thread {
            try {
                val baseUrl = SecurePrefs.getServerUrl(this)
                val ownerPin = SecurePrefs.getOwnerPin(this)
                val voiceSecret = SecurePrefs.getVoiceSecret(this)

                val bodyJson = JSONObject().put("text", question).toString()
                val reqBuilder = Request.Builder()
                    .url("$baseUrl/ask")
                    .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                if (voiceSecret.isNotEmpty()) reqBuilder.addHeader("Authorization", "Bearer $voiceSecret")
                if (ownerPin.isNotEmpty()) reqBuilder.addHeader("X-Owner-Pin", ownerPin)

                http.newCall(reqBuilder.build()).execute().use { resp ->
                    val rawResp = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        mainHandler.post {
                            updateNotification("Server xato: HTTP ${resp.code}")
                            resumeListening()
                        }
                        return@use
                    }
                    val obj = JSONObject(rawResp)
                    val audioB64 = obj.optString("audio_b64", "")
                    mainHandler.post {
                        if (audioB64.isNotEmpty()) {
                            playMp3Base64(audioB64) { resumeListening() }
                        } else {
                            updateNotification("Javob ovozi bo'sh")
                            resumeListening()
                        }
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    updateNotification("Ulanish xatosi: ${e.message?.take(22)}")
                    resumeListening()
                }
            }
        }.start()
    }

    private fun playMp3Base64(b64: String, onDone: () -> Unit) {
        try {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val tmp = File(cacheDir, "bilol_reply.mp3")
            tmp.writeBytes(bytes)
            mediaPlayer?.release()
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(tmp.absolutePath)
                setOnCompletionListener {
                    it.release()
                    mediaPlayer = null
                    onDone()
                }
                setOnErrorListener { mp, _, _ ->
                    mp.release()
                    mediaPlayer = null
                    onDone()
                    true
                }
                prepare()
                start()
            }
        } catch (_: Exception) {
            onDone()
        }
    }

    private fun resumeListening() {
        isBusySpeaking = false
        updateNotification("Bilol eshitmoqda... ('Bilol' deb chaqiring)")
        scheduleRestart(350)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Bilol ovozli yordamchi", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, BilolWakeService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Bilol AI faol")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "To'xtatish", stopIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        isDestroyedFlag = true
        mainHandler.removeCallbacksAndMessages(null)
        try { speechRecognizer?.destroy() } catch (_: Exception) {}
        try { mediaPlayer?.release() } catch (_: Exception) {}
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
