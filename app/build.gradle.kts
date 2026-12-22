plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.mbta.app"
    compileSdk = 35

    defaultConfig {
        // 공식 Termux bootstrap 바이너리(/data/data/com.termux/files/usr)를 proot 없이 네이티브 속도로 실행
        applicationId = "com.termux"
        minSdk = 26
        // API 29+ W^X 제한 없이 앱 내부 리눅스 바이너리(bash·pkg·node·git·claude)를 직접 execve 실행
        targetSdk = 28
        versionCode = 516
        versionName = "0.8.72-test389"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    lint {
        disable += "ExpiredTargetSdkVersion"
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
    }
}

// 앱이 직접 실행하는 위키 도구와 무-adb 세션 진단 CLI(mbta-ctl)를 자산으로 담음
val wikiAssets = layout.buildDirectory.dir("generated/wikiAssets")
val copyWikiTool = tasks.register<Copy>("copyWikiTool") {
    from("../scripts") { include("mbta_wiki_cli.py", "mbta_wiki/*.py") }
    into(wikiAssets.map { it.dir("wiki") })
}
val copyMbtaCtlTool = tasks.register<Copy>("copyMbtaCtlTool") {
    from("../scripts") { include("mbta_ctl.py") }
    into(wikiAssets.map { it.dir("tools") })
}
android.sourceSets.getByName("main").assets.srcDir(wikiAssets)
tasks.named("preBuild") { dependsOn(copyWikiTool, copyMbtaCtlTool) }

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.webkit:webkit:1.12.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // 답변의 LaTeX 수식 그리기 (GPLv2, 링크 예외 조항 있음)
    implementation("ru.noties:jlatexmath-android:0.2.0")
    // 내장 네이티브 터미널 (TerminalView + TerminalEmulator + libtermux.so)
    implementation("com.termux.termux-app:terminal-view:0.118.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
