package uz.bilol.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var btnToggleWake: Button
    private lateinit var btnAdminSettings: Button
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    @Volatile private var enrollingVoice = false

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micOk = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (micOk) {
            startWakeService()
        } else {
            Toast.makeText(this, "Mikrofon ruxsati kerak!", Toast.LENGTH_LONG).show()
        }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        val uris = if (result.resultCode == RESULT_OK && data != null) {
            WebChromeClient.FileChooserParams.parseResult(result.resultCode, data)
        } else {
            null
        }
        filePathCallback?.onReceiveValue(uris)
        filePathCallback = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        btnToggleWake = findViewById(R.id.btnToggleWake)
        btnAdminSettings = findViewById(R.id.btnAdminSettings)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = true
        }
        webView.addJavascriptInterface(BilolPhoneBridge(), "BilolPhone")
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                request.grant(request.resources)
            }

            override fun onShowFileChooser(
                wv: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                return try {
                    val intent = params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Exception) {
                    filePathCallback = null
                    false
                }
            }
        }

        webView.loadUrl(SecurePrefs.getServerUrl(this))

        btnToggleWake.setOnClickListener {
            if (SecurePrefs.isWakeEnabled(this)) {
                stopWakeService()
            } else {
                requestWakePermissionsAndStart()
            }
        }

        btnAdminSettings.setOnClickListener { showSettingsDialog() }

        updateWakeButton()
        if (SecurePrefs.isWakeEnabled(this)) {
            requestWakePermissionsAndStart()
        }
    }

    private fun requestWakePermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            permLauncher.launch(needed.toTypedArray())
        } else {
            startWakeService()
        }
    }

    private fun startWakeService() {
        SecurePrefs.setWakeEnabled(this, true)
        val intent = Intent(this, BilolWakeService::class.java)
        ContextCompat.startForegroundService(this, intent)
        updateWakeButton()
        askIgnoreBatteryOptimization()
        Toast.makeText(this, "Bilol blok holatida ham eshitishni boshladi!", Toast.LENGTH_SHORT).show()
    }

    private fun stopWakeService() {
        SecurePrefs.setWakeEnabled(this, false)
        stopService(Intent(this, BilolWakeService::class.java))
        updateWakeButton()
        Toast.makeText(this, "Fon tinglash o'chirildi", Toast.LENGTH_SHORT).show()
    }

    private fun updateWakeButton() {
        val on = SecurePrefs.isWakeEnabled(this)
        btnToggleWake.text = if (on) "🎙 Fon tinglash: YOQIQ" else "🎙 Fon tinglash: O'chiq"
    }

    private fun askIgnoreBatteryOptimization() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                try {
                    val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(i)
                } catch (_: Exception) {
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun recordVoiceSample(statusLabel: TextView) {
        if (enrollingVoice) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        val wasWakeOn = SecurePrefs.isWakeEnabled(this)
        if (wasWakeOn) {
            stopService(Intent(this, BilolWakeService::class.java))
        }
        enrollingVoice = true
        statusLabel.text = "🎙 3.5 soniya gapiring: «Bilol, menga yordam ber»..."
        Thread {
            val sr = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(sr)
            var rec: AudioRecord? = null
            val pcm = ByteArrayOutputStream()
            try {
                rec = AudioRecord(
                    MediaRecorder.AudioSource.MIC, sr,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2
                )
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    runOnUiThread {
                        statusLabel.text = "Mikrofon ochilmadi!"
                    }
                } else {
                    rec.startRecording()
                    val buf = ShortArray(1600)
                    val endAt = System.currentTimeMillis() + 3500L
                    while (System.currentTimeMillis() < endAt) {
                        val r = rec.read(buf, 0, buf.size)
                        if (r > 0) {
                            val bb = ByteBuffer.allocate(r * 2).order(ByteOrder.LITTLE_ENDIAN)
                            for (i in 0 until r) bb.putShort(buf[i])
                            pcm.write(bb.array())
                        }
                    }
                    rec.stop()
                    val count = VoiceId.enrollSample(this, pcm.toByteArray())
                    runOnUiThread {
                        if (count > 0) {
                            statusLabel.text = "✅ Ovoz izi saqlandi: $count/${VoiceId.maxSamples()} namuna (faqat telefonda)"
                            Toast.makeText(this, "Ovoz namunasi saqlandi ($count/${VoiceId.maxSamples()})!", Toast.LENGTH_SHORT).show()
                        } else {
                            statusLabel.text = "Ovoz juda past bo'ldi — qaytadan gapirib ko'ring."
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    statusLabel.text = "Xatolik: ${e.message?.take(40)}"
                }
            } finally {
                try { rec?.release() } catch (_: Exception) {}
                enrollingVoice = false
                if (wasWakeOn && SecurePrefs.isWakeEnabled(this)) {
                    ContextCompat.startForegroundService(this, Intent(this, BilolWakeService::class.java))
                }
            }
        }.start()
    }

    private fun showSettingsDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }

        val urlInput = EditText(this).apply {
            hint = "Server URL"
            setText(SecurePrefs.getServerUrl(this@MainActivity))
        }
        val pinInput = EditText(this).apply {
            hint = "Admin PIN (Render OWNER_WEB_PIN)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(SecurePrefs.getOwnerPin(this@MainActivity))
        }
        val secretInput = EditText(this).apply {
            hint = "Server kaliti (BILOL_VOICE_SECRET)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(SecurePrefs.getVoiceSecret(this@MainActivity))
        }

        val voiceStatus = TextView(this).apply {
            setPadding(0, 24, 0, 8)
            val c = VoiceId.sampleCount(this@MainActivity)
            text = if (c > 0) "🔐 Ovoz izi: $c/${VoiceId.maxSamples()} namuna (faqat sizga javob beradi)"
                   else "🔐 Ovoz izi: yozib olinmagan (3-5 namuna tavsiya etiladi)"
        }
        val btnEnrollVoice = Button(this).apply {
            text = "🎙 Ovozni yozib olish (namuna qo'shish)"
            setOnClickListener { recordVoiceSample(voiceStatus) }
        }
        val btnClearVoice = Button(this).apply {
            text = "🗑 Ovoz izini tozalash"
            setOnClickListener {
                VoiceId.clear(this@MainActivity)
                voiceStatus.text = "🔐 Ovoz izi: tozalandi (yozib olinmagan)"
                Toast.makeText(this@MainActivity, "Ovoz izi o'chirildi", Toast.LENGTH_SHORT).show()
            }
        }

        val accOn = BilolAccessibilityService.isEnabled()
        val btnAccessibility = Button(this).apply {
            text = if (accOn) "📱 Ekran boshqaruvi: YOQIQ (Sozlamalar)" else "📱 Ekran boshqaruvini yoqish"
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    Toast.makeText(this@MainActivity, "Bilol AI xizmatini topib yoqing!", Toast.LENGTH_LONG).show()
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Sozlamalarni ochib bo'lmadi", Toast.LENGTH_SHORT).show()
                }
            }
        }

        container.addView(urlInput)
        container.addView(pinInput)
        container.addView(secretInput)
        container.addView(voiceStatus)
        container.addView(btnEnrollVoice)
        container.addView(btnClearVoice)
        container.addView(btnAccessibility)

        AlertDialog.Builder(this)
            .setTitle("Bilol AI Sozlamalari")
            .setMessage("Barcha ma'lumotlar va ovoz izi faqat telefoningizning yopiq xotirasida saqlanadi.")
            .setView(container)
            .setPositiveButton("Saqlash") { _, _ ->
                SecurePrefs.setServerUrl(this, urlInput.text.toString())
                SecurePrefs.setOwnerPin(this, pinInput.text.toString())
                SecurePrefs.setVoiceSecret(this, secretInput.text.toString())
                webView.loadUrl(SecurePrefs.getServerUrl(this))
                Toast.makeText(this, "Saqlandi!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Bekor qilish", null)
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    inner class BilolPhoneBridge {
        @JavascriptInterface
        fun runCommand(text: String): String {
            return try {
                val res = InstantCommands.tryExecute(this@MainActivity, text)
                JSONObject()
                    .put("handled", res.handled)
                    .put("reply", res.reply)
                    .toString()
            } catch (e: Exception) {
                JSONObject()
                    .put("handled", false)
                    .put("reply", "")
                    .toString()
            }
        }
    }
}
