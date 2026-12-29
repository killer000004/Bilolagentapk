package uz.bilol.assistant

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.BatteryManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object InstantCommands {
    data class Result(val handled: Boolean, val reply: String = "")

    fun tryExecute(context: Context, rawText: String): Result {
        val low = rawText.lowercase(Locale.getDefault())

        if (low.contains("chiroq") || low.contains("fonar") || low.contains("фонар")) {
            val turnOn = low.contains("yoq") || low.contains("och") || low.contains("включ")
            val turnOff = low.contains("o'chir") || low.contains("ochir") || low.contains("yop") || low.contains("выключ")
            if (turnOn || turnOff) {
                return if (setTorch(context, turnOn)) {
                    Result(true, if (turnOn) "Chiroq yoqildi, aka!" else "Chiroq o'chirildi, aka!")
                } else Result(true, "Chiroqni boshqarib bo'lmadi.")
            }
        }

        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (low.contains("ovoz") || low.contains("громк")) {
            if (low.contains("baland") || low.contains("ko'tar") || low.contains("kotar") || low.contains("oshir") || low.contains("прибав")) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
                return Result(true, "Ovoz balandlatildi!")
            }
            if (low.contains("pasay") || low.contains("kamay") || low.contains("sekin") || low.contains("убав")) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
                return Result(true, "Ovoz pasaytirildi!")
            }
            if (low.contains("o'chir") || low.contains("ochir") || low.contains("jim") || low.contains("тиш")) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
                return Result(true, "Ovoz o'chirildi!")
            }
        }

        if (low.contains("soat nech") || low.contains("vaqt nech") || low.contains("сколько врем")) {
            return Result(true, "Hozir soat ${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())}, aka.")
        }
        if (low.contains("bugun qaysi") || low.contains("nechanchi sana") || low.contains("sana nima")) {
            return Result(true, "Bugun ${SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date())} sana, aka.")
        }
                // 3) Soat / Sana
        if (low.contains("soat nech") || low.contains("vaqt nech") || low.contains("сколько врем")) {
            val t = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            return Result(true, "Hozir soat $t, aka.")
        }
        if (low.contains("bugun qaysi") || low.contains("nechanchi sana") || low.contains("sana nima")) {
            val d = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date())
            return Result(true, "Bugun $d sana, aka.")
        }
        if (low.contains("zaryad") || low.contains("batarey") || low.contains("заряд")) {
            val pct = (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            return Result(true, "Telefon zaryadi $pct foiz, aka.")
        }

        if (low.contains("och") || low.contains("открой")) {
            val apps = listOf(
                listOf("telegram", "телеграм") to "org.telegram.messenger",
                listOf("whatsapp", "vatsap") to "com.whatsapp",
                listOf("youtube", "yutub", "ютуб") to "com.google.android.youtube",
                listOf("chrome", "brauzer", "хром") to "com.android.chrome",
                listOf("sozlama", "настройк") to "com.android.settings"
            )
            for ((keys, pkg) in apps) {
                if (keys.any { low.contains(it) }) {
                    val launch = context.packageManager.getLaunchIntentForPackage(pkg)
                    return if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(launch)
                        Result(true, "Ochyapman, aka!")
                    } else Result(true, "Bu ilova telefonda topilmadi.")
                }
            }
        }
        return Result(false)
    }

        private fun setTorch(context: Context, enabled: Boolean): Boolean {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val camId = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            cm.setTorchMode(camId, enabled)
            true
        } catch (_: Exception) {
            false
        }
    }
}

