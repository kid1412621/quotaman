plugins { id("com.android.library") }

android {
    namespace = "me.nanova.ai_quota.data"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig { minSdk = 26 }
}

dependencies {
    implementation(project(":domain"))
}
