package org.adaway.tile

import android.service.quicksettings.Tile.STATE_ACTIVE
import android.service.quicksettings.Tile.STATE_INACTIVE
import android.service.quicksettings.Tile.STATE_UNAVAILABLE
import android.service.quicksettings.TileService
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import org.adaway.AdAwayApplication
import org.adaway.model.adblocking.AdBlockModel
import org.adaway.model.error.HostErrorException
import org.adaway.model.source.SourceOperationCoordinator
import org.adaway.model.vpn.VpnModel
import org.adaway.ui.home.VpnLeakStatusObserver
import org.adaway.util.AppExecutors
import org.adaway.vpn.VpnServiceControls
import timber.log.Timber
import java.util.concurrent.Executor

/**
 * This class is a [TileService] to toggle ad-blocking.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class AdBlockingTileService : TileService() {
    private val appliedObserver = Observer<Boolean?> { updateTile() }
    private val busyObserver = Observer<Boolean> { updateTile() }
    private var observedApplied: LiveData<Boolean>? = null
    private var observedBusy: LiveData<Boolean>? = null
    private var vpnObserver: VpnLeakStatusObserver? = null

    override fun onTileAdded() {
        updateTile()
    }

    override fun onStartListening() {
        stopObserving()
        val model = getModel()
        if (model is VpnModel) {
            vpnObserver = VpnLeakStatusObserver(this, ::updateTile).also { it.start() }
        }
        observedApplied = model.isApplied()
        observedBusy = getSourceOperations().getBusy()
        observedApplied?.observeForever(appliedObserver)
        observedBusy?.observeForever(busyObserver)
    }

    override fun onStopListening() {
        stopObserving()
    }

    override fun onDestroy() {
        stopObserving()
        super.onDestroy()
    }

    private fun stopObserving() {
        vpnObserver?.stop()
        vpnObserver = null
        observedApplied?.removeObserver(appliedObserver)
        observedApplied = null
        observedBusy?.removeObserver(busyObserver)
        observedBusy = null
    }

    override fun onClick() {
        // Claim synchronously: queued clicks must not outlive a conflicting update.
        val lease = getSourceOperations().tryAcquire()
        if (lease == null) {
            updateTile()
            return
        }
        try {
            updateTile()
            getCommandExecutor().execute { toggleAdBlocking(lease) }
        } catch (exception: RuntimeException) {
            lease.close()
            updateTile()
            throw exception
        } catch (error: Error) {
            lease.close()
            updateTile()
            throw error
        }
    }

    private fun updateTile() {
        publishTileState(getTileState())
    }

    protected open fun getTileState(): Int {
        if (getSourceOperations().isBusy) return STATE_UNAVAILABLE
        return if (enabled(getModel())) STATE_ACTIVE else STATE_INACTIVE
    }

    // Framework starts and VPN revocation don't pass through the model's apply/revert calls.
    private fun enabled(model: AdBlockModel): Boolean =
        if (model is VpnModel) VpnServiceControls.isEnabled(this) else model.isApplied().value == true

    protected open fun publishTileState(state: Int) {
        val tile = qsTile ?: return
        tile.state = state
        tile.updateTile()
    }

    private fun toggleAdBlocking(lease: SourceOperationCoordinator.Lease) {
        try {
            val model = getModel()
            if (enabled(model)) {
                model.revert()
            } else {
                model.apply()
            }
        } catch (e: HostErrorException) {
            Timber.w(e, "Failed to toggle ad-blocking.")
        } finally {
            lease.close()
        }
    }

    protected open fun getSourceOperations(): SourceOperationCoordinator =
        (application as AdAwayApplication).sourceOperations

    protected open fun getCommandExecutor(): Executor = AppExecutors.getInstance().diskIO()

    protected open fun getModel(): AdBlockModel = (application as AdAwayApplication).getAdBlockModel()
}
