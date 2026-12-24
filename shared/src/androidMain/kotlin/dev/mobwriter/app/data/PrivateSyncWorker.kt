package dev.mobwriter.app.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.mobwriter.app.core.sync.SyncError
import dev.mobwriter.app.platform.AndroidPlatform
import java.util.concurrent.TimeUnit

/** 有网时在后台同步一次私密文稿。类名和包名不能改：WorkManager 按类名恢复任务。 */
class PrivateSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val platform = AndroidPlatform.shared(applicationContext)
        val account = try {
            PrivateAccountStore(platform).load()
        } catch (e: IllegalStateException) {
            platform.toast(e.message ?: "无法打开加密的账号存储，请重试。")
            return Result.failure()
        } ?: return Result.success()
        return try {
            PrivateLibrary.open(platform).sync(account)
            Result.success()
        } catch (e: SyncError) {
            if (e.status in 400..499 && e.status != 429) Result.failure() else Result.retry()
        } catch (e: java.io.IOException) {
            Result.retry()
        }
    }

    companion object {
        fun schedule(context: Context) {
            val work = OneTimeWorkRequestBuilder<PrivateSyncWorker>()
                .setInitialDelay(2, TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("private-sync", ExistingWorkPolicy.KEEP, work)
        }
    }
}
