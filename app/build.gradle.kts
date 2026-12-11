import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val secretsProps = Properties().apply {
    val f = rootProject.file("secrets.properties")
    if (f.exists()) {
        f.inputStream().use { load(it) }
    }
}
val deepSeekApiKey = (secretsProps.getProperty("DEEPSEEK_API_KEY") ?: "").trim()
val deepSeekModel = (secretsProps.getProperty("DEEPSEEK_MODEL") ?: "deepseek-chat").trim().ifEmpty { "deepseek-chat" }
val amapApiKey = (secretsProps.getProperty("AMAP_API_KEY") ?: "").trim()

android {
    namespace = "com.geomind.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.geomind.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "0.3.0-phase3a"

        buildConfigField("String", "DEEPSEEK_API_KEY", "\"${deepSeekApiKey.replace("\"", "\\\"")}\"")
        buildConfigField("String", "DEEPSEEK_MODEL", "\"${deepSeekModel.replace("\"", "\\\"")}\"")
        buildConfigField("String", "AMAP_API_KEY", "\"${amapApiKey.replace("\"", "\\\"")}\"")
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
        release {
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
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.activity:activity-compose:1.9.2")

    // Jetpack Compose Material 3
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Room 本地持久化数据库 (4 张核心表)
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // Kotlin Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // 网络请求（Phase 2A DeepSeek L2 解析，仅发送本地脱敏后的短文本 JSON）
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Phase 2B 端侧离线中文 OCR（随 APK 打包 bundled 版，国产机无需 Google Play Services 即可 100% 离线识字）
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")

    // Phase 3A 高德 Android SDK（3dmap 9.8.2 已内置定位与围栏模块 + search 9.7.1 提供真实步行路网规划）
    implementation("com.amap.api:3dmap:9.8.2")
    implementation("com.amap.api:search:9.7.1")

    // 单元测试 + MockWebServer（拦截实际序列化后的 HTTP 请求体做隐私断言）
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
