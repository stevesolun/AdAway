package io.sentry

/**
 * No-op API for builds without crash reporting. Never retain messages, execute callbacks,
 * create a client, or send network requests.
 */
open class Sentry {
    companion object {
        const val STUB = true

        @JvmStatic
        fun configureScope(callback: ScopeCallback?) = Unit
    }

    fun interface OptionsConfiguration<T : SentryOptions> {
        fun configure(options: T)
    }
}

interface Integration

fun interface ScopeCallback {
    fun run(scope: Scope)
}

open class Scope {
    open fun addBreadcrumb(breadcrumb: Breadcrumb?) = Unit
}

open class SentryOptions {
    open fun addIntegration(integration: Integration?) = Unit
}

open class Breadcrumb {
    open fun setMessage(message: String?) = Unit
    open fun setLevel(info: SentryLevel?) = Unit
}

enum class SentryLevel { INFO, WARNING, ERROR }
enum class SentryLogLevel { TRACE, DEBUG, INFO, WARN, ERROR, FATAL }
