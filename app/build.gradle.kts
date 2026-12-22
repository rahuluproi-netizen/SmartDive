plugins { id("com.android.application") }

// Smart Dive (public): no secrets are baked into the APK. Each user pastes
// their own free Gemini API key during setup; it is stored
// Keystore-encrypted on their phone and sent only to Google.
android {
    namespace = "inc.fun.joyride"
    compileSdk = 37
    dependenciesInfo { includeInApk = false }
    defaultConfig {
        applicationId = "inc.fun.smartdive.app"
        minSdk = 33
        targetSdk = 37
        versionCode = 24
        versionName = "0.10.1-public"
    }
    buildFeatures { buildConfig = true }
    sourceSets.named("main") {
        java.directories.add("../kernel/service/src")
        kotlin.directories.add("../kernel/service/src")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug { }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
