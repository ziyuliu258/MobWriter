// :shared —— 各端共用的界面、数据层和平台接口（android / jvm / iOS / Web）。
// 平台差别都收在 dev.mobwriter.app.platform.AppPlatform 后面，commonMain 里不出现平台类。
plugins {
    id("mobwriter.kmp.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    // 界面测试用 Robolectric 跑，读得到 Android 资源。
    android {
        androidResources { enable = true }
        withHostTest { isIncludeAndroidResources = true }
    }

    // iOS 壳（iosApp/）链接的 framework。
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }

    // 桌面、iOS、Web 都用 Skia 画图，共用 skikoMain。
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
    applyDefaultHierarchyTemplate {
        common {
            group("skiko") {
                withJvm()
                withWasmJs()
                group("ios") { withIos() }
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":core"))
            implementation(libs.jb.compose.resources)
            implementation(libs.jb.material.icons)
            implementation(libs.jb.lifecycle.viewmodel)
            implementation(libs.jb.lifecycle.runtime)
            implementation(libs.navigationevent.compose)
            implementation(libs.miuix.preference.kmp)
            implementation(libs.kyant.backdrop)
            implementation(libs.latex.renderer)
            implementation(libs.latex.fonts.katex)
            implementation(libs.okio)
        }
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.13.0")
            implementation("androidx.core:core-ktx:1.15.0")
            implementation("androidx.browser:browser:1.9.0")
            implementation("androidx.work:work-runtime-ktx:2.10.1")
            implementation("androidx.security:security-crypto:1.0.0")
            implementation("androidx.exifinterface:exifinterface:1.3.7")
        }
        jvmMain.dependencies {
            implementation(libs.diagram.render)
            implementation(libs.jna.platform)
        }
        jvmTest.dependencies { implementation(compose.desktop.currentOs) }
        getByName("androidHostTest").dependencies {
            implementation("junit:junit:4.13.2")
            implementation("org.robolectric:robolectric:4.14.1")
            implementation("androidx.compose.ui:ui-test-junit4:1.13.0")
            implementation("androidx.compose.ui:ui-test-manifest:1.13.0")
        }
    }
}

compose.resources {
    packageOfResClass = "dev.mobwriter.shared.resources"
}
