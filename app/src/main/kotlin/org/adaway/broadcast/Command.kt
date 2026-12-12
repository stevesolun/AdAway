package org.adaway.broadcast

import android.content.Intent
import timber.log.Timber

/**
 * Commands handled by [CommandReceiver].
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
enum class Command {
    /** Start ad-blocking. */
    START,

    /** Stop ad-blocking. */
    STOP,

    /** Unknown command. */
    UNKNOWN;

    fun appendToIntent(intent: Intent) {
        intent.putExtra(INTENT_EXTRA_COMMAND, name)
    }

    companion object {
        private const val INTENT_EXTRA_COMMAND = "COMMAND"

        /** Use the fallback only when no command was supplied, never for an invalid command. */
        @JvmStatic
        @JvmOverloads
        fun readFromIntent(intent: Intent?, fallback: Command = UNKNOWN): Command {
            if (intent == null || !intent.hasExtra(INTENT_EXTRA_COMMAND)) return fallback

            val commandName = intent.getStringExtra(INTENT_EXTRA_COMMAND) ?: return UNKNOWN
            return try {
                valueOf(commandName)
            } catch (_: IllegalArgumentException) {
                Timber.w("Failed to read command named %s.", commandName)
                UNKNOWN
            }
        }
    }
}
