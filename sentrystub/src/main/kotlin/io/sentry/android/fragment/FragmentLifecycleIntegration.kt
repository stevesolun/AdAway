package io.sentry.android.fragment

import android.app.Application
import io.sentry.Integration

open class FragmentLifecycleIntegration(
    application: Application?,
    enableFragmentLifecycleBreadcrumbs: Boolean,
    enableAutoFragmentLifecycleTracing: Boolean
) : Integration
