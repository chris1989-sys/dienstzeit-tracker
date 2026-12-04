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

// Freunde im Dienst: Anmelde-Zugang ("OAuth-Client") des Firebase-Projekts fuer die Google-Anmeldung
// ueber den Browser. Eine oeffentliche Kennung, kein Geheimnis - ein Geheimnis gibt es bei diesem
// Zugang nicht. Im Projekt ist er als Client vom Typ "iOS" angelegt: der Typ, der den Ruecksprung
// in eine App ueber ein eigenes Adress-Schema erlaubt (Einzelheiten in docs/FREUNDE-BACKEND.md).
val googleLoginClientId = "163544678720-p04p3ba002d7u260qi7tkjnskeph3k0i.apps.googleusercontent.com"
val googleLoginScheme = "com.googleusercontent.apps." + googleLoginClientId.removeSuffix(".apps.googleusercontent.com")

/**
 * „Was ist neu?“: die Punkte zur Version [version] aus NEUES.md (Zeilen „- …“ unter „## <Version>“).
 * Punkte mit „[Web]“ gelten nur für die Web-App und fallen hier weg, „[App]“ wird entfernt.
 */
fun whatsNew(version: String): String {
    val lines = rootProject.file("NEUES.md").readLines(Charsets.UTF_8)
    val start = lines.indexOfFirst { it.trim() == "## $version" }
    if (start < 0) return ""
    return lines.drop(start + 1).takeWhile { !it.startsWith("## ") }
        .map { it.trim() }
        .filter { it.startsWith("- ") && !it.startsWith("- [Web] ") }
        .joinToString("\n") { it.removePrefix("- ").removePrefix("[App] ") }
}

/** Text als Java-Zeichenkette für BuildConfig; Sonderzeichen als \uXXXX (unabhängig von der Kodierung). */
fun javaString(text: String): String = buildString {
    append('"')
    for (c in text) when {
        c == '\\' -> append("\\\\")
        c == '"' -> append("\\\"")
        c == '\n' -> append("\\n")
        c.code < 32 || c.code > 126 -> append("\\u%04x".format(c.code))
        else -> append(c)
    }
    append('"')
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

        // „Was ist neu?“ neben der Versionsnummer (aus NEUES.md im Projektordner).
        buildConfigField("String", "WHATS_NEW", javaString(whatsNew(versionProps.getProperty("versionName").trim())))

        // Repository, in dem der In-App-Update-Check nach neuen Versionen sucht.
        buildConfigField("String", "GITHUB_REPO", "\"chris1989-sys/dienstzeit-tracker\"")

        buildConfigField("String", "GOOGLE_LOGIN_CLIENT_ID", "\"$googleLoginClientId\"")
        buildConfigField("String", "GOOGLE_LOGIN_SCHEME", "\"$googleLoginScheme\"")
        manifestPlaceholders["googleLoginScheme"] = googleLoginScheme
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
    // Google-Anmeldung ueber den Browser (Reiter ueber der App). Bewusst NICHT ueber Googles
    // Anmelde-Bibliothek fuer Android: Deren Tokens enthalten auch bei "openid" allein die Adresse
    // des Profilbilds (siehe GoogleLogin.kt).
    implementation("androidx.browser:browser:1.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    implementation("androidx.work:work-runtime-ktx:2.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
