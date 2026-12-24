package dev.mobwriter.app.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** 读写文件和发请求用的调度器。Web 只有一个线程，退回 Default。 */
expect val IoDispatcher: CoroutineDispatcher

/** 随机 UUID 的标准写法，等价于 `java.util.UUID.randomUUID().toString()`。 */
@OptIn(ExperimentalUuidApi::class)
fun newId(): String = Uuid.random().toString()
