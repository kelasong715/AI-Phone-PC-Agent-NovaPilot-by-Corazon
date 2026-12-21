plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.novapilot.agent"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.novapilot.agent"
        minSdk = 26
        targetSdk = 34
        versionCode = 19
        versionName = "1.8.7"
        resourceConfigurations += listOf("zh", "en")
        ndk {
            // 只保留手机主流 ABI，避免 Vosk/JNA 打进 x86 模拟器库把 APK 撑大
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            // 不开启混淆，避免无障碍服务、反射与 Compose 在不可真机回归时出现 R8 裁剪问题。
            isMinifyEnabled = false
            isShrinkResources = false
            // 个人侧载使用本地 debug 签名，保证产物可直接安装；上架前请替换为自己的正式签名。
            signingConfig = signingConfigs.getByName("debug")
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

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // Vosk/JNA 原生库按传统方式存放，兼容 Android 8.0 及以上直接 mmap 加载
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = false
            all { test ->
                test.useJUnit()
                test.testLogging {
                    events("passed", "skipped", "failed")
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
            }
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
        warningsAsErrors = false
        xmlReport = true
        htmlReport = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")
    implementation("androidx.activity:activity-compose:1.9.0")

    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    // v1.8.3 起内置离线中文语音识别（Vosk 0.3.75 + vosk-model-small-cn-0.22，Apache-2.0）
    implementation("com.alphacephei:vosk-android:0.3.75")
    // v1.8.5 起接入火山引擎豆包流式语音识别 2.0（WebSocket）
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}