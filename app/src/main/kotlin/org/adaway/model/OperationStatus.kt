package org.adaway.model

import android.content.Context
import androidx.annotation.StringRes
import java.util.concurrent.atomic.AtomicLong

/** Retain operation details without retaining the locale of the publishing thread. */
class OperationStatus(
    @param:StringRes @field:StringRes private val message: Int,
    vararg arguments: Any?,
) {
    internal val sequence = nextSequence.incrementAndGet()

    // Java callers may reuse the array after publishing the status.
    private val arguments = arguments.copyOf()

    fun resolve(context: Context): String = context.getString(message, *arguments)

    private companion object {
        val nextSequence = AtomicLong()
    }
}
