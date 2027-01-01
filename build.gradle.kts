plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "uz.bilol.assistant"
    compileSdk = 34

    defaultConfig {
        applicationId = "uz.bilol.assistant"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
                  - name: Arrange Android folder structure
        run: |
          mkdir -p app/src/main/java/uz/bilol/assistant
          mkdir -p app/src/main/res/layout
          mkdir -p app/src/main/res/values
          mkdir -p app/src/main/res/xml
          [ -f AndroidManifest.xml ] && mv -f AndroidManifest.xml app/src/main/
          [ -f proguard-rules.pro ] && mv -f proguard-rules.pro app/
          for f in *.kt; do [ -f "$f" ] && mv -f "$f" app/src/main/java/uz/bilol/assistant/; done
          [ -f activity_main.xml ] && mv -f activity_main.xml app/src/main/res/layout/
          [ -f strings.xml ] && mv -f strings.xml app/src/main/res/values/
          [ -f themes.xml ] && mv -f themes.xml app/src/main/res/values/
          [ -f accessibility_service_config.xml ] && mv -f accessibility_service_config.xml app/src/main/res/xml/

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
