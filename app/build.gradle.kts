import java.io.File
import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Prefer CI environment variables; Gradle properties remain supported for local builds.
val workerUrl = providers.environmentVariable("WORKER_URL")
    .orElse(providers.gradleProperty("WORKER_URL"))
    .orElse("")
    .get()
val appToken = providers.environmentVariable("APP_TOKEN")
    .orElse(providers.gradleProperty("APP_TOKEN"))
    .orElse("")
    .get()

// GitHub Actions run numbers increase automatically for each workflow run.
// Local builds default to versionCode 1.
val ciBuildNumber = providers.environmentVariable("GITHUB_RUN_NUMBER")
    .orElse("1")
    .get()
    .toIntOrNull()
    ?.coerceAtLeast(1) ?: 1

// Decode the permanent signing key into the runner's temporary directory.
// The keystore itself is never committed to the repository or included in artifacts.
val keystoreBase64 = providers.environmentVariable("ANDROID_KEYSTORE_BASE64").orNull
val keystorePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
val keyAliasValue = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
val keyPasswordValue = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull

val releaseKeystoreFile: File? =
    if (
        !keystoreBase64.isNullOrBlank() &&
        !keystorePassword.isNullOrBlank() &&
        !keyAliasValue.isNullOrBlank() &&
        !keyPasswordValue.isNullOrBlank()
    ) {
        File(
            System.getProperty("java.io.tmpdir"),
            "rajasekar-ai-release-${System.getenv("GITHUB_RUN_ID") ?: "local"}.jks"
        ).apply {
            parentFile?.mkdirs()
            writeBytes(Base64.getDecoder().decode(keystoreBase64))
        }
    } else {
        null
    }

android {
    namespace = "com.rajasekar.bestie"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rajasekar.bestie"
        minSdk = 26
        targetSdk = 35
        versionCode = ciBuildNumber
        versionName = "1.0.$ciBuildNumber"
        buildConfigField(
            "String",
            "WORKER_URL",
            "\"${workerUrl.replace("\\", "\\\\").replace("\"", "\\\"")}\""
        )
        buildConfigField(
            "String",
            "APP_TOKEN",
            "\"${appToken.replace("\\", "\\\\").replace("\"", "\\\"")}\""
        )
    }

    signingConfigs {
        if (releaseKeystoreFile != null) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = keystorePassword
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        getByName("debug") {
            // Debug builds remain available for local development.
        }
        getByName("release") {
            isMinifyEnabled = false
            // The CI workflow validates all four signing secrets before this task runs.
            if (releaseKeystoreFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
implementation("com.tom-roush:pdfbox-android:2.0.27.0")
}

