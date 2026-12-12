package io.sentry.android.core

import android.content.Context
import io.sentry.Sentry
import io.sentry.SentryOptions

open class SentryAndroid {
    companion object {
        @JvmStatic
        fun init(context: Context?, options: Sentry.OptionsConfiguration<SentryOptions>?) = Unit
    }
}
