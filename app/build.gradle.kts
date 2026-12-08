import groovy.json.JsonSlurper

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Firebase 웹 설정(config/firebase-config.json)을 앱에 넣는다. 공개되어도 되는 값이며, 보안은 데이터베이스 규칙이 담당한다.
val fbFile = rootProject.file("config/firebase-config.json")
@Suppress("UNCHECKED_CAST")
val fb: Map<String, Any?> = if (fbFile.exists()) JsonSlurper().parse(fbFile) as Map<String, Any?> else emptyMap()
fun fbValue(key: String): String = "\"" + (fb[key]?.toString() ?: "") + "\""
val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.personal.kakaorelay"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.personal.kakaorelay"
        minSdk = 26
        targetSdk = 34
        versionCode = runNumber
        versionName = "1.0.$runNumber"
        buildConfigField("String", "FB_API_KEY", fbValue("apiKey"))
        buildConfigField("String", "FB_APP_ID", fbValue("appId"))
        buildConfigField("String", "FB_PROJECT_ID", fbValue("projectId"))
        buildConfigField("String", "FB_DB_URL", fbValue("databaseURL"))
    }

    signingConfigs {
        getByName("debug") {
            // 매 빌드마다 같은 서명을 써야 태블릿에서 삭제 없이 업데이트 설치가 된다.
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-database")
    implementation("com.google.firebase:firebase-auth")
    implementation("androidx.core:core-ktx:1.13.1")
}
