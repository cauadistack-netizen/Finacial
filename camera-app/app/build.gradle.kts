import java.security.KeyStore
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.aurora.cam"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.aurora.cam"
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.1"
        ndk { abiFilters += listOf("arm64-v8a") }   // Poco M8 é arm64; mantém o APK menor
    }

    androidResources { noCompress += listOf("task") }

    // O APK anterior usa certificado debug específico. Nunca gerar outra chave para atualização.
    val originalStore = providers.environmentVariable("AURORA_KEYSTORE_PATH").orNull
    val originalPassword = providers.environmentVariable("AURORA_KEYSTORE_PASSWORD").orNull
    val originalAlias = providers.environmentVariable("AURORA_KEY_ALIAS").orNull
    val originalKeyPassword = providers.environmentVariable("AURORA_KEY_PASSWORD").orNull
    val originalSigner = if (listOf(originalStore, originalPassword, originalAlias, originalKeyPassword).all { !it.isNullOrBlank() }) {
        val keyStore = KeyStore.getInstance(file(originalStore!!), originalPassword!!.toCharArray())
        val certificate = requireNotNull(keyStore.getCertificate(originalAlias)) { "Alias da chave Aurora não encontrado" }
        val digest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        require(digest == "89aa74c8fdb5ed016a9278ea54fa78bc0389f26452d17f7344ce6185ea32908b") {
            "A assinatura não corresponde ao Aurora Cam 1.0.0 enviado. Nenhum APK de atualização será gerado."
        }
        signingConfigs.create("originalAurora") {
            storeFile = file(originalStore!!)
            storePassword = originalPassword
            keyAlias = originalAlias
            keyPassword = originalKeyPassword
        }
    } else null

    buildTypes {
        release {
            isMinifyEnabled = false
            // Sem a chave original, o artefato release fica sem assinatura e não é uma atualização instalável.
            signingConfig = originalSigner
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("aurora.beauty", System.getProperty("aurora.beauty") ?: "")
            it.systemProperty("aurora.live", System.getProperty("aurora.live") ?: "")
            it.systemProperty("aurora.art", System.getProperty("aurora.art") ?: "")
            it.systemProperty("aurora.backlit", System.getProperty("aurora.backlit") ?: "")
            System.getProperty("robolectric.dependency.repo.url")?.let { url -> it.systemProperty("robolectric.dependency.repo.url", url) }
        }
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.mediapipe:tasks-vision:1.2.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}

