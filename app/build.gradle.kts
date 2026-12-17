import java.util.Properties

plugins {
    alias(libs.plugins.hilt)
    alias(libs.plugins.application)
    alias(libs.plugins.kotlin)
    alias(libs.plugins.compose)
    alias(libs.plugins.ksp)
}

val secretsProps = Properties().apply {
    val f = rootProject.file("secrets.properties")
    if (f.exists()) {
        f.inputStream().use { load(it) }
    }
}
val amapApiKey = (secretsProps.getProperty("AMAP_API_KEY") ?: "").trim()
val debugKeystorePath = providers.environmentVariable("GEOMIND_DEBUG_KEYSTORE").orNull
val diagnosticRevision = providers.environmentVariable("GITHUB_SHA").orNull
    ?: runCatching {
        providers.exec {
            workingDir(rootProject.projectDir)
            commandLine("git", "rev-parse", "HEAD")
        }.standardOutput.asText.get().trim()
    }.getOrDefault("unknown")
val diagnosticOverride = providers.gradleProperty("geomind.diagnostics").orNull?.toBooleanStrict()
val emulatorTests = providers.gradleProperty("geomind.emulatorTests").orNull == "true"

android {
    namespace = "com.geomind.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    if (!debugKeystorePath.isNullOrBlank()) {
        val keystore = rootProject.file(debugKeystorePath)
        check(keystore.isFile) { "GEOMIND_DEBUG_KEYSTORE must point to a debug keystore file." }
        signingConfigs.getByName("debug") {
            storeFile = keystore
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    defaultConfig {
        applicationId = "com.geomind.app"
        minSdk = 26
        targetSdk = 34
        buildConfigField("String", "DIAGNOSTIC_REVISION", "\"${diagnosticRevision.take(12)}\"")
        versionCode = 7
        versionName = "0.3.3-phase3b"

        buildConfigField("String", "AMAP_API_KEY", "\"${amapApiKey.replace("\"", "\\\"")}\"")
        buildConfigField("String", "NOTIFICATION_RELAY_URL", "\"https://geomindon-relay-gmjaebfnev.cn-hangzhou.fcapp.run/chat/completions\"")
        manifestPlaceholders["AMAP_API_KEY"] = amapApiKey

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "ENABLE_DIAGNOSTICS", (diagnosticOverride ?: true).toString())
            if (emulatorTests) {
                ndk {
                    abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
                }
            }
        }
        release {
            buildConfigField("boolean", "ENABLE_DIAGNOSTICS", (diagnosticOverride ?: false).toString())
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        buildConfig = true
    }

    testOptions {
        unitTests.all {
            it.systemProperty(
                "runLiveDeepSeekEval",
                System.getProperty("runLiveDeepSeekEval") ?: "false"
            )
            it.testLogging {
                showStandardStreams = true
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.hilt.runtime)
    ksp(libs.hilt.compiler)
    implementation(libs.navigation.compose)
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)

    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.activity.ktx)
    implementation(libs.activity.compose)

    // Jetpack Compose Material 3
    implementation(libs.compose.ui)
    implementation(libs.compose.graphics)
    implementation(libs.compose.tooling.preview)
    implementation(libs.material3)
    implementation(libs.material.icons.extended)

    // Room 本地持久化数据库 (4 张核心表)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    // Kotlin Coroutines
    implementation(libs.kotlinx.coroutines.android)

    // 网络请求（Phase 2A DeepSeek L2 解析，仅发送本地脱敏后的短文本 JSON）
    implementation(libs.okhttp)

    // Phase 2B 端侧离线中文 OCR（随 APK 打包 bundled 版，国产机无需 Google Play Services 即可 100% 离线识字）
    implementation(libs.text.recognition.chinese)

    // 高德地图、定位和搜索合包，步行搜索使用 RouteSearchV2。
    implementation(libs.amap)

    // 单元测试 + MockWebServer（拦截实际序列化后的 HTTP 请求体做隐私断言）
    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(libs.mockwebserver)
    androidTestImplementation(composeBom)
    androidTestImplementation(libs.compose.tests)
    androidTestImplementation(libs.android.junit)
    androidTestImplementation(libs.runner)

    debugImplementation(libs.compose.debug)
}
