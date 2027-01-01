package uz.bilol.assistant

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Base64
import androidx.core.app.NotificationCompat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class BilolWakeService : Service() {

    companion object {
        const val CHANNEL_ID = "bilol_wake_channel"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "uz.bilol.assistant.STOP_WAKE"
        private const val SAMPLE_RATE = 16000
        private const val PRE_ROLL_FRAMES = 5 // 500 ms oldingi ovoz (utterance.ts uslubi)
        private const val ACK_TEXT = "Eshityapman, aka! Nima xizmat?"
        private const val ACK_FILE_NAME = "bilol_wake_ack.mp3"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var mediaPlayer: MediaPlayer? = null
    @Volatile private var running = false
    @Volatile private var busySpeaking = false
    @Volatile private var awaitingCommandUntilMs = 0L
    @Volatile private var lastSpokenText = ""
    @Volatile private var lastSpokenAtMs = 0L
    private val uploading = AtomicBoolean(false)
    private var recThread: Thread? = null

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BilolAI::AudioRecordLock")
        wakeLock?.setReferenceCounted(false)
        wakeLock?.acquire(60 * 60 * 1000L)

        val notif = buildNotification("Mikrofon ishga tushmoqda...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        prefetchAckAudio()
        running = true
        recThread = Thread { recordLoop() }.also { it.start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            SecurePrefs.setWakeEnabled(this, false)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun ackFile(): File = File(cacheDir, ACK_FILE_NAME)

    private fun prefetchAckAudio() {
        val f = ackFile()
        if (f.exists() && f.length() > 1000L) return
        Thread {
            try {
                val baseUrl = SecurePrefs.getServerUrl(this)
                val secret = SecurePrefs.getVoiceSecret(this)
                val bodyJson = JSONObject().put("text", ACK_TEXT).toString()
                val reqBuilder = Request.Builder()
                    .url("$baseUrl/tts")
                    .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                if (secret.isNotEmpty()) reqBuilder.addHeader("Authorization", "Bearer $secret")
                http.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val b64 = JSONObject(resp.body?.string().orEmpty()).optString("audio_b64", "")
                        if (b64.isNotEmpty()) f.writeBytes(Base64.decode(b64, Base64.DEFAULT))
                    }
                }
            } catch (_: Exception) {}
        }.start()
    }

    /** echo.ts uslubi: Bilol o'zining oxirgi gapini qaytib eshitsa e'tiborsiz qoldiradi */
    private fun isPastEcho(heard: String): Boolean {
        if (System.currentTimeMillis() - lastSpokenAtMs > 12000L) return false
        val said = lastSpokenText
        if (said.isBlank()) return false
        val words = { s: String -> s.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() } }
        val h = words(heard)
        val p = words(said)
        if (h.size < 4 || p.size < 3) return false
        val same = { a: String, b: String -> a == b || (a.length >= 4 && b.startsWith(a.take(4))) }
        val cut = BooleanArray(h.size)
        for (i in h.indices) {
            for (j in p.indices) {
                var k = 0
                while (i + k < h.size && j + k < p.size && same(h[i + k], p[j + k])) k++
                if (k >= 3) for (n in i until i + k) cut[n] = true
            }
        }
        return cut.count { it } >= (0.7 * h.size)
    }

    /** voiceCheck.ts uslubi: xatolik bo'lsa ham yordamchi kar bo'lib qolmaydi (fail-open) */
    private fun passesOwnerCheck(pcmBytes: ByteArray): Boolean {
        return try {
            if (!VoiceId.isEnrolled(this)) true else VoiceId.matchesOwner(this, pcmBytes)
        } catch (_: Exception) {
            true
        }
    }

    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 85)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 120)
            mainHandler.postDelayed({ tg.release() }, 180)
        } catch (_: Exception) {}
    }

    @SuppressLint("MissingPermission")
    private fun recordLoop() {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE / 2)

        val audioRecord = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        } catch (e: Exception) {
            updateNotification("Mikrofon ochilmadi: ${e.message?.take(22)}")
            return
        }

        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            updateNotification("Mikrofon ruxsatini tekshiring!")
            audioRecord.release()
            return
        }

        audioRecord.startRecording()

        val frameSize = 1600 // 100 ms @ 16 kHz
        val buf = ShortArray(frameSize)
        val pcmOut = ByteArrayOutputStream()
        val preRoll = ArrayDeque<ByteArray>(PRE_ROLL_FRAMES)

        var noiseSum = 0.0
        var calCount = 0
        while (running && calCount < 8) {
            val r = audioRecord.read(buf, 0, frameSize)
            if (r > 0) {
                var s = 0.0
                for (i in 0 until r) s += buf[i].toDouble() * buf[i].toDouble()
                noiseSum += sqrt(s / r)
                calCount++
            }
        }
        val noiseFloor = if (calCount > 0) noiseSum / calCount else 450.0
        val threshold = (noiseFloor * 3.0).coerceIn(1100.0, 3200.0)
        updateNotification("Tinglayapti (tez)... 'Bilol' deng")

        var inSpeech = false
        var silenceMs = 0L
        var speechMs = 0L

        try {
            while (running) {
                val read = audioRecord.read(buf, 0, frameSize)
                if (read <= 0) {
                    Thread.sleep(40)
                    continue
                }
                if (busySpeaking || uploading.get()) {
                    inSpeech = false
                    pcmOut.reset()
                    preRoll.clear()
                    silenceMs = 0L
                    speechMs = 0L
                    continue
                }

                var sum = 0.0
                for (i in 0 until read) {
                    val v = buf[i].toDouble()
                    sum += v * v
                }
                val rms = sqrt(sum / read)
                val frameBytes = shortsToBytes(buf, read)
                val awaiting = System.currentTimeMillis() < awaitingCommandUntilMs
                val maxSpeechMs = if (awaiting) 5500L else 2800L

                if (rms > threshold) {
                    if (!inSpeech) {
                        inSpeech = true
                        pcmOut.reset()
                        // 500 ms pre-rollni boshiga qo'shamiz ("Bi-" kesilmasligi uchun)
                        for (pf in preRoll) pcmOut.write(pf)
                        speechMs = 0L
                    }
                    silenceMs = 0L
                    speechMs += 100L
                    pcmOut.write(frameBytes)
                } else if (inSpeech) {
                    silenceMs += 100L
                    pcmOut.write(frameBytes)
                    if (silenceMs >= 450L || speechMs >= maxSpeechMs) {
                        val pcmBytes = pcmOut.toByteArray()
                        pcmOut.reset()
                        preRoll.clear()
                        inSpeech = false
                        silenceMs = 0L
                        val durMs = speechMs
                        speechMs = 0L
                        if (durMs >= 300L && pcmBytes.size > 9000) {
                            if (!passesOwnerCheck(pcmBytes)) {
                                updateNotification("Begona ovoz e'tiborga olinmadi")
                                continue
                            }
                            if (uploading.compareAndSet(false, true)) {
                                val wav = wrapPcmInWav(pcmBytes, SAMPLE_RATE)
                                Thread {
                                    try {
                                        sendWavToServer(wav)
                                    } finally {
                                        uploading.set(false)
                                    }
                                }.start()
                            }
                        }
                    }
                } else {
                    if (preRoll.size >= PRE_ROLL_FRAMES) preRoll.removeFirst()
                    preRoll.addLast(frameBytes)
                }
            }
        } catch (e: Exception) {
            updateNotification("Mikrofon xatosi: ${e.message?.take(22)}")
        } finally {
            try { audioRecord.stop() } catch (_: Exception) {}
            audioRecord.release()
        }
    }

    private fun shortsToBytes(buf: ShortArray, count: Int): ByteArray {
        val bb = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) bb.putShort(buf[i])
        return bb.array()
    }

    private fun wrapPcmInWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val totalDataLen = pcm.size + 36
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(totalDataLen)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1.toShort())
            putShort(1.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2.toShort())
            putShort(16.toShort())
            put("data".toByteArray())
            putInt(pcm.size)
        }.array()
        return header + pcm
    }

    private fun sendWavToServer(wavBytes: ByteArray) {
        try {
            wakeLock?.let { if (!it.isHeld) it.acquire(60 * 60 * 1000L) }
            val baseUrl = SecurePrefs.getServerUrl(this)
            val secret = SecurePrefs.getVoiceSecret(this)
            val ownerPin = SecurePrefs.getOwnerPin(this)
            val awaiting = System.currentTimeMillis() < awaitingCommandUntilMs
            val hasAckCache = ackFile().exists() && ackFile().length() > 1000L

            updateNotification("Tekshirilmoqda...")
            val bodyJson = JSONObject()
                .put("audio_b64", Base64.encodeToString(wavBytes, Base64.NO_WRAP))
                .put("awaiting_command", awaiting)
                .put("skip_ack_audio", hasAckCache)
                .toString()

            val reqBuilder = Request.Builder()
                .url("$baseUrl/voice-wake")
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            if (secret.isNotEmpty()) reqBuilder.addHeader("Authorization", "Bearer $secret")
            if (ownerPin.isNotEmpty()) reqBuilder.addHeader("X-Owner-Pin", ownerPin)

            http.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    updateNotification("Server xato: HTTP ${resp.code}")
                    return@use
                }
                val obj = JSONObject(raw)
                val heard = obj.optString("heard", "")
                val reply = obj.optString("reply", "")
                val triggered = obj.optBoolean("triggered", false)
                val audioB64 = obj.optString("audio_b64", "")
                val awaitingNext = obj.optBoolean("awaiting_next", false)

                if (!triggered || isPastEcho(heard)) {
                    updateNotification(if (heard.isNotEmpty()) "Tinglayapti... (${heard.take(18)})" else "Tinglayapti (tez)... 'Bilol' deng")
                    return@use
                }

                val instant = InstantCommands.tryExecute(this, heard)
                awaitingCommandUntilMs = 0L
                busySpeaking = true
                beep()
                if (instant.handled) {
                    lastSpokenText = instant.reply
                    lastSpokenAtMs = System.currentTimeMillis()
                    updateNotification("Bajarildi: ${instant.reply}")
                    playServerTtsAsync(instant.reply) {
                        busySpeaking = false
                        updateNotification("Tinglayapti (tez)... 'Bilol' deng")
                    }
                    return@use
                }

                lastSpokenText = if (awaitingNext) ACK_TEXT else reply
                lastSpokenAtMs = System.currentTimeMillis()
                updateNotification("Javob bermoqda...")
                mainHandler.post {
                    val onFinish = {
                        if (awaitingNext) {
                            awaitingCommandUntilMs = System.currentTimeMillis() + 12000L
                            updateNotification("Savolingizni ayting...")
                        } else {
                            updateNotification("Tinglayapti (tez)... 'Bilol' deng")
                        }
                        busySpeaking = false
                    }
                    if (awaitingNext && hasAckCache) {
                        playLocalFile(ackFile(), onFinish)
                    } else if (audioB64.isNotEmpty()) {
                        playMp3Base64(audioB64, onFinish)
                    } else {
                        busySpeaking = false
                        updateNotification("Tinglayapti (tez)... 'Bilol' deng")
                    }
                }
            }
        } catch (_: Exception) {
            updateNotification("Tinglayapti (tez)... 'Bilol' deng")
        }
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
                    val b64 = if (resp.isSuccessful) JSONObject(resp.body?.string().orEmpty()).optString("audio_b64", "") else ""
                    mainHandler.post {
                        if (b64.isNotEmpty()) playMp3Base64(b64, onDone) else onDone()
                    }
                }
            } catch (_: Exception) {
                mainHandler.post(onDone)
            }
        }.start()
    }

    private fun playMp3Base64(b64: String, onDone: () -> Unit) {
        try {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val tmp = File(cacheDir, "bilol_reply.mp3")
            tmp.writeBytes(bytes)
            playLocalFile(tmp, onDone)
        } catch (_: Exception) {
            onDone()
        }
    }

    private fun playLocalFile(file: File, onDone: () -> Unit) {
        try {
            mediaPlayer?.release()
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(file.absolutePath)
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
        running = false
        mainHandler.removeCallbacksAndMessages(null)
        try { mediaPlayer?.release() } catch (_: Exception) {}
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
