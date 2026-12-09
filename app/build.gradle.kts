plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val githubAppClientId = providers.gradleProperty("GITHUB_APP_CLIENT_ID")
    .orElse(providers.environmentVariable("GITHUB_APP_CLIENT_ID"))
    .orElse("").get().trim()
require(githubAppClientId.matches(Regex("[A-Za-z0-9_.]*"))) {
    "GITHUB_APP_CLIENT_ID must be a public GitHub App client ID."
}

android {
    namespace = "me.nanova.ai_quota"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        applicationId = "me.nanova.ai_quota"
        minSdk = 26
        targetSdk = 36
        versionCode = 5
        versionName = "0.1.4"
        buildConfigField("String", "GITHUB_APP_CLIENT_ID", "\"$githubAppClientId\"")
    }
    signingConfigs {
        val storeFilePath = System.getenv("SIGNING_STORE_FILE")
        if (!storeFilePath.isNullOrBlank()) {
            create("release") {
                storeFile = file(storeFilePath)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":domain"))
    implementation(project(":data"))
    implementation(project(":presentation"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    implementation("androidx.glance:glance-appwidget:1.2.0")
    implementation("androidx.datastore:datastore:1.3.0")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("androidx.savedstate:savedstate-compose:1.5.0")
    implementation("androidx.work:work-runtime:2.12.0")
    implementation("androidx.core:core-ktx:1.19.1")
}
