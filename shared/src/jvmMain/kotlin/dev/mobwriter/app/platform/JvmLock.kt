package dev.mobwriter.app.platform

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal actual fun newLock(): Lock = object : Lock {
    private val lock = ReentrantLock()
    override fun <T> withLock(block: () -> T): T = lock.withLock(block)
}
