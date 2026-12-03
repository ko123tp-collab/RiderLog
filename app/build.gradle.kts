plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.rider.log"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.rider.log"
        minSdk = 26
        targetSdk = 34
        versionCode = runNumber
        versionName = "1.0.$runNumber"
    }

    buildFeatures { buildConfig = true }

    // 같은 코드로 두 앱: personal(마스터 폰, 기존 이름) / share(지인 배포용, 개발자 콘솔에 등록된 이름)
    flavorDimensions += "who"
    productFlavors {
        create("personal") {
            dimension = "who"
            applicationId = "com.rider.log"
            buildConfigField("boolean", "SHARE", "false")
            buildConfigField("String", "APK_NAME", "\"RiderLog-personal.apk\"")
        }
        create("share") {
            dimension = "who"
            applicationId = "io.github.ko123tp.riderlog"
            buildConfigField("boolean", "SHARE", "true")
            buildConfigField("String", "APK_NAME", "\"RiderLog.apk\"")
        }
    }

    // 고정 서명 키: 업데이트할 때 지우고 다시 깔 필요 없이(기록 유지) 덮어서 설치되도록.
    // 키 파일과 비밀번호는 저장소에 없고, GitHub Secrets에서 빌드할 때만 꺼내 씀.
    val ksFile = file("rider.keystore")
    val ksPass = System.getenv("KEYSTORE_PASSWORD")
    val hasKey = ksFile.exists() && !ksPass.isNullOrEmpty()

    signingConfigs {
        if (hasKey) {
            create("fixed") {
                storeFile = ksFile
                storeType = "pkcs12"
                storePassword = ksPass
                keyAlias = "rider"
                keyPassword = ksPass
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (hasKey) signingConfig = signingConfigs.getByName("fixed")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    // 자동 시험(app/src/test). 시험용 라이브러리라 APK에는 들어가지 않는다.
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.13")
}
