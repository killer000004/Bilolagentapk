package uz.bilol.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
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

class BilolWakeService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val CHANNEL_ID = "bilol_wake_channel"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "uz.bilol.assistant.STOP_WAKE"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var mediaPlayer: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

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
        tts = TextToSpeech(this, this)
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BilolAI::WakeListenLock")
        wakeLock?.setReferenceCounted(false)
        wakeLock?.acquire(60 * 60 * 1000L) // 1 soatlik blok himoyasi (qayta yangilanadi)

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

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("uz", "UZ")
            ttsReady = true
        }
    }

    private fun startListeningCycle() {
        if (isDestroyedFlag || isBusySpeaking) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            updateNotification("SpeechRecognizer mavjud emas")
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
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            }
            speechRecognizer?.startListening(recIntent)
        } catch (_: Exception) {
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
        } catch (_: Exception) {
        }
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
            val delay = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1200L else 550L
            scheduleRestart(delay)
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val heard = matches?.firstOrNull()?.trim().orEmpty()
            if (heard.isNotEmpty()) {
                handleHeardText(heard)
            } else {
                scheduleRestart(350)
            }
        }
    }

    private fun handleHeardText(raw: String) {
        val low = raw.lowercase(Locale.getDefault())
        val wakeWords = listOf("bilol", "bilo", "bilol aka", "biloljon", "bilo aka")
        val hasWake = wakeWords.any { low.contains(it) }
        val isCheck = low.contains("eshityapsan") || low.contains("eshityapsiz")
        val waitingCommand = System.currentTimeMillis() < awaitCommandUntilMs

        if (!hasWake && !waitingCommand) {
            scheduleRestart(350)
            return
        }

        awaitCommandUntilMs = 0L

        // Faqat "Bilol" yoki "Bilol, meni eshityapsanmi?" deyilganda tezkor javob
        val cleaned = raw.replace(Regex("(?i)\b(biloljon|bilol|bilo)\b"), "").trim(' ', ',', '.', '!')
        if (cleaned.isEmpty() || isCheck) {
            isBusySpeaking = true
            updateNotification("Javob bermoqda...")
            speakTextAndThen("Eshityapman, aka! Nima xizmat?") {
                awaitCommandUntilMs = System.currentTimeMillis() + 9000L
                isBusySpeaking = false
                updateNotification("Savolingizni ayting...")
                scheduleRestart(250)
            }
            return
        }

        // To'liq savolni Bilol serveriga yuborish
        isBusySpeaking = true
        updateNotification("Javob olinmoqda: ${cleaned.take(36)}")
        askServerAsync(cleaned)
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
                if (voiceSecret.isNotEmpty()) {
                    reqBuilder.addHeader("Authorization", "Bearer $voiceSecret")
                }
                if (ownerPin.isNotEmpty()) {
                    reqBuilder.addHeader("X-Owner-Pin", ownerPin)
                }

                http.newCall(reqBuilder.build()).execute().use { resp ->
                    val rawResp = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw Exception("HTTP ${resp.code}")
                    }
                    val obj = JSONObject(rawResp)
                    val audioB64 = obj.optString("audio_b64", "")
                    val reply = obj.optString("reply", "Javob olindi.")
                    mainHandler.post {
                        if (audioB64.isNotEmpty()) {
                            playMp3Base64(audioB64) { resumeListening() }
                        } else {
                            speakTextAndThen(reply.take(280)) { resumeListening() }
                        }
                    }
                }
            } catch (_: Exception) {
                mainHandler.post {
                    speakTextAndThen("Serverga ulanib bo'lmadi, aka.") { resumeListening() }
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

    private fun speakTextAndThen(text: String, onDone: () -> Unit) {
        if (!ttsReady) {
            mainHandler.postDelayed(onDone, 900)
            return
        }
        val id = "bilol_${System.currentTimeMillis()}"
        tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { mainHandler.post(onDone) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { mainHandler.post(onDone) }
        })
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    private fun resumeListening() {
        isBusySpeaking = false
        updateNotification("Bilol eshitmoqda... ('Bilol' deb chaqiring)")
        scheduleRestart(350)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Bilol ovozli yordamchi", NotificationManager.IMPORTANCE_LOW)
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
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
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        isDestroyedFlag = true
        mainHandler.removeCallbacksAndMessages(null)
        try { speechRecognizer?.destroy() } catch (_: Exception) {}
        try { mediaPlayer?.release() } catch (_: Exception) {}
        try { tts?.shutdown() } catch (_: Exception) {}
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
