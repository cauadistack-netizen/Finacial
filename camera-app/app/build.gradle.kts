plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.aurora.cam"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.aurora.cam.nova"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.1"
        ndk { abiFilters += listOf("arm64-v8a") }   // Poco M8 é arm64; mantém o APK menor
    }

    androidResources { noCompress += listOf("task") }

    // Edição independente: release não assinada no CI público; assinar privadamente após o build.
    buildTypes {
        release {
            isMinifyEnabled = false
            // Chave nova da edição Nova é mantida fora do GitHub.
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

