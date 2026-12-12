package org.adaway.model.vpn

import android.content.Context
import android.net.VpnService
import android.util.LruCache
import org.adaway.R
import org.adaway.db.AppDatabase
import org.adaway.db.dao.HostEntryDao
import org.adaway.db.entity.HostEntry
import org.adaway.model.adblocking.AdBlockMethod
import org.adaway.model.adblocking.AdBlockModel
import org.adaway.model.error.HostError.DISABLE_VPN_FAIL
import org.adaway.model.error.HostError.ENABLE_VPN_FAIL
import org.adaway.model.error.HostError.VPN_PERMISSION_REQUIRED
import org.adaway.model.error.HostErrorException
import org.adaway.vpn.VpnServiceControls

/**
 * Model for VPN service configuration.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class VpnModel internal constructor(
    context: Context,
    private val hostEntryDao: HostEntryDao,
) : AdBlockModel(context) {
    @Volatile
    private var blockCache = createRulesCache()
    private val logs = LinkedHashSet<String>()

    @Volatile
    private var recordingLogs = false

    constructor(context: Context) : this(context, AppDatabase.getInstance(context).hostEntryDao())

    init {
        applied.postValue(VpnServiceControls.isRunning(context))
    }

    override fun getMethod(): AdBlockMethod = AdBlockMethod.VPN

    @Throws(HostErrorException::class)
    override fun apply() {
        invalidateRulesCache()
        val started = try {
            if (VpnService.prepare(context) != null) {
                applied.postValue(false)
                throw HostErrorException(VPN_PERMISSION_REQUIRED)
            }
            VpnServiceControls.start(context)
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
        applied.postValue(started)
        if (!started) throw HostErrorException(ENABLE_VPN_FAIL)
        setState(R.string.status_vpn_configuration_updated)
    }

    @Throws(HostErrorException::class)
    override fun applyAfterBackgroundRefresh(): Boolean {
        invalidateRulesCache()
        return super.applyAfterBackgroundRefresh()
    }

    /** Clear cached rule lookups after the runtime rule table changes. */
    open fun invalidateRulesCache() {
        // LruCache.create runs outside its lock. Retire the entire cache so an in-flight
        // lookup can only publish into its old cache, without blocking on database I/O.
        blockCache = createRulesCache()
    }

    private fun createRulesCache(): LruCache<String, HostEntry> =
        object : LruCache<String, HostEntry>(4 * 1024) {
            override fun create(key: String): HostEntry? = hostEntryDao.resolveEntry(key)
        }

    @Throws(HostErrorException::class)
    override fun revert() {
        try {
            VpnServiceControls.stop(context)
        } catch (error: SecurityException) {
            throw HostErrorException(DISABLE_VPN_FAIL, error)
        } catch (error: IllegalStateException) {
            throw HostErrorException(DISABLE_VPN_FAIL, error)
        }
        applied.postValue(false)
    }

    override fun isRecordingLogs(): Boolean = recordingLogs

    override fun setRecordingLogs(recording: Boolean) {
        synchronized(logs) {
            recordingLogs = recording
        }
    }

    override fun getLogs(): MutableList<String> = synchronized(logs) { ArrayList(logs) }

    override fun clearLogs() {
        synchronized(logs) { logs.clear() }
    }

    open fun getEntry(host: String): HostEntry? {
        val cache = blockCache
        if (recordingLogs) {
            synchronized(logs) {
                // Pause/clear may have completed while this lookup was waiting.
                if (recordingLogs && logs.add(host) && logs.size > MAX_LOG_ENTRIES) {
                    logs.remove(logs.first())
                }
            }
        }
        return cache[host]
    }

    private companion object {
        private const val MAX_LOG_ENTRIES = 1_000
    }
}
