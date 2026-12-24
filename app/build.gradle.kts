plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

fun mobwriterValue(property: String, env: String): String {
    val fromProperty = providers.gradleProperty(property).orNull?.trim().orEmpty()
    if (fromProperty.isNotEmpty()) return fromProperty
    return System.getenv(env)?.trim().orEmpty()
}

fun updateSlug(value: String): String {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return ""
    val ok = trimmed.matches(Regex("^[A-Za-z0-9_.-]{1,100}$")) &&
        !trimmed.contains("..") &&
        !trimmed.startsWith(".") &&
        !trimmed.startsWith("-") &&
        !trimmed.endsWith(".") &&
        !trimmed.endsWith("-")
    require(ok) { "Update repository owner and name must be GitHub slugs" }
    return trimmed
}

val updateOwner = updateSlug(mobwriterValue("mobwriter.updateOwner", "MOBWRITER_UPDATE_OWNER"))
val updateRepo = updateSlug(mobwriterValue("mobwriter.updateRepo", "MOBWRITER_UPDATE_REPO"))
val publishedVersionCode = mobwriterValue("mobwriter.versionCode", "MOBWRITER_VERSION_CODE").toIntOrNull()?.takeIf { it > 0 }
val publishedVersionName = mobwriterValue("mobwriter.versionName", "MOBWRITER_VERSION_NAME")
    .takeIf { it.matches(Regex("^[A-Za-z0-9._+-]{1,40}$")) }
// Release signing passwords come from the environment so they stay off the Gradle command line.
// The release workflow requires ANDROID_KEYSTORE_* secrets and does not mint a debug key. See release-apk.yml.
val releaseStoreFile = mobwriterValue("mobwriter.storeFile", "MOBWRITER_STORE_FILE")
val releaseStorePassword = mobwriterValue("mobwriter.storePassword", "MOBWRITER_STORE_PASSWORD")
val releaseKeyAlias = mobwriterValue("mobwriter.keyAlias", "MOBWRITER_KEY_ALIAS")
val releaseKeyPassword = mobwriterValue("mobwriter.keyPassword", "MOBWRITER_KEY_PASSWORD")
val hasReleaseKey = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword).all { it.isNotEmpty() }

android {
    namespace = "dev.mobwriter.app"
    // Compose 1.13 要求不低于 37.1。只决定用哪套 SDK 编译，不影响能装的系统版本。
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.mobwriter.app"
        manifestPlaceholders["appLabel"] = "@string/app_name"
        minSdk = 35
        targetSdk = 35
        versionCode = publishedVersionCode ?: 1
        versionName = publishedVersionName ?: "1.0.0"
        buildConfigField("String", "UPDATE_OWNER", "\"$updateOwner\"")
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            if (providers.gradleProperty("mobwriter.testInstall").orNull == "true") {
                applicationIdSuffix = ".preview"
                versionNameSuffix = "-preview"
                manifestPlaceholders["appLabel"] = "墨哺测试版"
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseKey) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    androidResources {
        localeFilters += "zh"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        // 安装包从 GitHub Release 整包下载。API 35 起 AGP 默认不压缩 dex，方便 ART mmap，
        // 但整包下载会大一截。dex 压进 APK，安装时再解开。
        // 原生库保持不压缩、按 16 KB 页对齐，Android 15 才能直接加载。
        dex { useLegacyPackaging = true }
        jniLibs { useLegacyPackaging = false }
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        // Keep x86_64 so the published APK can be launch-tested without repackaging it.
        variant.packaging.jniLibs.excludes.add("lib/x86/**")
    }
}

dependencies {
    // 界面、数据层和系统接口的 Android 实现都在 :shared，这里只剩入口 Activity 和安装包配置。
    implementation(project(":shared"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
}
