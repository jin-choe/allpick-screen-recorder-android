plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "org.allpick.screenrecorder"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.allpick.screenrecorder"
        minSdk = 24
        targetSdk = 36
        versionCode = 10
        versionName = "1.3.0"

        // Google official AdMob test IDs by default (real IDs injected via CI secrets).
        val admobAppId = System.getenv("ADMOB_APP_ID")?.trim().takeUnless { it.isNullOrEmpty() }
            ?: "ca-app-pub-3940256099942544~3347511713"
        val admobBannerId = System.getenv("ADMOB_BANNER_ID")?.trim().takeUnless { it.isNullOrEmpty() }
            ?: "ca-app-pub-3940256099942544/6300978111"
        val admobInterstitialId = System.getenv("ADMOB_INTERSTITIAL_ID")?.trim().takeUnless { it.isNullOrEmpty() }
            ?: "ca-app-pub-3940256099942544/1033173712"

        require(admobAppId.startsWith("ca-app-pub-")) {
            "Invalid ADMOB_APP_ID ('$admobAppId'). Must start with ca-app-pub-."
        }
        require(admobBannerId.startsWith("ca-app-pub-")) {
            "Invalid ADMOB_BANNER_ID ('$admobBannerId'). Must start with ca-app-pub-."
        }
        require(admobInterstitialId.startsWith("ca-app-pub-")) {
            "Invalid ADMOB_INTERSTITIAL_ID ('$admobInterstitialId'). Must start with ca-app-pub-."
        }

        manifestPlaceholders["ADMOB_APP_ID"] = admobAppId
        buildConfigField("String", "ADMOB_BANNER_ID", "\"$admobBannerId\"")
        buildConfigField("String", "ADMOB_INTERSTITIAL_ID", "\"$admobInterstitialId\"")
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("RELEASE_KEYSTORE_PATH")
            if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("RELEASE_STORE_PASSWORD") ?: ""
                keyAlias = System.getenv("RELEASE_KEY_ALIAS") ?: ""
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD") ?: ""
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
            val ksPath = System.getenv("RELEASE_KEYSTORE_PATH")
            if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            isMinifyEnabled = false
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
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.android.gms:play-services-ads:24.1.0")
    implementation("com.android.billingclient:billing-ktx:7.1.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
