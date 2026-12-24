buildscript {
    // AGP 9.5 brings Kotlin 2.2, and a compiler reads libraries made with its own version or the next one:
    // Kdrant is made with 2.4. An application that already sets a newer Kotlin needs nothing here.
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}") }
}

plugins {
    id("com.android.application") version "9.5.3"
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.kdrant.example.android"
    // What OkHttp asks for, and the build stops below it. It says nothing about the devices, which minSdk does.
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.kdrant.example.android"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1"
    }

    // Kdrant is compiled for Java 17 and its reified functions are inlined into the caller, which the
    // compiler refuses to do for an older target. AGP's own default is 11.
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            // R8 in full mode, which is what a release build gets by default, and no rules of this
            // application's own: whatever Kdrant needs kept has to come with Kdrant.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // The debug key, because an unsigned application cannot be installed anywhere.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

dependencies {
    // The coordinate of the README, not the `-jvm` one: Gradle has to find the right variant by itself.
    implementation("io.github.nacode-studios:kdrant-transport-rest:+")
}
