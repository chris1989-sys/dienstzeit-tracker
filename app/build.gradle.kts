import java.util.Properties

plugins {
    id("com.android.application")
    id("com.google.devtools.ksp")
    id("com.google.gms.google-services")
}

// Versionsnummer steht in version.properties (wird von release.ps1 hochgezählt).
val versionProps = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}

// Signatur: Schlüssel und Passwörter liegen bewusst AUSSERHALB des Projektordners,
// damit sie nie versehentlich im Git-Repository landen können.
val keystorePropsFile = file(
    providers.gradleProperty("dienstzeit.keystoreProps").orNull
        ?: providers.environmentVariable("DIENSTZEIT_KEYSTORE_PROPS").orNull
        ?: "${System.getProperty("user.home")}/keystores/dienstzeit-tracker/keystore.properties"
)
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) keystorePropsFile.inputStream().use { load(it) }
}

android {
    namespace = "io.github.chris1989sys.dienstzeittracker"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.chris1989sys.dienstzeittracker"
        minSdk = 26
        targetSdk = 36
        versionCode = versionProps.getProperty("versionCode").trim().toInt()
        versionName = versionProps.getProperty("versionName").trim()

        // Repository, in dem der In-App-Update-Check nach neuen Versionen sucht.
        buildConfigField("String", "GITHUB_REPO", "\"chris1989-sys/dienstzeit-tracker\"")
    }

    signingConfigs {
        if (keystorePropsFile.isFile) {
            create("release") {
                storeFile = keystorePropsFile.parentFile.resolve(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Ohne Schlüssel entsteht nur eine unsignierte APK – release.ps1 bricht dann ab.
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        // Die App wird nicht über den Play Store verteilt; dieser Hinweis betrifft nur Play-Richtlinien.
        disable += "BatteryLife"
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.13.0")
    implementation("androidx.activity:activity-ktx:1.12.4")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    implementation("androidx.room:room-runtime:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")

    // Freunde im Dienst: Anmeldung, Datenbank und Push ueber Firebase (nur nach Anmeldung aktiv).
    implementation(platform("com.google.firebase:firebase-bom:34.19.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-database")
    implementation("com.google.firebase:firebase-messaging")
    implementation("com.google.firebase:firebase-installations")
    // Google-Anmeldung nur mit dem Umfang "openid". Bewusst bei dieser Version bleiben: Sie
    // enthaelt noch die aeltere Schnittstelle "GoogleSignIn" - die einzige, die dafuer ein
    // ID-Token liefert (siehe GoogleLogin.kt). Vor einem Wechsel pruefen, ob es sie noch gibt.
    implementation("com.google.android.gms:play-services-auth:21.6.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    implementation("androidx.work:work-runtime-ktx:2.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
