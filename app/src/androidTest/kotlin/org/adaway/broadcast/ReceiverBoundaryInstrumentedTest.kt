package org.adaway.broadcast

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.adaway.model.adblocking.AdBlockModel
import org.adaway.model.source.SourceOperationCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReceiverBoundaryInstrumentedTest {
    @Test
    @Throws(PackageManager.NameNotFoundException::class)
    fun installedBootAndPackageReplacementReceiversAreNotExported() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (receiver in listOf(BootReceiver::class.java, UpdateReceiver::class.java)) {
            val info = context.packageManager.getReceiverInfo(ComponentName(context, receiver), 0)
            assertFalse(receiver.name, info.exported)
        }
    }

    @Test
    fun unrelatedIntentsAreIgnoredBeforeApplicationOrPreferenceLookup() {
        val unused = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getApplicationContext(): Context =
                throw AssertionError("An unrelated broadcast must not reach update handling.")

            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                throw AssertionError("An unrelated broadcast must not check VPN preferences.")
        }
        val receiver = UpdateReceiver()
        receiver.onReceive(unused, null)
        receiver.onReceive(unused, Intent())
        receiver.onReceive(unused, Intent(Intent.ACTION_BOOT_COMPLETED))
        receiver.onReceive(unused, Intent(Intent.ACTION_PACKAGE_REPLACED))
    }

    @Test
    fun fallbackIsOnlyUsedForAnAbsentCommand() {
        assertEquals(Command.STOP, Command.readFromIntent(null, Command.STOP))
        val intent = Intent(CommandReceiver.SEND_COMMAND_ACTION).putExtra("unrelated", true)
        assertEquals(Command.STOP, Command.readFromIntent(intent, Command.STOP))
        intent.putExtra("COMMAND", null as String?)
        assertEquals(Command.UNKNOWN, Command.readFromIntent(intent, Command.STOP))
        intent.putExtra("COMMAND", "start")
        assertEquals(Command.UNKNOWN, Command.readFromIntent(intent, Command.STOP))
        Command.START.appendToIntent(intent)
        assertEquals("START", intent.getStringExtra("COMMAND"))
        assertEquals(Command.START, Command.readFromIntent(intent, Command.STOP))
    }

    @Test
    fun modelLookupErrorReleasesLeaseBeforeDispatch() {
        val operations = SourceOperationCoordinator()
        val failure = AssertionError("test model lookup failure")
        val receiver = object : CommandReceiver() {
            override fun getSourceOperations(context: Context) = operations

            override fun getModel(context: Context): AdBlockModel {
                assertTrue(operations.isBusy)
                throw failure
            }
        }
        val intent = Intent(CommandReceiver.SEND_COMMAND_ACTION)
        Command.START.appendToIntent(intent)

        val thrown = assertThrows(AssertionError::class.java) {
            receiver.onReceive(ApplicationProvider.getApplicationContext(), intent)
        }
        assertSame(failure, thrown)
        assertFalse(operations.isBusy)
    }
}
