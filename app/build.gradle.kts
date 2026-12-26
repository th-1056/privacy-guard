import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystorePath = System.getenv("PRIVACYGUARD_KEYSTORE_PATH")
    ?: (project.findProperty("privacyguard.keystore.path") as String?)
val customKeystore = keystorePath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
val customStorePassword = System.getenv("PRIVACYGUARD_STORE_PASSWORD")
    ?: (project.findProperty("privacyguard.store.password") as String?) ?: "android"
val customKeyAlias = System.getenv("PRIVACYGUARD_KEY_ALIAS")
    ?: (project.findProperty("privacyguard.key.alias") as String?) ?: "privacyguard"
val customKeyPassword = System.getenv("PRIVACYGUARD_KEY_PASSWORD")
    ?: (project.findProperty("privacyguard.key.password") as String?) ?: customStorePassword

android {
    namespace = "com.th1056.privacyguard"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.th1056.privacyguard"
        minSdk = 34
        targetSdk = 35
        versionCode = 100
        versionName = "1.0.0"
    }

    signingConfigs {
        if (customKeystore != null) {
            create("customRelease") {
                storeFile = customKeystore
                storePassword = customStorePassword
                keyAlias = customKeyAlias
                keyPassword = customKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (customKeystore != null) {
                signingConfigs.getByName("customRelease")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            if (customKeystore != null) {
                signingConfig = signingConfigs.getByName("customRelease")
            }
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
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    compileOnly(project(":xposed-api"))

    val composeBom = platform("androidx.compose:compose-bom:2025.04.01")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
}
