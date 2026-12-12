package org.adaway.model.error

/**
 * Checked exception for a [HostError].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class HostErrorException : Exception {
    private val error: HostError

    // Only the single-argument Exception constructor permits a later initCause().
    constructor(error: HostError) : super("An host error ${error.name} occurred") {
        this.error = error
    }

    constructor(error: HostError, cause: Throwable?) : super("An host error ${error.name} occurred", cause) {
        this.error = error
    }

    open fun getError(): HostError = error
}
