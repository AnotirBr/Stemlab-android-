package com.anotir.stemlab.dsp

import java.io.Closeable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Runs up to [parallelism] model inferences at once. Mobile CPUs rarely keep all cores busy inside a
 * single inference, so two chunks on half the threads each finish sooner than one chunk on all of them.
 * With parallelism 1 everything runs inline on the caller's thread.
 */
class InferencePool(val parallelism: Int) : Closeable {
    private val executor: ExecutorService? =
        if (parallelism > 1) Executors.newFixedThreadPool(parallelism) { r -> Thread(r, "stemlab-infer").apply { isDaemon = true } } else null

    /** Runs every task and waits for all of them; the first failure is rethrown unwrapped. */
    fun runAll(tasks: List<() -> Unit>) {
        if (executor == null || tasks.size <= 1) {
            tasks.forEach { it() }
            return
        }
        val futures = tasks.map { task -> executor.submit { task() } }
        try {
            futures.forEach { it.get() }
        } catch (e: ExecutionException) {
            futures.forEach { it.cancel(true) }
            throw e.cause ?: e
        }
    }

    override fun close() {
        executor?.shutdownNow()
    }
}
