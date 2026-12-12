package org.adaway.model.adblocking

import android.content.Context

/**
 * Inert model used when no ad blocking method is selected.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class UndefinedBlockModel(context: Context) : AdBlockModel(context) {
    override fun getMethod(): AdBlockMethod = AdBlockMethod.UNDEFINED

    override fun apply() = Unit

    override fun revert() = Unit

    override fun isRecordingLogs(): Boolean = false

    override fun setRecordingLogs(recording: Boolean) = Unit

    override fun getLogs(): List<String> = emptyList()

    override fun clearLogs() = Unit
}
