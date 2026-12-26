plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.goodlight999.eyewear"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.goodlight999.eyewear"
        minSdk = 31
        targetSdk = 35
        // ビルドの実行番号に 1000 を足す。リポジトリを移して実行番号が振り直されても、
        // 前のリポジトリの版（最後は 37）より小さくならないように（小さいと上書きで入らない）
        versionCode = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toInt()?.plus(1000) ?: 1
        versionName = "0.1.1"
        ndk {
            // HONOR 400 Pro（Snapdragon 8 Gen 3）向け。64bit Arm のみ。
            abiFilters += listOf("arm64-v8a")
            // エミュレータで動かす試験のときだけ、x86_64 も入れる（-Peyewear.extraAbi=x86_64）
            providers.gradleProperty("eyewear.extraAbi").orNull?.let { abiFilters += it }
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared")
                cppFlags += listOf("-std=c++17")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            // 配布用の署名はビルド後に apksigner で行う。
            isMinifyEnabled = false
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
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
        unitTests {
            isIncludeAndroidResources = true
            all { it.maxHeapSize = "3g" }
        }
    }
    lint {
        // 警告も一覧に出す（CI で読む）。ビルドを止めるかどうかは既定のまま
        textReport = true
        checkDependencies = false
    }
    packaging {
        jniLibs {
            // sherpa-onnx の AAR と自前の llama ライブラリが同じ libc++_shared.so を持つ
            pickFirsts += listOf("**/libc++_shared.so")
            useLegacyPackaging = false
        }
    }
}

dependencies {
    implementation(project(":core"))
    // sherpa-onnx 2.0.4（Cohere Transcribe 2 と Silero VAD）。CI が GitHub Releases から app/libs に置く。
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.1")
    implementation("androidx.lifecycle:lifecycle-service:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.media:media:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    implementation(platform("androidx.compose:compose-bom:2025.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // 実機なしで動かす試験（Robolectric で Bluetooth・録音・ダウンロードを真似る）
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // 設定画面の入力欄を Robolectric の上で動かす
    testImplementation(platform("androidx.compose:compose-bom:2025.06.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")

    // エミュレータで画面と入口を動かす試験
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.06.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
