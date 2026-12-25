plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.dictee.selfhosted"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dictee.selfhosted"
        minSdk = 28          // Android 9 (requis pour les overlays stables)
        targetSdk = 34       // Android 14
        // Version auto-incrementee (minutes depuis epoch) : garantit que chaque build
        // a un versionCode plus grand que le precedent, pour que l installation se fasse
        // comme une mise a jour propre (sans le dialogue Vivo qui force une reinstallation).
        versionCode = (System.currentTimeMillis() / 60000).toInt()
        versionName = "1.0.$versionCode"

        // arm64-v8a uniquement : tous les telephones Android recents (dont le Vivo X Fold 5)
        // sont sur cette architecture. Sans ce filtre, l APK embarque aussi armeabi-v7a/x86/
        // x86_64 pour rien (~140Mo au lieu de ~35Mo), trop gros pour l envoi via Telegram (limite 50Mo).
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    // Reconnaissance vocale locale : NVIDIA Parakeet TDT v3 via sherpa-onnx (k2-fsa).
    // AAR officielle pre-compilee (github.com/k2-fsa/sherpa-onnx/releases), toutes ABI incluses.
    implementation(files("libs/sherpa-onnx-1.13.5.aar"))
    // Necessaire pour importFromFolder() (selection d un dossier modele via SAF).
    implementation("androidx.documentfile:documentfile:1.0.1")

    // AndroidX de base
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.activity:activity-ktx:1.8.2")

    // Cycle de vie + coroutines
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Préférences persistantes (DataStore)
    implementation("androidx.datastore:datastore-preferences:1.1.0")

    // Chiffrement de la clé API (Android Keystore + EncryptedSharedPreferences)
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // Client HTTP (multipart)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // NB : org.json est fourni nativement par la plateforme Android, pas besoin de dépendance.
}
