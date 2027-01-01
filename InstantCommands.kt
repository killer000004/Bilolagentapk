package uz.bilol.assistant

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object InstantCommands {

    data class Result(val handled: Boolean, val reply: String = "")
    private const val PREF_ROUTINES = "bilol_routines_prefs"
    private const val KEY_ROUTINES = "items"

    fun tryExecute(context: Context, rawText: String, depth: Int = 0): Result {
        val low = rawText.lowercase(Locale.getDefault())
            .replace(Regex("\\b(biloljon|bilol|bilal|bilo|belol|билол|било)\\b"), "")
            .trim(' ', ',', '.', '!', '?')
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        // -1) Ovoz bilan yangi Routine yaratish: "men <ibora> desam, <step1> va <step2>"
        if (depth == 0) {
            val m = Regex("men\\s+(.+?)\\s+desam[,\\s]+(.+)").find(low)
            if (m != null) {
                val phrase = m.groupValues[1].trim()
                val stepsRaw = m.groupValues[2].trim()
                val steps = stepsRaw.split(Regex("\\s+va\\s+|,\\s*")).map { it.trim() }.filter { it.isNotEmpty() }
                if (phrase.isNotEmpty() && steps.isNotEmpty()) {
                    saveRoutine(context, phrase, steps)
                    return Result(true, "Eslab qoldim, aka! '$phrase' desangiz ${steps.size} ta amalni bajaraman.")
                }
            }
            if (low.contains("ssenariy") || low.contains("rutinlar")) {
                val list = loadRoutines(context)
                return if (list.isEmpty()) {
                    Result(true, "Saqlangan ssenariylar: uxlash, kino vaqti, ish rejimi, xayrli tong.")
                } else {
                    val names = list.map { it.first }.joinToString(", ")
                    Result(true, "Siz qo'shgan ssenariylar: $names.")
                }
            }
            for ((phrase, steps) in loadRoutines(context)) {
                if (low.contains(phrase)) {
                    for (step in steps) tryExecute(context, step, depth + 1)
                    return Result(true, "Bajarildi, aka! '$phrase' ishga tushdi.")
                }
            }
        }

        // -0.5) Ekran boshqaruvi (BilolAccessibilityService orqali)
        val screenResult = tryScreenControl(low)
        if (screenResult != null) return screenResult

        // 0) Tayyor Routines (0.1 soniyada, internetsiz!)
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

        // 0.5) Budilnik
        if (low.contains("budilnik") || low.contains("будильник")) {
            val hm = Regex("(\\d{1,2})[:\\s.](\\d{2})").find(low)
                ?: Regex("\\b(\\d{1,2})\\b").find(low)
            if (hm != null) {
                val h = hm.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 7
                val min = if (hm.groupValues.size > 2) (hm.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0) else 0
                return try {
                    val intent = Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, h)
                        .putExtra(AlarmClock.EXTRA_MINUTES, min)
                        .putExtra(AlarmClock.EXTRA_MESSAGE, "Bilol budilnik")
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    Result(true, "Budilnik %02d:%02d ga qo'yildi, aka!".format(h, min))
                } catch (_: Exception) {
                    Result(true, "Budilnikni qo'yib bo'lmadi.")
                }
            }
        }

        // 0.6) Taymer
        if (low.contains("taymer") || low.contains("таймер")) {
            val num = Regex("(\\d{1,4})").find(low)?.groupValues?.get(1)?.toIntOrNull()
            if (num != null && num > 0) {
                val seconds = when {
                    low.contains("soat") || low.contains("час") -> num * 3600
                    low.contains("sekund") || low.contains("soniya") || low.contains("секунд") -> num
                    else -> num * 60
                }
                return try {
                    val intent = Intent(AlarmClock.ACTION_SET_TIMER)
                        .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                        .putExtra(AlarmClock.EXTRA_MESSAGE, "Bilol taymer")
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    val label = if (seconds >= 60 && seconds % 60 == 0) "${seconds / 60} daqiqa" else "$seconds soniya"
                    Result(true, "$label ga taymer qo'yildi, aka!")
                } catch (_: Exception) {
                    Result(true, "Taymerni ishga tushirib bo'lmadi.")
                }
            }
        }

        // 0.7) Qo'ng'iroq qilish
        if (low.contains("qo'ng'iroq") || low.contains("qongiroq") || low.contains("telefon qil") || low.contains("позвони")) {
            val phone = Regex("(\\+?\\d[\\d\\s-]{5,16}\\d)").find(low)?.groupValues?.get(1)
                ?.replace(Regex("[\\s-]"), "")
            if (!phone.isNullOrEmpty()) {
                return try {
                    val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    Result(true, "$phone raqamini terish oynasida ochyapman, aka.")
                } catch (_: Exception) {
                    Result(true, "Telefon oynasini ochib bo'lmadi.")
                }
            }
        }

        // 0.8) YouTube / musiqa qidirish
        if (low.contains("youtube dan") || low.contains("yutubdan") || low.contains("musiqa qo'y") || low.contains("musiqa qoy") || low.contains("ютубе найди")) {
            val q = low
                .replace(Regex("(youtube dan|yutubdan|musiqa qo'y|musiqa qoy|ютубе найди|topib ber|top|qidir|och)"), "")
                .trim(' ', ',', '.', '!', '?')
            if (q.isNotEmpty()) {
                return try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(q)}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    Result(true, "YouTube'dan '$q' ni qidiryapman, aka!")
                } catch (_: Exception) {
                    Result(true, "YouTube qidiruvini ochib bo'lmadi.")
                }
            }
        }

        // 1) Fonar / Chiroq (lotin, kirill va STT xatolari bilan)
        if (low.contains("chiroq") || low.contains("chirok") || low.contains("chiriq") ||
            low.contains("fonar") || low.contains("svet") ||
            low.contains("чироқ") || low.contains("чирок") || low.contains("чирик") ||
            low.contains("фонар") || low.contains("свет")
        ) {
            val turnOff = low.contains("o'chir") || low.contains("ochir") || low.contains("yop") ||
                low.contains("ўчир") || low.contains("учир") || low.contains("ёп") || low.contains("выключ")
            val turnOn = !turnOff && (low.contains("yoq") || low.contains("yo'q") || low.contains("och") ||
                low.contains("ёқ") || low.contains("ек") || low.contains("оч") ||
                low.contains("включ") || low.contains("yon"))
            if (turnOn || turnOff) {
                return if (setTorch(context, turnOn)) {
                    Result(true, if (turnOn) "Chiroq yoqildi, aka!" else "Chiroq o'chirildi, aka!")
                } else {
                    Result(true, "Chiroqni yoqib bo'lmadi — kamera ruxsatini tekshiring.")
                }
            }
        }

        // 2) Ovoz balandligi
        if (low.contains("ovoz") || low.contains("громк")) {
            val pctMatch = Regex("(\\d{1,3})").find(low)
            if (pctMatch != null) {
                val pct = pctMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: 50
                setVolumePercent(am, pct)
                return Result(true, "Ovoz $pct foizga qo'yildi!")
            }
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

        // 3) Soat / Sana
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

        // 4.5) Tizim sozlamalarini tezkor ochish
        val settingsMap = listOf(
            listOf("wifi", "wi-fi", "vayfay", "вайфай") to (Settings.ACTION_WIFI_SETTINGS to "Wi-Fi sozlamalarini ochyapman."),
            listOf("bluetooth", "blutuz", "блютуз") to (Settings.ACTION_BLUETOOTH_SETTINGS to "Bluetooth sozlamalarini ochyapman."),
            listOf("ekran sozlama", "yorug'lik", "yoruglik", "экран") to (Settings.ACTION_DISPLAY_SETTINGS to "Ekran sozlamalarini ochyapman."),
            listOf("xotira", "память") to (Settings.ACTION_INTERNAL_STORAGE_SETTINGS to "Xotira sozlamalarini ochyapman."),
            listOf("joylashuv", "gps", "lokatsiya", "геолок") to (Settings.ACTION_LOCATION_SOURCE_SETTINGS to "Joylashuv sozlamalarini ochyapman."),
        )
        for ((keys, target) in settingsMap) {
            if (keys.any { low.contains(it) }) {
                return try {
                    context.startActivity(Intent(target.first).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    Result(true, target.second)
                } catch (_: Exception) {
                    Result(true, "Bu sozlamani ochib bo'lmadi.")
                }
            }
        }

        // 5) Ilovalarni tezkor ochish
        if (low.contains("och") || low.contains("открой")) {
            val apps = listOf(
                listOf("telegram", "телеграм") to "org.telegram.messenger",
                listOf("whatsapp", "vatsap") to "com.whatsapp",
                listOf("youtube", "yutub", "ютуб") to "com.google.android.youtube",
                listOf("chrome", "brauzer", "хром") to "com.android.chrome",
                listOf("sozlama", "настройк") to "com.android.settings",
                listOf("instagram", "инстаграм") to "com.instagram.android",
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
            val appQuery = low.replace(Regex("(ni|ilova|ilovasini|ochib ber|och|открой)"), "").trim()
            if (appQuery.length >= 3) {
                val foundName = openAppByName(context, appQuery)
                if (foundName != null) {
                    return Result(true, "$foundName ilovasini ochyapman, aka!")
                }
            }
        }

        return Result(false)
    }

    private fun tryScreenControl(low: String): Result? {
        val svc = BilolAccessibilityService.instance
        val needsService = "Buni bajarish uchun Bilol Sozlamalaridan Maxsus imkoniyatlar xizmatini yoqing, aka!"

        // Navigations & system actions
        if (low == "orqaga" || low == "ortga" || low.contains("orqaga qayt") || low == "назад") {
            return if (svc != null) { svc.goBack(); Result(true, "Orqaga qaytdim.") } else Result(true, needsService)
        }
        if (low.contains("bosh ekran") || low == "uyga" || low.contains("bosh menyu") || low == "домой") {
            return if (svc != null) { svc.goHome(); Result(true, "Bosh ekranga qaytdim.") } else Result(true, needsService)
        }
        if (low.contains("oxirgi ilova") || low.contains("so'nggi ilova") || low.contains("недавние")) {
            return if (svc != null) { svc.openRecents(); Result(true, "Oxirgi ilovalarni ochdim.") } else Result(true, needsService)
        }
        if (low.contains("bildirishnoma") || low.contains("xabarlar panel") || low.contains("уведомлен")) {
            return if (svc != null) { svc.openNotifications(); Result(true, "Bildirishnomalarni ochdim.") } else Result(true, needsService)
        }
        if (low.contains("tezkor sozlama") || low.contains("parda") || low.contains("шторк")) {
            return if (svc != null) { svc.openQuickSettings(); Result(true, "Tezkor sozlamalar panelini ochdim.") } else Result(true, needsService)
        }
        if (low.contains("skrinshot") || low.contains("ekran rasmi") || low.contains("скриншот")) {
            return if (svc != null) {
                if (svc.takeScreenshot()) Result(true, "Skrinshot olindi, aka!") else Result(true, "Skrinshot olib bo'lmadi.")
            } else Result(true, needsService)
        }
        if (low.contains("ekranni qulfla") || low.contains("telefonni qulfla") || low.contains("заблокируй")) {
            return if (svc != null) {
                if (svc.lockScreen()) Result(true, "Ekran qulflandi, aka!") else Result(true, "Ekranni qulflab bo'lmadi.")
            } else Result(true, needsService)
        }
        if (low.contains("pastga sur") || low.contains("pastga aylantir") || low == "pastga" || low.contains("вниз")) {
            return if (svc != null) { svc.scroll(true); Result(true, "Pastga surdim.") } else Result(true, needsService)
        }
        if (low.contains("tepaga sur") || low.contains("yuqoriga sur") || low.contains("tepaga aylantir") || low == "tepaga" || low.contains("вверх")) {
            return if (svc != null) { svc.scroll(false); Result(true, "Tepaga surdim.") } else Result(true, needsService)
        }
        if (low.contains("ekranda nima bor") || low.contains("ekranni o'qi") || low.contains("ekranni oqi") || low.contains("прочитай экран")) {
            if (svc == null) return Result(true, needsService)
            val txt = svc.readScreenSummary()
            return Result(true, if (txt.isNotEmpty()) "Ekranda: $txt" else "Ekranda o'qiladigan matn topilmadi.")
        }

        // Ekrandagi tugmani bosish: "yuborish tugmasini bos", "ekranda qidirish bos", "нажми отправить"
        val clickMatch = Regex("(.+?)\\s+(?:tugmasini\\s+|knopkasini\\s+)?bos(?:ing|ib ber)?$").find(low)
            ?: Regex("^(?:нажми|кликни)\\s+(.+)").find(low)
        if (clickMatch != null && !low.contains("ovoz") && !low.contains("chiroq")) {
            val target = clickMatch.groupValues[1]
                .replace(Regex("^(ekranda|ekrandagi)\\s+"), "")
                .replace(Regex("\\s+(ni|tugma|tugmasi)$"), "")
                .trim()
            if (target.length >= 2) {
                if (svc == null) return Result(true, needsService)
                return if (svc.clickByText(target)) {
                    Result(true, "'$target' bosildi, aka!")
                } else {
                    Result(true, "Ekranda '$target' topilmadi.")
                }
            }
        }

        // Matn yozish: "salom deb yoz", "yoz: salom", "напиши привет"
        val typeMatch = Regex("^(.+?)\\s+deb\\s+yoz$").find(low)
            ?: Regex("^(?:yoz|напиши)[:\\s]+(.+)").find(low)
        if (typeMatch != null) {
            val msg = typeMatch.groupValues[1].trim()
            if (msg.isNotEmpty()) {
                if (svc == null) return Result(true, needsService)
                return if (svc.typeText(msg)) {
                    Result(true, "Yozib qo'ydim, aka!")
                } else {
                    Result(true, "Yozish uchun matn maydoni topilmadi.")
                }
            }
        }

        return null
    }

    private fun openAppByName(context: Context, query: String): String? {
        return try {
            val pm = context.packageManager
            val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val list = pm.queryIntentActivities(main, 0)
            val q = query.lowercase(Locale.getDefault())
            val match = list.firstOrNull { info ->
                val label = info.loadLabel(pm).toString().lowercase(Locale.getDefault())
                label.contains(q) || q.contains(label)
            } ?: return null
            val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return null
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            match.loadLabel(pm).toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun saveRoutine(context: Context, phrase: String, steps: List<String>) {
        val prefs = context.getSharedPreferences(PREF_ROUTINES, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString(KEY_ROUTINES, "[]") ?: "[]")
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("phrase") != phrase) next.put(o)
        }
        val stepsArr = JSONArray()
        steps.forEach { stepsArr.put(it) }
        next.put(JSONObject().put("phrase", phrase).put("steps", stepsArr))
        while (next.length() > 30) next.remove(0)
        prefs.edit().putString(KEY_ROUTINES, next.toString()).apply()
    }

    private fun loadRoutines(context: Context): List<Pair<String, List<String>>> {
        return try {
            val prefs = context.getSharedPreferences(PREF_ROUTINES, Context.MODE_PRIVATE)
            val arr = JSONArray(prefs.getString(KEY_ROUTINES, "[]") ?: "[]")
            val out = mutableListOf<Pair<String, List<String>>>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ph = o.optString("phrase", "")
                val sa = o.optJSONArray("steps") ?: continue
                val steps = mutableListOf<String>()
                for (j in 0 until sa.length()) steps.add(sa.optString(j, ""))
                if (ph.isNotEmpty() && steps.isNotEmpty()) out.add(ph to steps)
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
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
            val flashIds = cm.cameraIdList.filter { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            if (flashIds.isEmpty()) return false
            val preferred = flashIds.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: flashIds.first()
            cm.setTorchMode(preferred, enabled)
            true
        } catch (_: Exception) {
            false
        }
    }
}
