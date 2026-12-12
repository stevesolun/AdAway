package org.adaway.model.adblocking

import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.adaway.R
import org.adaway.model.OperationStatus
import org.adaway.model.error.HostErrorException
import org.adaway.model.root.RootModel
import org.adaway.model.vpn.VpnModel
import org.adaway.vpn.VpnServiceControls
import timber.log.Timber

/**
 * Base model for all ad blocking methods.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
abstract class AdBlockModel protected constructor(
    @JvmField protected val context: Context,
) {
    private val state = MutableLiveData<OperationStatus>()

    /** Unset until the implementation reports whether protection is applied. */
    @JvmField
    protected val applied = MutableLiveData<Boolean>()

    abstract fun getMethod(): AdBlockMethod

    open fun isApplied(): LiveData<Boolean> = applied

    @Throws(HostErrorException::class)
    abstract fun apply()

    /** After SourceModel publishes refreshed rules, report whether protection uses them. */
    @Throws(HostErrorException::class)
    open fun applyAfterBackgroundRefresh(): Boolean = when (getMethod()) {
        AdBlockMethod.UNDEFINED -> false
        AdBlockMethod.ROOT -> {
            apply()
            true
        }
        AdBlockMethod.VPN -> {
            // Never prepare or start a VPN just to refresh those rows.
            setState(R.string.status_filter_rules_updated)
            VpnServiceControls.isTunnelEstablished(context)
        }
    }

    @Throws(HostErrorException::class)
    abstract fun revert()

    open fun getState(): LiveData<OperationStatus> = state

    protected open fun setState(@StringRes stateResId: Int, vararg details: Any?) {
        val status = OperationStatus(stateResId, *details)
        Timber.d("%s", status.resolve(context))
        state.postValue(status)
    }

    abstract fun isRecordingLogs(): Boolean

    abstract fun setRecordingLogs(recording: Boolean)

    /** Unique log entries, oldest first. */
    abstract fun getLogs(): List<String>

    abstract fun clearLogs()

    companion object {
        @JvmStatic
        fun build(context: Context, method: AdBlockMethod): AdBlockModel = when (method) {
            AdBlockMethod.ROOT -> RootModel(context)
            AdBlockMethod.VPN -> VpnModel(context)
            AdBlockMethod.UNDEFINED -> UndefinedBlockModel(context)
        }
    }
}
