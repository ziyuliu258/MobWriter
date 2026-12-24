package dev.mobwriter.app.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.mobwriter.app.core.update.UpdateChoice

/** 打包时写进来的信息。没有配置更新源时 [updateOwner]、[updateRepo] 为空。 */
data class BuildInfo(
    val updateOwner: String,
    val updateRepo: String,
    val versionCode: Int,
    val versionName: String,
)

enum class PickKind { Image, Text }

/** 用户选中的文件。还没有读内容，读之前先用上限挡住过大的文件。 */
interface PickedFile {
    val name: String
    suspend fun read(maxBytes: Int): PickedContent
}

sealed interface PickedContent {
    class Ready(val bytes: ByteArray) : PickedContent
    data object TooLarge : PickedContent
    data object Unreadable : PickedContent
}

/** 应用内装新版本。只有 Android 有，其他端打开发布页。 */
interface AppInstaller {
    fun canInstallPackages(): Boolean
    fun openInstallPermissionSettings(): Boolean

    /** 下载安装包并交给系统安装器。交不出去返回 false。 */
    suspend fun downloadAndInstall(choice: UpdateChoice.Install, onProgress: (Float) -> Unit): Boolean
}

/**
 * 当前窗口的一张已经模糊过的低分辨率快照，铺在弹出菜单下面当毛玻璃底。
 * [image] 按 [fullSize]（窗口原尺寸，px）拉伸着画；[originOnScreen] 是窗口左上角在屏幕上的位置。
 */
class WindowSnapshot(val image: ImageBitmap, val fullSize: IntSize, val originOnScreen: Offset)

/** 公共层要用到的全部系统能力。各端在入口建一个，经 [LocalPlatform] 交给界面。 */
interface AppPlatform {
    /** 显示给用户看的平台名，例如「Android 16」「Windows 11」。 */
    val name: String
    val build: BuildInfo

    /** 普通偏好。[name] 是 Android 上的偏好文件名。 */
    fun preferences(name: String): Preferences

    /** 存令牌的加密偏好。打不开时抛 [IllegalStateException]，绝不退回明文。 */
    fun securePreferences(name: String): Preferences

    val files: FileArea

    /** 系统可能随时清掉的缓存。 */
    val cache: FileArea
    val manuscripts: ManuscriptTable
    val images: ImageCodec

    /** 没有应用内安装能力的端为 null。 */
    val installer: AppInstaller?

    /** 用系统浏览器打开网页。打不开返回 false。 */
    fun openUrl(url: String): Boolean

    /** 打开授权页。Android 用应用内标签页，其他端同 [openUrl]。 */
    fun openAuthPage(url: String): Boolean

    /** 一闪而过的短提示。 */
    fun toast(message: String)

    /** 有网时在后台同步一次私密文稿。没有后台任务的端立刻在前台同步。 */
    fun schedulePrivateSync()

    /** 把图片存到相册或下载目录。失败时抛异常。 */
    suspend fun saveImage(fileName: String, mimeType: String, bytes: ByteArray)

    /** 返回打开选择器的函数。取消选择时不回调。 */
    @Composable
    fun rememberFilePicker(kind: PickKind, onPicked: (PickedFile) -> Unit): () -> Unit

    /** 系统返回键或返回手势；桌面是 Esc。 */
    @Composable
    fun BackHandler(enabled: Boolean, onBack: () -> Unit)

    /** 状态栏、导航栏图标的深浅。没有系统栏的端什么都不做。 */
    @Composable
    fun SystemBars(lightBackground: Boolean)

    /** [capture] 变成 true 时截一次窗口，变回 false 时丢掉。截不到返回 null，菜单保持不透明。 */
    @Composable
    fun rememberWindowSnapshot(capture: Boolean): WindowSnapshot?
}

val LocalPlatform = staticCompositionLocalOf<AppPlatform> { error("没有提供 AppPlatform") }
