package org.adaway.model.error

import androidx.annotation.StringRes
import org.adaway.R

/**
 * Host errors and their localized message and detail resources.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
enum class HostError(
    @get:JvmSynthetic @get:JvmName("getMessageKeyCompat")
    @param:StringRes @field:StringRes @get:StringRes val messageKey: Int,
    @param:StringRes @field:StringRes private val detailsKey: Int,
) {
    // Source model errors
    NO_CONNECTION(R.string.error_no_connection_message, R.string.error_no_connection_details),
    DOWNLOAD_FAILED(R.string.error_download_failed_message, R.string.error_download_failed_details),
    UPDATE_IN_PROGRESS(
        R.string.error_update_in_progress_message,
        R.string.error_update_in_progress_details,
    ),

    // Host installation errors
    PRIVATE_FILE_FAILED(R.string.error_private_file_failed_message, R.string.error_private_file_failed_details),
    NOT_ENOUGH_SPACE(R.string.error_not_enough_space_message, R.string.error_not_enough_space_details),
    COPY_FAIL(R.string.error_copy_failed_message, R.string.error_copy_failed_details),
    REVERT_FAIL(R.string.error_revert_failed_message, R.string.error_revert_failed_details),

    // VPN errors
    VPN_PERMISSION_REQUIRED(R.string.notification_configuration_vpn_permission, R.string.error_enable_vpn_failed_details),
    ENABLE_VPN_FAIL(R.string.error_enable_vpn_failed_message, R.string.error_enable_vpn_failed_details),
    DISABLE_VPN_FAIL(R.string.error_disable_vpn_failed_message, R.string.error_disable_vpn_failed_details);

    @StringRes
    fun getMessageKey(): Int = messageKey

    @StringRes
    fun getDetailsKey(): Int = detailsKey
}
