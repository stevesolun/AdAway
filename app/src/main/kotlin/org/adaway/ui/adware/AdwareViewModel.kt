package org.adaway.ui.adware

import android.app.Application
import androidx.annotation.MainThread
import androidx.lifecycle.AndroidViewModel

/**
 * Activity-scoped adware scan results.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class AdwareViewModel internal constructor(
    application: Application,
    private val adware: AdwareLiveData,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, AdwareLiveData(application))

    @MainThread
    open fun refreshAdware() = adware.refresh()

    open fun getAdware(): AdwareLiveData = adware
}
