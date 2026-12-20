import java.util.Properties

plugins {
    id("com.android.application")
}

val argoKeyProps = Properties().apply {
    val candidates = listOf(
        rootProject.file("keystore.properties"),
        file("${System.getProperty("user.home")}/.android/argo-keystore.properties")
    )
    val propsFile = candidates.firstOrNull { it.exists() }
    if (propsFile != null) {
        propsFile.inputStream().use { load(it) }
    }
}
val ksPath = System.getenv("ARGO_KEYSTORE_PATH") ?: argoKeyProps.getProperty("storeFile")
val ksPass = System.getenv("ARGO_KEYSTORE_PASS") ?: argoKeyProps.getProperty("storePassword")
val ksAlias = System.getenv("ARGO_KEY_ALIAS") ?: argoKeyProps.getProperty("keyAlias")
val kPass = System.getenv("ARGO_KEY_PASS") ?: argoKeyProps.getProperty("keyPassword")
val hasReleaseSigning = !ksPath.isNullOrBlank() && file(ksPath).exists() &&
    !ksPass.isNullOrBlank() && !ksAlias.isNullOrBlank() && !kPass.isNullOrBlank()

android {
    namespace = "com.fleet.controller"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.fleet.controller"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "4.0.0"
    }

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(ksPath!!)
                storePassword = ksPass
                keyAlias = ksAlias
                keyPassword = kPass
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation(files("libs/argo-tsnet.aar"))
}
