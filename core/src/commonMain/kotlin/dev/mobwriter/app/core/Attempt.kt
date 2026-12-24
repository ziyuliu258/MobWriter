package dev.mobwriter.app.core

import kotlin.coroutines.cancellation.CancellationException

/** 包挂起调用用的 `runCatching`：取消照常向外抛，不当成失败吞掉。 */
internal inline fun <T> attempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Throwable) {
    Result.failure(error)
}
