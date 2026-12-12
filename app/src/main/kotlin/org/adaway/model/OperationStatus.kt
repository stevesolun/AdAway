package org.adaway.model

import android.content.Context
import androidx.annotation.StringRes

/** Retain operation details without retaining the locale of the publishing thread. */
class OperationStatus(
    @param:StringRes @field:StringRes private val message: Int,
    vararg arguments: Any?,
) {
    // Java callers may reuse the array after publishing the status.
    private val arguments = arguments.copyOf()

    fun resolve(context: Context): String = context.getString(message, *arguments)
}
