@file:OptIn(ExperimentalForeignApi::class)

package dev.mobwriter.app.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSData
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.Foundation.dataWithContentsOfURL
import platform.Photos.PHAccessLevelAddOnly
import platform.Photos.PHAssetCreationRequest
import platform.Photos.PHAssetResourceTypePhoto
import platform.Photos.PHAuthorizationStatusAuthorized
import platform.Photos.PHAuthorizationStatusLimited
import platform.Photos.PHPhotoLibrary
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIViewController
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypePlainText
import platform.UniformTypeIdentifiers.UTTypeText
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

private fun userDirectory(kind: ULong): String =
    NSSearchPathForDirectoriesInDomains(kind, NSUserDomainMask, true).first() as String

class IosPlatform(build: BuildInfo) : SkikoPlatform(build) {
    private val documents = "${userDirectory(NSDocumentDirectory)}/mobwriter"
    private val plain = HashMap<String, JsonPreferences>()
    private val secure = HashMap<String, JsonPreferences>()

    /** 弹系统界面用的宿主。 */
    internal var host: UIViewController? = null

    /** 系统对象只弱引用代理，这里要自己拿着。 */
    private var pickerDelegate: NSObject? = null

    override val files: FileArea = IosFileArea("$documents/files")
    override val cache: FileArea = IosFileArea("${userDirectory(NSCachesDirectory)}/mobwriter")
    override val manuscripts: ManuscriptTable = FileManuscripts(FileBlobStore("$documents/manuscripts.json".toPath()))

    override fun preferences(name: String): Preferences = plain.getOrPut(name) {
        JsonPreferences(FileBlobStore("$documents/prefs/${name.replace('/', '_')}.json".toPath()))
    }

    override fun securePreferences(name: String): Preferences =
        secure[name] ?: JsonPreferences(KeychainBlobStore(name)).open().also { secure[name] = it }

    override fun openUrl(url: String): Boolean {
        val link = NSURL.URLWithString(url.trim()) ?: return false
        if (link.scheme?.lowercase() !in setOf("http", "https", "mailto")) return false
        UIApplication.sharedApplication.openURL(link, emptyMap<Any?, Any>(), null)
        return true
    }

    private fun present(controller: UIViewController) {
        var top = host ?: return
        while (true) top = top.presentedViewController ?: break
        top.presentViewController(controller, true, null)
    }

    @Composable
    override fun rememberFilePicker(kind: PickKind, onPicked: (PickedFile) -> Unit): () -> Unit {
        val callback by rememberUpdatedState(onPicked)
        return remember(kind) {
            {
                when (kind) {
                    PickKind.Image -> pickImage { callback(it) }
                    PickKind.Text -> pickText { callback(it) }
                }
            }
        }
    }

    private fun pickImage(picked: (PickedFile) -> Unit) {
        val configuration = PHPickerConfiguration()
        configuration.filter = PHPickerFilter.imagesFilter
        configuration.selectionLimit = 1
        val picker = PHPickerViewController(configuration = configuration)
        val delegate = ImageDelegate { result -> picked(PhotoFile(result)) }
        pickerDelegate = delegate
        picker.delegate = delegate
        present(picker)
    }

    private fun pickText(picked: (PickedFile) -> Unit) {
        val types = listOfNotNull(UTTypeText, UTTypePlainText, UTType.typeWithFilenameExtension("md"))
        val picker = UIDocumentPickerViewController(forOpeningContentTypes = types, asCopy = true)
        val delegate = TextDelegate { url -> picked(DocumentFile(url)) }
        pickerDelegate = delegate
        picker.delegate = delegate
        present(picker)
    }

    override suspend fun saveImage(fileName: String, mimeType: String, bytes: ByteArray) {
        val granted = suspendCancellableCoroutine { continuation ->
            PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelAddOnly) { status ->
                continuation.resume(status == PHAuthorizationStatusAuthorized || status == PHAuthorizationStatusLimited)
            }
        }
        check(granted) { "没有保存到相册的权限" }
        val data = bytes.toNSData()
        suspendCancellableCoroutine { continuation ->
            PHPhotoLibrary.sharedPhotoLibrary().performChanges(
                { PHAssetCreationRequest.creationRequestForAsset().addResourceWithType(PHAssetResourceTypePhoto, data, null) },
                { success, error ->
                    if (success) continuation.resume(Unit)
                    else continuation.resumeWithException(IllegalStateException(error?.localizedDescription ?: "保存失败"))
                },
            )
        }
    }
}

private class ImageDelegate(private val picked: (PHPickerResult) -> Unit) : NSObject(), PHPickerViewControllerDelegateProtocol {
    override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
        picker.dismissViewControllerAnimated(true, null)
        val result = didFinishPicking.firstOrNull() as? PHPickerResult ?: return
        dispatch_async(dispatch_get_main_queue()) { picked(result) }
    }
}

private class TextDelegate(private val picked: (NSURL) -> Unit) : NSObject(), UIDocumentPickerDelegateProtocol {
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        val url = didPickDocumentsAtURLs.firstOrNull() as? NSURL ?: return
        picked(url)
    }
}

/** 相册里选的一张图。JPEG、PNG、WebP、GIF 原样读；HEIC 等 Skia 认不了的先转成 JPEG。 */
private class PhotoFile(private val result: PHPickerResult) : PickedFile {
    override val name: String get() = result.itemProvider.suggestedName ?: "image"

    override suspend fun read(maxBytes: Int): PickedContent {
        val provider = result.itemProvider
        val registered = provider.registeredTypeIdentifiers.filterIsInstance<String>()
        val readable = listOf("public.jpeg", "public.png", "org.webmproject.webp", "com.compuserve.gif")
            .firstOrNull { it in registered }
        val data: NSData = suspendCancellableCoroutine<NSData?> { continuation ->
            provider.loadDataRepresentationForTypeIdentifier(readable ?: "public.image") { loaded, _ ->
                continuation.resume(loaded)
            }
        } ?: return PickedContent.Unreadable
        val usable = if (readable != null) data else {
            UIImage.imageWithData(data)?.let { UIImageJPEGRepresentation(it, 0.92) } ?: return PickedContent.Unreadable
        }
        return if (usable.length > maxBytes.toULong()) PickedContent.TooLarge else PickedContent.Ready(usable.toByteArray())
    }
}

/** 「文件」里选的一篇文稿（系统已经拷了一份到应用里）。 */
private class DocumentFile(private val url: NSURL) : PickedFile {
    override val name: String get() = url.lastPathComponent ?: "未命名文章"

    override suspend fun read(maxBytes: Int): PickedContent = withContext(Dispatchers.IO) {
        val data = NSData.dataWithContentsOfURL(url)
        when {
            data == null -> PickedContent.Unreadable
            data.length > maxBytes.toULong() -> PickedContent.TooLarge
            else -> PickedContent.Ready(data.toByteArray())
        }
    }
}
