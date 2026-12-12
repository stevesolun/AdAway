package io.sentry.android.timber

import io.sentry.Integration
import io.sentry.SentryLevel
import io.sentry.SentryLogLevel

open class SentryTimberIntegration(
    minEventLevel: SentryLevel?,
    minBreadcrumbLevel: SentryLevel?,
    minLogLevel: SentryLogLevel?
) : Integration
