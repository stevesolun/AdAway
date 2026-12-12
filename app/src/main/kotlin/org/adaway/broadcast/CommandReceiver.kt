package org.adaway.broadcast

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import org.adaway.AdAwayApplication
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.model.adblocking.AdBlockModel
import org.adaway.model.error.HostError
import org.adaway.model.error.HostErrorException
import org.adaway.model.source.SourceOperationCoordinator
import org.adaway.util.AppExecutors
import timber.log.Timber
import java.util.concurrent.Executor

/**
 * This broadcast receiver listens to commands from broadcast.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class CommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != SEND_COMMAND_ACTION) return
        val command = Command.readFromIntent(intent)
        if (command == Command.UNKNOWN) return

        Timber.d("CommandReceiver invoked with command %s", command)
        val lease = getSourceOperations(context).tryAcquire()
        if (lease == null) {
            showBusy(context)
            return
        }
        try {
            val adBlockModel = getModel(context)
            if (intent.getBooleanExtra(VPN_ONLY, false) && adBlockModel.getMethod() != VPN) {
                lease.close()
                return
            }
            getCommandExecutor().execute {
                try {
                    executeCommand(adBlockModel, command)
                } finally {
                    lease.close()
                }
            }
        } catch (exception: RuntimeException) {
            lease.close()
            throw exception
        } catch (error: Error) {
            lease.close()
            throw error
        }
    }

    protected open fun getSourceOperations(context: Context): SourceOperationCoordinator =
        (context.applicationContext as AdAwayApplication).sourceOperations

    protected open fun getModel(context: Context): AdBlockModel =
        (context.applicationContext as AdAwayApplication).getAdBlockModel()

    protected open fun getCommandExecutor(): Executor = AppExecutors.getInstance().diskIO()

    protected open fun showBusy(context: Context) {
        Toast.makeText(
            context.applicationContext,
            HostError.UPDATE_IN_PROGRESS.messageKey,
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun executeCommand(adBlockModel: AdBlockModel, command: Command) {
        try {
            Timber.d("executeCommand: %s", command)
            when (command) {
                Command.START -> {
                    Timber.d("Calling adBlockModel.apply()")
                    adBlockModel.apply()
                }
                Command.STOP -> {
                    Timber.d("Calling adBlockModel.revert()")
                    adBlockModel.revert()
                }
                Command.UNKNOWN -> Timber.d("Failed to run an unsupported command.")
            }
        } catch (e: HostErrorException) {
            Timber.d(e, "Failed to apply ad block command %s.", command)
        }
    }

    companion object {
        /** Action for sending a [Command] to the application. */
        const val SEND_COMMAND_ACTION = "org.adaway.action.SEND_COMMAND"
        internal const val VPN_ONLY = "org.adaway.extra.VPN_ONLY"
    }
}
