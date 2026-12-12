package org.adaway.model.source

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import org.adaway.R

/**
 * Display groups for hosts sources. Category defaults are distinct from catalog presets.
 *
 * @author AdAway Contributors
 */
enum class FilterListCategory(
    @param:StringRes private val labelResId: Int,
    @param:StringRes private val descriptionResId: Int,
    @param:DrawableRes private val iconResId: Int,
    private val enabledByDefault: Boolean = false,
    private val mayBreakServices: Boolean = false,
) {
    USER(
        R.string.filter_category_user, R.string.filter_category_user_desc,
        R.drawable.ic_category_user, enabledByDefault = true,
    ),
    ADS(
        R.string.filter_category_ads, R.string.filter_category_ads_desc,
        R.drawable.ic_category_ads, enabledByDefault = true,
    ),
    YOUTUBE(
        R.string.filter_category_youtube, R.string.filter_category_youtube_desc,
        R.drawable.ic_category_youtube,
    ),
    PRIVACY(
        R.string.filter_category_privacy, R.string.filter_category_privacy_desc,
        R.drawable.ic_category_privacy,
    ),
    MALWARE(
        R.string.filter_category_malware, R.string.filter_category_malware_desc,
        R.drawable.ic_category_malware, enabledByDefault = true,
    ),
    CRYPTO(
        R.string.filter_category_crypto, R.string.filter_category_crypto_desc,
        R.drawable.ic_category_crypto,
    ),
    SOCIAL(
        R.string.filter_category_social, R.string.filter_category_social_desc,
        R.drawable.ic_category_social, mayBreakServices = true,
    ),
    DEVICE(
        R.string.filter_category_device, R.string.filter_category_device_desc,
        R.drawable.ic_category_device, mayBreakServices = true,
    ),
    SERVICE(
        R.string.filter_category_service, R.string.filter_category_service_desc,
        R.drawable.ic_category_service, mayBreakServices = true,
    ),
    ANNOYANCES(
        R.string.filter_category_annoyances, R.string.filter_category_annoyances_desc,
        R.drawable.ic_category_annoyances,
    ),
    REGIONAL(
        R.string.filter_category_regional, R.string.filter_category_regional_desc,
        R.drawable.ic_category_regional,
    ),
    FILTERLISTS(
        R.string.filter_category_filterlists, R.string.filter_category_filterlists_desc,
        R.drawable.ic_category_custom,
    ),
    CUSTOM(
        R.string.filter_category_custom, R.string.filter_category_custom_desc,
        R.drawable.ic_category_custom,
    );

    @StringRes
    fun getLabelResId(): Int = labelResId

    @StringRes
    fun getDescriptionResId(): Int = descriptionResId

    @DrawableRes
    fun getIconResId(): Int = iconResId

    fun isEnabledByDefault(): Boolean = enabledByDefault

    /** Show a warning before enabling categories that can disrupt common services. */
    fun mayBreakServices(): Boolean = mayBreakServices
}
