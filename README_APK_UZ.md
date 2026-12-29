# Bilol AI — Android APK (Blok holatida ovozli chaqirish bilan)

Bu loyiha mavjud **`https://bilol-agent.onrender.com`** veb saytingizni WebView orqali ochadi va **telefon blokda turganda ham `"Bilol"` / `"Bilo"` deb chaqirganingizda** javob beradigan native Android fon xizmatini (`BilolWakeService`) qo'shadi.

## 1. APK yig'ish (Android Studio — 2 daqiqa)
1. **Android Studio** dasturini oching → **Open** → shu `Bilol_Android_APK` papkasini tanlang.
2. Gradle sinxronizatsiyasi tugagach: **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
3. Tayyor APK `app/build/outputs/apk/debug/app-debug.apk` ichida paydo bo'ladi. Uni telefoningizga tashlab o'rnating.

## 2. Telefonda sozlash (blok holatida to'xtamasligi uchun)
1. Ilovani oching → tepa o'ngdagi **`🔑 Sozlamalar`** tugmasini bosing:
   - **Server URL:** `https://bilol-agent.onrender.com`
   - **Admin PIN:** Render'dagi `OWNER_WEB_PIN` parolingiz
   - **Server kaliti:** Render'dagi `BILOL_VOICE_SECRET` qiymati
2. Tepa chapdagi **`🎙 Fon tinglash`** tugmasini yoqing → **Mikrofon** va **Bildirishnoma** ruxsatlarini bering.
3. Telefon sozlamalarida:
   - **Ilovalar → Bilol AI → Batareya → Cheklanmagan (Unrestricted)**.
   - Xiaomi/Redmi/POCO/Samsung bo'lsa: **Avto-ishga tushish (Autostart)** ni yoqib qo'ying.

## 3. Foydalanish
- Ekran blokda bo'lsa ham **"Bilol"** yoki **"Bilol, meni eshityapsanmi?"** deng:
  - Bilol *"Eshityapman, aka! Nima xizmat?"* deb javob beradi va keyingi savolingizni kutadi.
- Yoki to'g'ridan-to'g'ri **"Bilol, bugun ob-havo qanday?"** deb so'rasangiz, serverdan MP3 ovozli javobni darhol karnayda o'qiydi.
