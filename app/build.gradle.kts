import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "ru.letotam.ddterm"
    compileSdk = 35

    defaultConfig {
        applicationId = "ru.letotam.ddterm"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.0.1"
    }

    // Ключ подписи вне git: ~/.config/ddterm-android/ (на Windows —
    // %APPDATA%\ddterm-android). Без него сборка подписывается отладочным
    // ключом Android: так собирает любой, кто клонировал репозиторий.
    val secrets = System.getenv("APPDATA")?.let { File(it, "ddterm-android") }
        ?: File(System.getProperty("user.home"), ".config/ddterm-android")
    val keyProps = File(secrets, "keystore.properties")
    signingConfigs {
        if (keyProps.exists()) {
            val p = Properties().apply { keyProps.inputStream().use { load(it) } }
            create("own") {
                storeFile = File(secrets, p.getProperty("storeFile"))
                storePassword = p.getProperty("storePassword")
                keyAlias = p.getProperty("keyAlias")
                keyPassword = p.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug { signingConfigs.findByName("own")?.let { signingConfig = it } }
        release {
            signingConfigs.findByName("own")?.let { signingConfig = it }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources.excludes += setOf(
            "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
        )
    }
    buildFeatures { compose = true; buildConfig = true }
}

// Gradle работает на чём угодно (на станции — GraalVM 21), а javac и jlink
// берутся из тулчейна 17: jlink из GraalVM добавляет в образ модуль JVMCI и
// падает на android.jar (JdkImageTransform).
kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":term"))
    // SSH: sshj (Apache 2.0) + BouncyCastle (MIT) — чистый Java, без JNI.
    implementation("com.hierynomus:sshj:0.50.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.87")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    testImplementation("junit:junit:4.13.2")
}
