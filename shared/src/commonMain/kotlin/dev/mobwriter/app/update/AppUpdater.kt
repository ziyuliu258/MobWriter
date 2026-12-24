package dev.mobwriter.app.update

import dev.mobwriter.app.core.github.KtorTransport
import dev.mobwriter.app.core.update.AppUpdate
import dev.mobwriter.app.core.update.ReleaseLookup
import dev.mobwriter.app.core.update.UpdateChoice
import dev.mobwriter.app.platform.AppPlatform

data class InstalledVersion(val code: Int, val name: String)

/** 查新版本的规则在公共层；下载和安装交给 [AppPlatform.installer]，没有的端只打开发布页。 */
internal class AppUpdater(
    private val platform: AppPlatform,
    private val lookup: ReleaseLookup = ReleaseLookup(KtorTransport()),
) {
    val installsInApp: Boolean get() = platform.installer != null

    fun installedVersion(): InstalledVersion = InstalledVersion(platform.build.versionCode, platform.build.versionName)

    fun releasesPage(owner: String, repo: String): String? =
        if (AppUpdate.isRepositorySlug(owner) && AppUpdate.isRepositorySlug(repo)) {
            AppUpdate.releasesPage(owner, repo)
        } else {
            null
        }

    suspend fun check(owner: String, repo: String, versionCode: Int, versionName: String): UpdateChoice {
        val release = lookup.latest(owner, repo)
        return AppUpdate.choose(versionCode, versionName, release, lookup.manifest(release))
    }

    fun canInstallPackages(): Boolean = platform.installer?.canInstallPackages() == true

    fun openInstallPermissionSettings(): Boolean = platform.installer?.openInstallPermissionSettings() == true

    /** 下载并交给系统安装器。交不出去返回 false，下载出错抛异常。 */
    suspend fun downloadAndInstall(choice: UpdateChoice.Install, onProgress: (Float) -> Unit): Boolean =
        platform.installer?.downloadAndInstall(choice, onProgress) == true

    fun openPage(url: String): Boolean = AppUpdate.isAllowedPageUrl(url) && platform.openUrl(url)
}
