import java.util.Properties

// :core —— 博客业务逻辑（android / jvm / iOS / Web）：Markdown 编解码、GitHub 与静态托管、同步、更新检查。
// 只写公共 Kotlin；网络走 Ktor，各端只差一个引擎。
plugins {
    id("mobwriter.kmp.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
            api(libs.kotlinx.datetime)
            // SyncError 继承它的 IOException，界面要能捕获。
            api(libs.kotlinx.io)
            implementation(libs.ktor.client.core)
            implementation(libs.ksoup)
            implementation(libs.okio)
            implementation(libs.jetbrains.markdown)
        }
        androidMain.dependencies { implementation(libs.ktor.client.okhttp) }
        jvmMain.dependencies { implementation(libs.ktor.client.okhttp) }
        iosMain.dependencies { implementation(libs.ktor.client.darwin) }
        wasmJsMain.dependencies { implementation(libs.ktor.client.js) }
        jvmTest.dependencies { implementation(kotlin("test-junit5")) }
    }
}

tasks.named<Test>("jvmTest") {
    useJUnitPlatform()
    // Private real-world fixtures are opt-in and never compiled into the app.
    if (providers.gradleProperty("includeLocalPosts").orNull == "true") {
        val privateFile = rootProject.file("config/private.local.properties")
        require(privateFile.isFile) { "Create config/private.local.properties first" }
        val privateConfig = Properties().apply {
            privateFile.reader(Charsets.UTF_8).use { load(it) }
        }
        val postsDirectory = privateConfig.getProperty("test.postsDirectory")
        require(!postsDirectory.isNullOrBlank()) { "Set test.postsDirectory in the local configuration" }
        systemProperty("mobwriter.test.postsDirectory", postsDirectory)
    }
}
