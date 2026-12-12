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
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
