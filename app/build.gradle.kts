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
val configuredAntigravityClientId = providers.gradleProperty("ANTIGRAVITY_OAUTH_CLIENT_ID")
    .orElse(providers.environmentVariable("ANTIGRAVITY_OAUTH_CLIENT_ID"))
    .orElse("").get().trim()
val configuredAntigravityClientSecret = providers.gradleProperty("ANTIGRAVITY_OAUTH_CLIENT_SECRET")
    .orElse(providers.environmentVariable("ANTIGRAVITY_OAUTH_CLIENT_SECRET"))
    .orElse("").get().trim()
require(configuredAntigravityClientId.isEmpty() == configuredAntigravityClientSecret.isEmpty()) {
    "Set both ANTIGRAVITY_OAUTH_CLIENT_ID and ANTIGRAVITY_OAUTH_CLIENT_SECRET, or leave both empty."
}
// Public Antigravity CLI client. A local Gradle or environment override replaces it.
val antigravityClientId = configuredAntigravityClientId.ifEmpty {
    "1071006060591-tmhssin2h21lcre235vtolojh4g403ep.apps.googleusercontent.com"
}
val antigravityClientSecret = configuredAntigravityClientSecret.ifEmpty {
    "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"
}
require(antigravityClientId.isEmpty() || antigravityClientId.matches(Regex("[0-9]+-[A-Za-z0-9_-]+\\.apps\\.googleusercontent\\.com"))) {
    "ANTIGRAVITY_OAUTH_CLIENT_ID must be a Google OAuth client id."
}
require(antigravityClientSecret.isEmpty() || antigravityClientSecret.matches(Regex("GOCSPX-[A-Za-z0-9_-]{16,64}"))) {
    "ANTIGRAVITY_OAUTH_CLIENT_SECRET must be a Google OAuth client secret."
}

android {
    namespace = "me.nanova.quotaman"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        applicationId = "me.nanova.quotaman"
        minSdk = 26
        targetSdk = 36
        versionCode = 25
        versionName = "0.2.12"
        if (providers.gradleProperty("liveGrokTest").isPresent) {
            testInstrumentationRunner = "me.nanova.quotaman.GrokLiveTest"
        }
        buildConfigField("String", "GITHUB_APP_CLIENT_ID", "\"$githubAppClientId\"")
        buildConfigField("String", "ANTIGRAVITY_OAUTH_CLIENT_ID", "\"$antigravityClientId\"")
        buildConfigField("String", "ANTIGRAVITY_OAUTH_CLIENT_SECRET", "\"$antigravityClientSecret\"")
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
    implementation(project(":ui"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    implementation("androidx.glance:glance-appwidget:1.2.0")
    implementation("androidx.datastore:datastore:1.3.0")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("androidx.savedstate:savedstate-compose:1.5.0")
    implementation("androidx.work:work-runtime:2.12.0")
    implementation("androidx.core:core-ktx:1.19.1")
}
