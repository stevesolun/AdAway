package org.adaway.ui.update

import android.content.Context
import androidx.annotation.StringRes
import org.adaway.R
import org.adaway.model.update.UpdateModel.InstallState

/** The authorization/installer phase, independent of DownloadManager's byte count. */
internal class InstallDownloadStatus(val state: InstallState) : DownloadStatus {
    fun canRetry(): Boolean = !state.isBusy() && state != InstallState.IDLE

    @StringRes
    fun actionLabel(): Int = if (state.requiresCheck() || state == InstallState.PERMISSION_REQUIRED) {
        R.string.update_check_again_button
    } else {
        R.string.update_retry_button
    }

    override fun getProgress(): Int = 0

    override fun format(context: Context): String {
        val label = when (state) {
            InstallState.DOWNLOADING -> R.string.update_downloading_label
            InstallState.VERIFYING -> R.string.update_verifying_label
            InstallState.PERMISSION_REQUIRED, InstallState.PERMISSION_DENIED -> R.string.update_permission_required_label
            InstallState.INSTALLER_OPENED -> R.string.update_installer_opened_label
            InstallState.DOWNLOAD_FAILED -> R.string.update_download_failed_label
            InstallState.VERIFICATION_FAILED -> R.string.update_verification_failed_label
            InstallState.INSTALL_FAILED -> R.string.update_install_failed_label
            InstallState.METADATA_EXPIRED -> R.string.update_metadata_expired_label
            InstallState.CHECKING -> R.string.update_checking_label
            InstallState.STABLE_FEED_UNAVAILABLE -> R.string.update_stable_unavailable_label
            InstallState.IDLE, InstallState.CHECK_FAILED -> R.string.update_unavailable_header
        }
        return context.getString(label)
    }
}
