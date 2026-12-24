plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "io.github.pocketeditor"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.pocketeditor"
        minSdk = 26
        targetSdk = 36
        // CI passes its run number so that every build can install over the previous one.
        versionCode = providers.gradleProperty("versionCode").orElse("1").get().toInt()
        versionName = "1.0.0"
    }

    signingConfigs {
        // Not a secret: a shared debug key keeps APKs from different CI runs updatable.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { viewBinding = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.core.ktx)
    implementation(libs.recyclerview)
    implementation(libs.lifecycle.runtime)
    implementation(libs.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
