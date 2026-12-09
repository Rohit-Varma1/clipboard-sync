plugins { id("com.android.application") }
android {
 namespace = "com.rohitvarma.clipboard"
 compileSdk = 37
 defaultConfig { applicationId = "com.rohitvarma.clipboard"; minSdk = 31; targetSdk = 37; versionCode = 55; versionName = "0.5.47-dev"; testInstrumentationRunner = "com.rohitvarma.clipboard.StoreInstrumentation" }
 buildFeatures { aidl = true; buildConfig = true }
 // The published build keeps the "debug" name, signing key and APK path but is not debuggable, so Android compiles
 // it fully instead of keeping it JIT-only for a debugger (Rohit's rule, 2026-12-03: release builds on his devices,
 // compiled). For a debugger or `run-as`, build with -Pdebuggable on an emulator.
 buildTypes { getByName("debug") { isDebuggable = providers.gradleProperty("debuggable").isPresent } }
 defaultConfig { buildConfigField("String", "SYNC_RELAY_URL", "\"${providers.gradleProperty("syncRelayUrl").getOrElse("https://rohit-clipboard-sync.your-subdomain.workers.dev")}\"") }
 defaultConfig { buildConfigField("String", "UPDATE_MANIFEST_URL", "\"${providers.gradleProperty("updateManifestUrl").getOrElse("https://rohit-downloads.pages.dev/clipboard-latest.json")}\"") }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
 implementation("dev.rikka.shizuku:api:13.1.5")
 implementation("dev.rikka.shizuku:provider:13.1.5")
 implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
 implementation("androidx.core:core:1.13.1")
 implementation("com.squareup.okhttp3:okhttp:4.12.0")
 implementation("com.google.zxing:core:3.5.3")
 testImplementation("junit:junit:4.13.2")
 testImplementation("org.json:json:20240303")
}
