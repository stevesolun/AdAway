package org.adaway.ui.onboarding

import android.content.Context
import androidx.annotation.MainThread
import androidx.lifecycle.ViewModel
import org.adaway.util.AppExecutors
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier

/** Owns one onboarding download attempt across Home activity recreation. */
class InitialSourcesViewModel : ViewModel() {
    private var started = false

    @MainThread
    fun initialize(context: Context, update: Runnable) {
        initialize(context, update, {}, {})
    }

    @MainThread
    fun initialize(context: Context, update: Runnable, onStarted: Runnable, onFinished: Runnable) {
        val applicationContext = context.applicationContext
        val executors = AppExecutors.getInstance()
        initialize(
            executors.diskIO(),
            executors.mainThread(),
            { DefaultListsSubscriber.prepareInitialSources(applicationContext) },
            update,
            onStarted,
            onFinished,
        )
    }

    @MainThread
    @JvmName("initialize")
    internal fun initialize(
        diskExecutor: Executor,
        mainExecutor: Executor,
        prepareSources: BooleanSupplier,
        update: Runnable,
    ) {
        initialize(diskExecutor, mainExecutor, prepareSources, update, {}, {})
    }

    @MainThread
    @JvmName("initialize")
    internal fun initialize(
        diskExecutor: Executor,
        mainExecutor: Executor,
        prepareSources: BooleanSupplier,
        update: Runnable,
        onStarted: Runnable,
        onFinished: Runnable,
    ) {
        if (started) return
        // Guard the attempt, not success. A later launch can still retry.
        started = true
        val finished = AtomicBoolean()
        val finishOnce = Runnable {
            if (finished.compareAndSet(false, true)) onFinished.run()
        }
        try {
            onStarted.run()
            diskExecutor.execute {
                val needsUpdate = try {
                    prepareSources.getAsBoolean()
                } catch (exception: RuntimeException) {
                    mainExecutor.execute(finishOnce)
                    throw exception
                }
                mainExecutor.execute {
                    try {
                        if (needsUpdate) update.run()
                    } finally {
                        finishOnce.run()
                    }
                }
            }
        } catch (exception: RuntimeException) {
            finishOnce.run()
            throw exception
        }
    }
}
