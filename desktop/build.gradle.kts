import java.io.File
import javax.inject.Inject
import org.gradle.process.ExecOperations
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// :desktop —— 桌面壳（Windows / Linux / macOS），Compose Desktop 原生窗口，界面来自 :shared。
/** 安装包版本，jpackage 只收 x.y.z。发布时用 -Pmobwriter.versionName 传入。 */
val desktopVersion = providers.gradleProperty("mobwriter.versionName").orNull
    ?.takeIf { it.matches(Regex("^[1-9][0-9]*(\\.[0-9]+){1,2}$")) } ?: "1.0.0"
/** 更新源，也用来找账号服务的地址：不传就无法注册和登录。写法与 :app 相同，-P 参数优先，其次是环境变量。 */
fun buildValue(property: String, env: String): String =
    (providers.gradleProperty(property).orNull ?: System.getenv(env)).orEmpty().trim()
        .takeIf { it.matches(Regex("^[A-Za-z0-9_.-]{0,100}$")) }.orEmpty()

val isWindowsHost = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    // viewModelScope 等要用桌面的 Dispatchers.Main。
    implementation(libs.kotlinx.coroutines.swing)
}

compose.desktop {
    application {
        mainClass = "dev.mobwriter.desktop.MainKt"
        jvmArgs(
            "-Dmobwriter.updateOwner=" + buildValue("mobwriter.updateOwner", "MOBWRITER_UPDATE_OWNER"),
            "-Dmobwriter.updateRepo=" + buildValue("mobwriter.updateRepo", "MOBWRITER_UPDATE_REPO"),
            "-Dmobwriter.versionCode=" + buildValue("mobwriter.versionCode", "MOBWRITER_VERSION_CODE"),
        )
        nativeDistributions {
            // jpackage 不能交叉打包：Deb 在 Linux、Dmg 在 macOS 上产出，Windows 用下面的 packageInstaller。
            targetFormats(TargetFormat.Deb, TargetFormat.Dmg)
            // 应用名就是启动器的文件名，安装程序按「墨哺.exe」找它。Linux 的 deb 包名只认 ASCII。
            packageName = if (isWindowsHost) "墨哺" else "MobWriter"
            packageVersion = desktopVersion
            description = if (isWindowsHost) "墨哺" else "MobWriter"
            windows { iconFile.set(project.file("icons/windows.ico")) }
            linux { iconFile.set(project.file("icons/icon.png")) }
            macOS {
                iconFile.set(project.file("icons/macos.icns"))
                bundleID = "dev.mobwriter.app"
                dockName = "墨哺"
                infoPlist {
                    extraKeysRawXml = """
                        <key>CFBundleDisplayName</key>
                        <string>墨哺</string>
                        <key>CFBundleURLTypes</key>
                        <array>
                            <dict>
                                <key>CFBundleURLName</key>
                                <string>dev.mobwriter.app</string>
                                <key>CFBundleURLSchemes</key>
                                <array>
                                    <string>mobwriter</string>
                                </array>
                            </dict>
                        </array>
                    """.trimIndent()
                }
            }
        }
    }
}

/** 打 Windows 安装程序：Inno Setup 静默引擎嵌进 WPF 界面，得到单个 exe。 */
abstract class PackageInstaller : DefaultTask() {
    @get:InputDirectory abstract val appImage: DirectoryProperty
    @get:InputDirectory abstract val sources: DirectoryProperty
    @get:InputDirectory abstract val icons: DirectoryProperty
    @get:Input abstract val version: Property<String>
    @get:OutputDirectory abstract val output: DirectoryProperty
    @get:Inject abstract val exec: ExecOperations

    @TaskAction
    fun run() {
        val dir = output.get().asFile
        buildUi("uninstall", null)
        exec.exec {
            commandLine(
                findIscc().path, "/Q", "/DAppVersion=${version.get()}", "/DSourceDir=${appImage.get().asFile.path}",
                "/DUninstallerExe=${File(dir, "uninstall/uninstall.exe").path}", "/DOutputDir=${dir.path}",
                File(sources.get().asFile, "engine.iss").path,
            )
        }
        buildUi("setup", File(dir, "engine.exe"))
        File(dir, "setup/setup.exe").copyTo(File(dir, "MobWriter-${version.get()}.exe"), overwrite = true)
    }

    private fun buildUi(name: String, payload: File?) {
        exec.exec {
            commandLine(
                "dotnet", "build", File(sources.get().asFile, "ui/Installer.csproj").path, "-c", "Release", "-nologo",
                "-v", "quiet", "--no-incremental", "-o", File(output.get().asFile, name).path,
                "-p:AssemblyName=$name", "-p:Version=${version.get()}",
            )
            if (payload != null) {
                val size = appImage.get().asFileTree.files.sumOf { it.length() }
                args("-p:Payload=${payload.path}", "-p:InstalledSize=$size")
            }
        }
    }

    /** Inno Setup 6 的编译器：环境变量 `INNO_SETUP`（目录）优先，其次是两个默认安装位置。 */
    private fun findIscc(): File = listOfNotNull(
        System.getenv("INNO_SETUP"),
        System.getenv("LOCALAPPDATA")?.let { "$it/Programs/Inno Setup 6" },
        System.getenv("ProgramFiles(x86)")?.let { "$it/Inno Setup 6" },
    ).map { File(it, "ISCC.exe") }.firstOrNull(File::isFile)
        ?: error("找不到 Inno Setup 6，先装它：winget install JRSoftware.InnoSetup")
}

if (isWindowsHost) {
    tasks.register<PackageInstaller>("packageInstaller") {
        group = "distribution"
        description = "打 Windows 安装程序（需要 Inno Setup 6 与 .NET SDK）"
        dependsOn("createDistributable")
        appImage.set(layout.buildDirectory.dir("compose/binaries/main/app/墨哺"))
        sources.set(layout.projectDirectory.dir("installer"))
        icons.set(layout.projectDirectory.dir("icons"))
        version.set(desktopVersion)
        output.set(layout.buildDirectory.dir("installer"))
    }
}
