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
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        // 0) Routines (Ovozli ssenariylar — 0.1 soniyada, internetsiz!)
        if (low.contains("uxlash") || low.contains("uxlayman") || low.contains("tun rejimi") || low.contains("ухла") || low.contains("спать")) {
            setTorch(context, false)
            setVolumePercent(am, 0)
            return Result(true, "Xayrli tun, aka! Chiroq va ovoz o'chirildi.")
        }
        if (low.contains("kino vaqti") || low.contains("film vaqti") || low.contains("кино")) {
            setVolumePercent(am, 40)
            openPackage(context, "com.google.android.youtube")
            return Result(true, "Kino vaqti! Ovoz 40 foizga qo'yildi, YouTube ochyapman.")
        }
        if (low.contains("ish rejimi") || low.contains("ish vaqti") || low.contains("иш режим") || low.contains("работа")) {
            setVolumePercent(am, 50)
            openPackage(context, "org.telegram.messenger")
            return Result(true, "Ish rejimi yoqildi, aka! Telegram ochyapman.")
        }
        if (low.contains("xayrli tong") || low.contains("uyg'ondim") || low.contains("uygondim") || low.contains("доброе утро")) {
            setVolumePercent(am, 70)
            val t = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            val d = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date())
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            return Result(true, "Xayrli tong, aka! Soat $t, bugun $d, zaryad $pct foiz.")
        }

        // 1) Fonar / Chiroq
        if (low.contains("chiroq") || low.contains("fonar") || low.contains("фонар")) {
            val turnOn = low.contains("yoq") || low.contains("och") || low.contains("включ")
            val turnOff = low.contains("o'chir") || low.contains("ochir") || low.contains("yop") || low.contains("выключ")
            if (turnOn || turnOff) {
                return if (setTorch(context, turnOn)) {
                    Result(true, if (turnOn) "Chiroq yoqildi, aka!" else "Chiroq o'chirildi, aka!")
                } else {
                    Result(true, "Chiroqni boshqarib bo'lmadi.")
                }
            }
        }

        // 2) Ovoz balandligi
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
                setVolumePercent(am, 0)
                return Result(true, "Ovoz o'chirildi!")
            }
        }

        // 3) Soat / Sana (lotin, kirill va ruscha)
        if (low.contains("soat") || low.contains("vaqt") || low.contains("соат") || low.contains("вақт") || low.contains("нечи") || low.contains("сколько врем") || low.contains("время")) {
            val t = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            return Result(true, "Hozir soat $t, aka.")
        }
        if (low.contains("bugun qaysi") || low.contains("nechanchi sana") || low.contains("sana nima") || low.contains("sana") || low.contains("сана") || low.contains("бугун") || low.contains("число")) {
            val d = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date())
            return Result(true, "Bugun $d sana, aka.")
        }

        // 4) Batareya / Zaryad
        if (low.contains("zaryad") || low.contains("batarey") || low.contains("заряд")) {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            return Result(true, "Telefon zaryadi $pct foiz, aka.")
        }

        // 5) Ilovalarni tezkor ochish
        if (low.contains("och") || low.contains("открой")) {
            val apps = listOf(
                listOf("telegram", "телеграм") to "org.telegram.messenger",
                listOf("whatsapp", "vatsap") to "com.whatsapp",
                listOf("youtube", "yutub", "ютуб") to "com.google.android.youtube",
                listOf("chrome", "brauzer", "хром") to "com.android.chrome",
                listOf("sozlama", "настройк") to "com.android.settings",
            )
            for ((keys, pkg) in apps) {
                if (keys.any { low.contains(it) }) {
                    return if (openPackage(context, pkg)) {
                        Result(true, "Ochyapman, aka!")
                    } else {
                        Result(true, "Bu ilova telefonda topilmadi.")
                    }
                }
            }
        }

        return Result(false)
    }

    private fun setVolumePercent(am: AudioManager, percent: Int) {
        try {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val target = (max * percent.coerceIn(0, 100)) / 100
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
        } catch (_: Exception) {}
    }

    private fun openPackage(context: Context, pkg: String): Boolean {
        return try {
            val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun setTorch(context: Context, enabled: Boolean): Boolean {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val camId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            cm.setTorchMode(camId, enabled)
            true
        } catch (_: Exception) {
            false
        }
    }
}
