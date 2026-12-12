package org.adaway.model.source

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.adaway.model.error.HostError
import org.adaway.model.error.HostErrorException

/** Owns the complete update/apply lifetime, independently of parser progress. */
class SourceOperationCoordinator {
    private val busy = MutableLiveData(false)
    private var owner: Lease? = null

    fun getBusy(): LiveData<Boolean> = busy

    @get:Synchronized
    val isBusy: Boolean get() = owner != null

    // Existing Kotlin callers use both the Java property and the explicit method.
    @JvmSynthetic
    @JvmName("isBusyCompat")
    fun isBusy(): Boolean = isBusy

    /** Nonblocking and deliberately non-reentrant, including on the owning thread. */
    @Synchronized
    fun tryAcquire(): Lease? {
        if (owner != null) return null
        val lease = Lease()
        owner = lease
        busy.postValue(true)
        return lease
    }

    @Throws(HostErrorException::class)
    fun acquire(): Lease = tryAcquire() ?: throw HostErrorException(HostError.UPDATE_IN_PROGRESS)

    inner class Lease internal constructor() : AutoCloseable {
        override fun close() {
            synchronized(this@SourceOperationCoordinator) {
                // A repeated close must not release a subsequent owner's operation.
                if (owner === this) {
                    owner = null
                    busy.postValue(false)
                }
            }
        }
    }
}
