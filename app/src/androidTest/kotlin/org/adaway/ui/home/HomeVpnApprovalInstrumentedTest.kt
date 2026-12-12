package org.adaway.ui.home

import android.os.Bundle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateViewModelFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.adaway.AdAwayApplication
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeVpnApprovalInstrumentedTest {
    @Test
    fun restoringTaskWithNewViewModelRequiresANewEnableTap() {
        val app = ApplicationProvider.getApplicationContext<AdAwayApplication>()
        val method = PreferenceHelper.getAdBlockMethod(app)
        try {
            PreferenceHelper.setAbBlockMethod(app, VPN)
            app.getSourceOperations().acquire().use { lease ->
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    val snapshot = Bundle()
                    HomeTask(null).use { task ->
                        val model = task.model(app)
                        model.setVpnConsentPending(true)
                        model.onVpnConsentResult(true)
                        assertTrue(model.hasAuthorizedVpnEnableRequest())
                        task.registry.performSave(snapshot)
                    }

                    HomeTask(snapshot).use { task ->
                        val restored = task.model(app)
                        // Check before releasing the lease so even a regression cannot start a VPN.
                        assertFalse(restored.hasAuthorizedVpnEnableRequest())
                        lease.close()
                        restored.resumeDeferredOperations()
                        assertTrue(restored.canChangeProtection())
                        assertFalse(restored.getPending().value == true)
                    }
                }
            }
        } finally {
            PreferenceHelper.setAbBlockMethod(app, method)
        }
    }

    // Unlike ActivityScenario.recreate(), restoration after process death has a fresh store.
    private class HomeTask(saved: Bundle?) : SavedStateRegistryOwner, ViewModelStoreOwner, AutoCloseable {
        override val lifecycle = LifecycleRegistry(this)
        override val viewModelStore = ViewModelStore()
        val registry = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = registry.savedStateRegistry

        init {
            registry.performRestore(saved)
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }

        fun model(app: AdAwayApplication): HomeViewModel =
            ViewModelProvider(this, SavedStateViewModelFactory(app, this))[HomeViewModel::class.java]

        override fun close() {
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            viewModelStore.clear()
        }
    }
}
