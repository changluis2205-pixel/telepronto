plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.telepronto"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.telepronto"
        minSdk = 29
        targetSdk = 34
        versionCode = 16
        versionName = "2.7.4"
        // Celulares reales; deja fuera los emuladores para que la app pese menos
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("telepronto-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

// Modelo de voz en español (Vosk, licencia Apache 2.0). Se descarga al compilar y queda dentro de la app.
val vozAssets = layout.buildDirectory.dir("voz-assets")
val descargarVoz by tasks.registering {
    val out = vozAssets.get().asFile
    val tmp = layout.buildDirectory.file("voz-es.zip").get().asFile
    outputs.dir(out)
    doLast {
        val name = "vosk-model-small-es-0.42"
        tmp.parentFile.mkdirs()
        val con = uri("https://alphacephei.com/vosk/models/$name.zip").toURL().openConnection()
        con.connectTimeout = 30_000
        con.readTimeout = 60_000
        con.getInputStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
        out.deleteRecursively()
        copy {
            from(zipTree(tmp))
            into(out)
            eachFile { path = path.replaceFirst(name, "voz-es") }
            includeEmptyDirs = false
        }
        check(File(out, "voz-es/am/final.mdl").exists()) { "El modelo de voz quedó incompleto" }
    }
}
android.sourceSets.getByName("main").assets.srcDir(vozAssets)
tasks.named("preBuild") { dependsOn(descargarVoz) }

dependencies {
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.media3:media3-transformer:1.4.1")
    implementation("androidx.media3:media3-common:1.4.1")
    implementation("androidx.media3:media3-effect:1.4.1")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    val cx = "1.4.2"
    implementation("androidx.camera:camera-core:$cx")
    implementation("androidx.camera:camera-camera2:$cx")
    implementation("androidx.camera:camera-lifecycle:$cx")
    implementation("androidx.camera:camera-video:$cx")
    implementation("androidx.camera:camera-view:$cx")
}
