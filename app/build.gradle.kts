import java.security.MessageDigest
import java.util.Base64
import java.util.Properties

plugins {
  id("com.android.application")
  id("org.jetbrains.kotlin.android")
  id("com.google.dagger.hilt.android")
  id("com.google.devtools.ksp")
  id("org.jetbrains.kotlin.plugin.compose")
  kotlin("plugin.serialization")
  id("com.google.gms.google-services")
  id("com.google.firebase.crashlytics")
  id("com.google.firebase.firebase-perf")
  id("org.jlleitschuh.gradle.ktlint")
  id("io.gitlab.arturbosch.detekt")
}

detekt {
  buildUponDefaultConfig = true
  allRules = false
  config.setFrom(files("$rootDir/config/detekt/detekt.yml"))

  val excludePatterns = listOf(
    "**/git/shin/animevsub/data/remote/api_example/**",
    "**/uniffi/**"
  )

  val sourceRoot = file("app/src/main/java")

  input = files(
    fileTree(sourceRoot) {
      exclude(excludePatterns)
    }
  )
}

ktlint {
  // Generated uniffi bindings are not hand-written code.
  filter {
    exclude("**/uniffi/**", "**/rustcore/**")
  }
}

tasks.register("lintFast") {
  dependsOn("lintDebug")

  doFirst {
    // disable KSP
    tasks.matching { it.name.startsWith("ksp") }.configureEach { enabled = false }
    // disable Kotlin compile
    tasks.matching { it.name.contains("compile", ignoreCase = true) }.configureEach { enabled = false }
    // disable detekt, ktlint
    tasks.matching { it.name.startsWith("detekt") }.configureEach { enabled = false }
    tasks.matching { it.name.startsWith("ktlint") }.configureEach { enabled = false }
  }
}

android {
  namespace = "git.shin.animevsub"
  compileSdk = 36
  // Required for the Rust WARP library (16 KB page size, targetSdk 36).
  ndkVersion = "28.2.13676358"

  val localProperties = Properties()
  val localPropertiesFile = rootProject.file("local.properties")
  if (localPropertiesFile.exists()) {
    localProperties.load(localPropertiesFile.inputStream())
  }

  fun sha256(input: String): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
    return bytes.joinToString("") { "%02x".format(it) }
  }

  val devPassword = localProperties.getProperty("PASSWORD_UNLOCK_DEVELOPER").toString()
  val hashedDevPassword = sha256(devPassword)

  // AdMob ids: environment (GitHub secrets in CI) wins over build-type defaults.
  val envAdmobAppId = System.getenv("ADMOB_APP_ID")?.takeIf { it.isNotBlank() }
  // avs-core unlock secret: env (CI) wins, then local.properties, then the
  // public dev fallback (must match avs-core build.rs fallback). Stored in
  // BuildConfig as two XOR-0x5A shares (even/odd bytes), never plaintext.
  val avsCoreSecret = System.getenv("AVS_CORE_SECRET")?.takeIf { it.isNotBlank() }
    ?: localProperties.getProperty("AVS_CORE_SECRET")?.takeIf { it.isNotBlank() }
    ?: "avs-core-dev-only-secret-change-me"
  val avsSecretBytes = avsCoreSecret.toByteArray(Charsets.UTF_8)
  val avsSecretEven = avsSecretBytes.filterIndexed { i, _ -> i % 2 == 0 }
    .map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
  val avsSecretOdd = avsSecretBytes.filterIndexed { i, _ -> i % 2 == 1 }
    .map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
  val envAdmobAppOpenUnitId = System.getenv("ADMOB_APP_OPEN_UNIT_ID")?.takeIf { it.isNotBlank() }
  val envAdmobBannerUnitId = System.getenv("ADMOB_BANNER_UNIT_ID")?.takeIf { it.isNotBlank() }

  defaultConfig {
    applicationId = "git.shin.animevsub"
    minSdk = 26
    targetSdk = 36
    versionCode = project.property("versionCode").toString().toInt()
    versionName = project.property("versionName").toString()

    buildConfigField(
      "String",
      "SUPABASE_URL",
      "\"${localProperties.getProperty("SUPABASE_URL") ?: ""}\""
    )
    buildConfigField(
      "String",
      "SUPABASE_KEY",
      "\"${localProperties.getProperty("SUPABASE_KEY") ?: ""}\""
    )
    buildConfigField(
      "String",
      "DEV_PWD_HASH",
      "\"$hashedDevPassword\""
    )
    buildConfigField(
      "String",
      "RELEASE_CERT_SHA256",
      "\"${localProperties.getProperty("RELEASE_CERT_SHA256") ?: ""}\""
    )
    // AdMob: Google test ids in debug; production ids override in release.
    buildConfigField(
      "String",
      "ADMOB_APP_OPEN_UNIT_ID",
      "\"${envAdmobAppOpenUnitId ?: "ca-app-pub-3940256099942544/9257394042"}\""
    )
    buildConfigField(
      "String",
      "ADMOB_BANNER_UNIT_ID",
      "\"${envAdmobBannerUnitId ?: "ca-app-pub-3940256099942544/6300978111"}\""
    )
    manifestPlaceholders["admobAppId"] = envAdmobAppId ?: "ca-app-pub-3940256099942544~3347511713"
    buildConfigField(
      "String",
      "AVS_SECRET_EVEN_B64",
      "\"${Base64.getEncoder().encodeToString(avsSecretEven)}\""
    )
    buildConfigField(
      "String",
      "AVS_SECRET_ODD_B64",
      "\"${Base64.getEncoder().encodeToString(avsSecretOdd)}\""
    )

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    vectorDrawables {
      useSupportLibrary = true
    }
    ndk {
      // Keep the APK in sync with the ABIs built by `make warp-native`
      // (and drop the JNA x86 binaries we have no WARP library for).
      abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
    }
  }

  buildTypes {
    debug {
      applicationIdSuffix = ".dev"
      versionNameSuffix = "-dev"
    }
    release {
      buildConfigField(
        "String",
        "ADMOB_APP_OPEN_UNIT_ID",
        "\"${envAdmobAppOpenUnitId ?: "ca-app-pub-3134274669927075/8079215852"}\""
      )
      buildConfigField(
        "String",
        "ADMOB_BANNER_UNIT_ID",
        "\"${envAdmobBannerUnitId ?: "ca-app-pub-3134274669927075/4426381071"}\""
      )
      manifestPlaceholders["admobAppId"] =
        envAdmobAppId ?: "ca-app-pub-3134274669927075~4578954547"
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro"
      )
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }
  kotlinOptions {
    jvmTarget = "21"
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
      excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
      excludes += "/META-INF/DEPENDENCIES"
    }
  }
}

dependencies {
  // Compose BOM
  val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
  implementation(composeBom)

  // Compose
  implementation("androidx.compose.ui:ui")
  implementation("androidx.compose.ui:ui-graphics")
  implementation("androidx.compose.ui:ui-tooling-preview")
  implementation("androidx.compose.material3:material3")
  implementation("androidx.compose.material3:material3-window-size-class")
  implementation("androidx.compose.material3.adaptive:adaptive:1.2.0")
  implementation("androidx.compose.material3.adaptive:adaptive-layout:1.2.0")
  implementation("androidx.compose.material3.adaptive:adaptive-navigation:1.2.0")
  implementation("androidx.compose.material:material-icons-extended")
  implementation("androidx.compose.foundation:foundation")

  // Activity & Lifecycle
  implementation("androidx.activity:activity-compose:1.10.1")
  implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
  implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

  // Navigation
  implementation("androidx.navigation:navigation-compose:2.8.8")

  // Hilt
  implementation("com.google.dagger:hilt-android:2.54")
  ksp("com.google.dagger:hilt-android-compiler:2.54")
  implementation("androidx.hilt:hilt-navigation-compose:1.2.0")
  implementation("androidx.hilt:hilt-work:1.3.0")
  ksp("androidx.hilt:hilt-compiler:1.3.0")

  // WorkManager
  implementation("androidx.work:work-runtime-ktx:2.11.2")

  // Network
  implementation("com.squareup.okhttp3:okhttp:5.3.2")
  implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:5.3.2")
  implementation("com.squareup.okhttp3:okhttp-urlconnection:5.3.2")

  // Cloudflare WARP native library (uniffi bindings need JNA)
  implementation("net.java.dev.jna:jna:5.17.0@aar")

  // HTML Parsing (replaces cheerio)
  implementation("org.jsoup:jsoup:1.22.1")

  // Fix R8 missing classes
  implementation("com.google.re2j:re2j:1.7")
  implementation("org.slf4j:slf4j-nop:2.0.13")

  // Image Loading
  implementation("io.coil-kt:coil-compose:2.7.0")
  implementation("io.coil-kt:coil-gif:2.7.0")

  // DataStore
  implementation("androidx.datastore:datastore-preferences:1.2.1")

  // Room (local history + detail cache)
  implementation("androidx.room:room-runtime:2.7.0")
  implementation("androidx.room:room-ktx:2.7.0")
  ksp("androidx.room:room-compiler:2.7.0")

  // Media3 ExoPlayer
  implementation("androidx.media3:media3-exoplayer:1.10.0")
  implementation("androidx.media3:media3-exoplayer-hls:1.10.0")
  implementation("androidx.media3:media3-datasource-okhttp:1.10.0")
  implementation("androidx.media3:media3-ui:1.10.0")
  implementation("androidx.media3:media3-cast:1.10.0")
  implementation("com.google.android.gms:play-services-cast-framework:22.3.1")

  // Google Mobile Ads (app-open welcome ad)
  implementation("com.google.android.gms:play-services-ads:25.0.0")
  implementation("androidx.mediarouter:mediarouter:1.7.0")
  implementation("androidx.appcompat:appcompat:1.7.0")

  // Supabase
  implementation("io.github.jan-tennert.supabase:postgrest-kt:2.6.1")
  implementation("io.github.jan-tennert.supabase:gotrue-kt:2.6.1")
  implementation("io.ktor:ktor-client-okhttp:2.3.13")

  // JSON
  implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

  // Firebase
  implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
  implementation("com.google.firebase:firebase-analytics")
  implementation("com.google.firebase:firebase-messaging")
  implementation("com.google.firebase:firebase-crashlytics")
  implementation("com.google.firebase:firebase-perf")

  // Coroutines
  implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

  // Accompanist
  implementation("com.google.accompanist:accompanist-systemuicontroller:0.36.0")
  implementation("com.google.accompanist:accompanist-pager:0.36.0")
  implementation("com.google.accompanist:accompanist-pager-indicators:0.36.0")
  implementation("com.google.accompanist:accompanist-swiperefresh:0.36.0")
  implementation("com.google.accompanist:accompanist-placeholder-material:0.36.0")

  // Core
  implementation("androidx.core:core-ktx:1.15.0")

  // GeckoView (Firefox engine) for the demo browser
  implementation("org.mozilla.geckoview:geckoview:146.0.20251217121356") {
    // GeckoView ships against newer androidx; keep our compileSdk 36 toolchain happy
    exclude(group = "androidx.core")
    exclude(group = "androidx.annotation")
    exclude(group = "androidx.collection")
    exclude(group = "androidx.lifecycle")
  }

  // Markdown
  implementation("com.github.jeziellago:compose-markdown:0.7.1")

  // Gemini AI SDK
  implementation("com.google.ai.client.generativeai:generativeai:0.9.0")

  // Glance (Widgets)
  implementation("androidx.glance:glance-appwidget:1.1.1")
  implementation("androidx.glance:glance-material3:1.1.1")

  // Testing
  testImplementation("junit:junit:4.13.2")
  androidTestImplementation("androidx.test.ext:junit:1.3.0")
  debugImplementation("androidx.compose.ui:ui-tooling")
  debugImplementation("androidx.compose.ui:ui-test-manifest")
}
