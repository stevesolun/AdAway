/*
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * Contributions shall also be provided under any later versions of the
 * GPL.
 */
package org.adaway.model.adblocking

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.adaway.AdAwayApplication
import org.adaway.helper.PreferenceHelper
import org.adaway.model.adblocking.AdBlockMethod.ROOT
import org.adaway.model.adblocking.AdBlockMethod.UNDEFINED
import org.adaway.model.adblocking.AdBlockMethod.VPN
import org.adaway.model.root.RootModel
import org.adaway.model.vpn.VpnModel
import org.junit.After
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdBlockModelDispatchTest {
    private lateinit var application: AdAwayApplication
    private lateinit var originalMethod: AdBlockMethod

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        originalMethod = PreferenceHelper.getAdBlockMethod(application)
    }

    @After
    fun tearDown() {
        PreferenceHelper.setAbBlockMethod(application, originalMethod)
        application.getAdBlockModel()
    }

    private fun select(method: AdBlockMethod): AdBlockModel {
        PreferenceHelper.setAbBlockMethod(application, method)
        return application.getAdBlockModel()
    }

    @Test
    fun getAdBlockModelDispatchesUndefinedRootAndVpnMethods() {
        val undefinedModel = select(UNDEFINED)
        assertTrue(undefinedModel is UndefinedBlockModel)
        assertSame(UNDEFINED, undefinedModel.getMethod())

        val rootModel = select(ROOT)
        assertTrue(rootModel is RootModel)
        assertSame(ROOT, rootModel.getMethod())

        val vpnModel = select(VPN)
        assertTrue(vpnModel is VpnModel)
        assertSame(VPN, vpnModel.getMethod())
    }

    @Test
    fun getAdBlockModelRebuildsCachedModelWhenStoredMethodChanges() {
        val rootModel = select(ROOT)
        val vpnModel = select(VPN)
        val cachedVpnModel = application.getAdBlockModel()

        assertTrue(rootModel is RootModel)
        assertTrue(vpnModel is VpnModel)
        assertNotSame(rootModel, vpnModel)
        assertSame(vpnModel, cachedVpnModel)
    }
}
