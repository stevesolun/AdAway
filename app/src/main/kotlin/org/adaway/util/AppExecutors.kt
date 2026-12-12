/*
 * Copyright (C) 2017 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.adaway.util

import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * Global executor pools for the whole application. Keep disk, network and package scans
 * separate so slow requests and scans don't starve database work.
 *
 * Source: https://github.com/googlecodelabs/android-build-an-app-architecture-components/blob/7364e9013419952b00aa582553aa1466c1a1dede/app/src/main/java/com/example/android/sunshine/AppExecutors.java
 */
class AppExecutors private constructor(
    private val diskIO: Executor,
    private val networkIO: Executor,
    private val mainThread: Executor,
    private val packageScanIO: Executor,
    private val checkIO: ExecutorService,
    private val downloadIO: ExecutorService,
    private val parseCompute: ExecutorService,
) {
    fun diskIO(): Executor = diskIO
    fun networkIO(): Executor = networkIO
    fun mainThread(): Executor = mainThread
    fun packageScanIO(): Executor = packageScanIO

    /** Reused across source updates for HEAD requests, downloads and parsing respectively. */
    fun checkIO(): ExecutorService = checkIO
    fun downloadIO(): ExecutorService = downloadIO
    fun parseCompute(): ExecutorService = parseCompute

    private class MainThreadExecutor : Executor {
        private val mainThreadHandler = Handler(Looper.getMainLooper())

        override fun execute(command: Runnable) {
            mainThreadHandler.post(command)
        }
    }

    companion object {
        private val CPU_CORES = Runtime.getRuntime().availableProcessors()
        // HEAD requests are I/O bound and can use more workers than downloads.
        private val CHECK_PARALLELISM = (CPU_CORES * 8).coerceIn(32, 64)
        private val DOWNLOAD_PARALLELISM = (CPU_CORES * 4).coerceIn(12, 32)
        private val PARSE_PARALLELISM = when (Runtime.getRuntime().maxMemory() / (1024 * 1024)) {
            in 0L until 128L -> 2
            in 128L until 256L -> 4
            in 256L until 512L -> 6
            else -> 8
        }

        // Publish one set of pools lazily; reading the limits alone must not need a Looper.
        private val shared by lazy {
            AppExecutors(
                diskIO = Executors.newSingleThreadExecutor(),
                networkIO = Executors.newFixedThreadPool(3),
                mainThread = MainThreadExecutor(),
                packageScanIO = Executors.newSingleThreadExecutor(
                    worker("PackageScanWorker", Thread.NORM_PRIORITY - 1)
                ),
                checkIO = Executors.newFixedThreadPool(
                    CHECK_PARALLELISM, worker("CheckWorker", Thread.NORM_PRIORITY + 1)
                ),
                downloadIO = Executors.newFixedThreadPool(
                    DOWNLOAD_PARALLELISM, worker("DownloadWorker", Thread.NORM_PRIORITY + 1)
                ),
                parseCompute = Executors.newFixedThreadPool(
                    PARSE_PARALLELISM + 1, worker("ParseWorker", Thread.NORM_PRIORITY)
                ),
            )
        }

        private fun worker(name: String, priority: Int) = ThreadFactory { task ->
            Thread(task, name).apply { this.priority = priority }
        }

        @JvmStatic
        fun getInstance(): AppExecutors = shared

        @JvmStatic
        fun getCheckParallelism(): Int = CHECK_PARALLELISM

        @JvmStatic
        fun getDownloadParallelism(): Int = DOWNLOAD_PARALLELISM

        @JvmStatic
        fun getParseParallelism(): Int = PARSE_PARALLELISM
    }
}
