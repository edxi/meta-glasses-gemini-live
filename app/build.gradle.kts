import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

val mwdatAppId = localProps.getProperty("mwdat.application.id", "0")
val mwdatClientToken = localProps.getProperty("mwdat.client.token", "0")
val defaultGeminiApiKey = localProps.getProperty("gemini.api.key", "")

android {
    namespace = "com.metagemini.live"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.metagemini.live"
        minSdk = 29 // Android 10+ required by Meta Wearables DAT SDK
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // String resources keep Developer Mode "0" from being coerced to Integer in the manifest.
        resValue("string", "mwdat_application_id", mwdatAppId)
        resValue("string", "mwdat_client_token", mwdatClientToken)

        buildConfigField("String", "DEFAULT_GEMINI_API_KEY", "\"$defaultGeminiApiKey\"")
        buildConfigField("int", "DEFAULT_USB_STREAM_PORT", "18554")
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

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)

    // Meta Wearables Device Access Toolkit (DAT) for non-display Meta AI glasses
    implementation(libs.mwdat.core)
    implementation(libs.mwdat.camera)
    implementation(libs.mwdat.mockdevice)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
