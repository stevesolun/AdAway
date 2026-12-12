package org.adaway.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OnboardingFirstRunContractTest {
    private val main = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { it.resolve("app/src/main") }.first { it.isDirectory }
    private val ui = main.resolve("kotlin/org/adaway/ui")
    private val chooser = ui.resolve("onboarding/OnboardingActivity.kt").readText()

    @Test
    fun noRootAutoDetectPreselectsVpnWithoutSurprisePermissionPrompt() {
        val layout = main.resolve("res/layout/activity_onboarding.xml").readText()
        val button = layout.substringAfter("android:id=\"@+id/onboarding_start_button\"", "")
            .substringBefore("/>")
        assertTrue("Start must initially be disabled", "android:enabled=\"false\"" in button)
        assertTrue("onboardingVpnCard.setOnClickListener { preselectVpn() }" in chooser)
        chooser.blockAfter("fun autoDetectAndPreselectMethod()").inOrder(
            "selectionRevision != 0", "!hasRoot && selectedMethod == AdBlockMethod.UNDEFINED", "preselectVpn()",
        )
        chooser.blockAfter("fun preselectVpn()").inOrder("selectedMethod = AdBlockMethod.VPN", "updateMethodCards()")
        assertTrue("onboardingStartButton.isEnabled = vpnSelected || rootSelected" in chooser)
        assertTrue("onboardingStartButton.setOnClickListener { startProtecting() }" in chooser)
        chooser.blockAfter("fun startProtecting()").inOrder(
            "if (finishAfterVpnAuthorization || isFinishing) return",
            "AdBlockMethod.VPN -> startVpnProtection()",
        )
        // Each entry point should have just one caller, in addition to its declaration.
        assertEquals(2, chooser.occurrencesOf("startProtecting()"))
        assertEquals(2, chooser.occurrencesOf("startVpnProtection()"))
        assertEquals(1, chooser.occurrencesOf("VpnService.prepare("))
        chooser.blockAfter("fun startVpnProtection()").inOrder(
            "VpnService.prepare(this)", "if (prepareIntent != null)",
            "finishAfterVpnAuthorization = true", "prepareVpnLauncher.launch(prepareIntent)", "return",
            "ActivityNotFoundException", "SecurityException", "finishOnboarding(AdBlockMethod.VPN)",
        )
        assertTrue("finishAfterVpnAuthorization = false" in chooser.blockAfter("fun onVpnLaunchFailed("))
    }

    @Test
    fun pendingRootCheckInvalidatesTheOldChoiceAndCannotOverrideANewerOne() {
        chooser.blockAfter("fun trySelectRoot()").inOrder(
            "if (finishAfterVpnAuthorization", "val request = ++selectionRevision",
            "selectedMethod = AdBlockMethod.UNDEFINED", "updateMethodCards()", "Shell.getShell()",
            "if (request != selectionRevision) return@runOnUiThread", "selectedMethod = AdBlockMethod.ROOT",
        )
        chooser.blockAfter("fun preselectVpn()").inOrder(
            "if (finishAfterVpnAuthorization", "selectionRevision++", "selectedMethod = AdBlockMethod.VPN",
        )
    }

    @Test
    fun onlyPendingAcceptedConsentCanCompleteAndApplyVpn() {
        val callback = chooser.blockAfter("registerForActivityResult(StartActivityForResult())")
        callback.inOrder(
            "!finishAfterVpnAuthorization", "selectedMethod != AdBlockMethod.VPN",
            "return@registerForActivityResult", "finishAfterVpnAuthorization = false",
            "if (result.resultCode == RESULT_OK)", "finishOnboarding(AdBlockMethod.VPN)",
            "else", "selectedMethod = AdBlockMethod.UNDEFINED", "updateMethodCards()", "checkAlwaysOnVpn()",
        )
        assertFalse("finishOnboarding(" in callback.substringAfter("else"))
        chooser.blockAfter("fun finishOnboarding(").inOrder(
            "val previousMethod = PreferenceHelper.getAdBlockMethod(this)",
            "PreferenceHelper.setAbBlockMethod(this, method)",
            "if (method == AdBlockMethod.VPN && !applyVpnProtection())",
            "PreferenceHelper.setAbBlockMethod(this, previousMethod)", "return",
            "HomeActivity.EXTRA_ONBOARDING_COMPLETE, true", "startActivity(intent)",
        )
        chooser.blockAfter("fun applyVpnProtection()").inOrder(
            "getAdBlockModel()", "adBlockModel.apply()", "HostErrorException", "return false",
        )
    }

    @Test
    fun homeQueuesInitialSourcesOnlyAfterOnboardingWithRetainedCallbacks() {
        val home = ui.resolve("home/HomeActivity.kt").readText()
        home.inOrder("val provider = ViewModelProvider(this)", "val homeViewModel = provider[HomeViewModel::class.java]")
        val completed = home.blockAfter("if (intent.getBooleanExtra(EXTRA_ONBOARDING_COMPLETE, false))")
        assertEquals(1, home.occurrencesOf("provider[InitialSourcesViewModel::class.java]"))
        completed.inOrder(
            "provider[InitialSourcesViewModel::class.java].initialize(",
            "applicationContext,", "homeViewModel::update,", "homeViewModel::beginInitialSources,",
            "homeViewModel::endInitialSources",
        )
        ui.resolve("onboarding/InitialSourcesViewModel.kt").readText().inOrder(
            "val applicationContext = context.applicationContext", "executors.diskIO()", "executors.mainThread()",
            "DefaultListsSubscriber.prepareInitialSources(applicationContext)",
        )
    }

    private fun String.occurrencesOf(token: String) = split(token).size - 1

    private fun String.blockAfter(marker: String): String {
        val start = indexOf(marker)
        require(start >= 0) { "Missing: $marker" }
        val brace = indexOf('{', start + marker.length)
        require(brace >= 0) { "No block for $marker" }
        var depth = 0
        for (index in brace until length) {
            when (this[index]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return substring(brace, index + 1)
            }
        }
        error("Unclosed block for $marker")
    }

    private fun String.inOrder(vararg tokens: String) {
        var next = 0
        for (token in tokens) {
            val index = indexOf(token, next)
            assertTrue("Missing or out of order: $token", index >= 0)
            next = index + token.length
        }
    }
}
