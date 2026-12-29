package uz.bilol.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var btnToggleWake: Button
    private lateinit var btnAdminSettings: Button
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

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

        container.addView(urlInput)
        container.addView(pinInput)
        container.addView(secretInput)

        AlertDialog.Builder(this)
            .setTitle("Bilol AI Sozlamalari")
            .setMessage("Ma'lumotlar faqat telefoningizning shifrlangan xotirasida saqlanadi.")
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
}
