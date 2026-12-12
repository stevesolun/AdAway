package org.adaway.ui.log;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Source guards complement the executable host fixtures; they are not rendered UI tests. */
public class NativeFeatureUiContractTest {
    @Test
    public void rootRecordControlIsDisabledAndHasNoListener() throws Exception {
        String source = read("ui/log/LogActivity.kt").replaceAll("\\s+", " ");
        assertTrue(source.contains("val loggingAvailable = !model.isDnsRequestLoggingUnavailable() "
                + "binding.toggleLogRecording.isEnabled = loggingAvailable "
                + "if (loggingAvailable) { "
                + "binding.toggleLogRecording.setOnClickListener { model.toggleRecording() } "
                + "} else { binding.toggleLogRecording.contentDescription = "
                + "getString(R.string.log_root_recording_unavailable) }"));
        String listener = "toggleLogRecording.setOnClickListener";
        assertTrue(source.indexOf(listener) == source.lastIndexOf(listener));
        assertTrue(source.contains("model.isDnsRequestLoggingUnavailable() -> "
                + "R.string.log_root_recording_unavailable"));
    }

    @Test
    public void recordingInitializationAndToggleRespectAvailabilityAndBackendTruth() throws Exception {
        String source = read("ui/log/LogViewModel.kt").replaceAll("\\s+", " ");
        assertTrue(source.contains("private val recording = MutableLiveData( "
                + "!isDnsRequestLoggingUnavailable() && adBlockModel.isRecordingLogs() )"));
        assertTrue(source.contains("fun isDnsRequestLoggingUnavailable(): Boolean { "
                + "return adBlockModel.getMethod() == AdBlockMethod.ROOT }"));
        assertTrue(source.contains("fun toggleRecording() { "
                + "if (isDnsRequestLoggingUnavailable()) { recording.postValue(false) return } "
                + "adBlockModel.setRecordingLogs(!adBlockModel.isRecordingLogs()) "
                + "recording.postValue(adBlockModel.isRecordingLogs()) }"));
    }

    @Test
    public void unavailablePreferencesDoNotRequestCleanupOrQueryProcessState() throws Exception {
        String source = read("ui/prefs/PrefsRootFragment.kt").replaceAll("\\s+", " ");
        String configure = source.substring(source.indexOf(
                "private fun configureWebServerAvailability()"), source.indexOf(
                "private fun updateWebServerState()"));
        assertTrue(configure.contains("if (isWebServerAvailable(requireContext())) return"));
        assertFalse(configure.contains("stopWebServer("));
        assertFalse(configure.contains("isWebServerRunning("));
        assertFalse(configure.contains("cleanupLegacy"));
        assertTrue(configure.contains("(webServerEnabledPref as? SwitchPreferenceCompat)?.isChecked = false"));
        assertTrue(configure.contains("webServerEnabledPref?.isEnabled = false"));
        assertTrue(configure.contains("webServerTest?.isEnabled = false"));
        assertTrue(configure.contains("webServerIcon?.isEnabled = false"));
        assertTrue(configure.contains("(webServerIcon as? SwitchPreferenceCompat)?.isChecked = false"));
        String listener = source.substring(source.indexOf("override fun onSharedPreferenceChanged"),
                source.indexOf("private fun bindOpenHostsFile"));
        assertTrue(listener.contains("val context = getContext() "
                + "if (context == null || !isWebServerAvailable(context)) return"));
        assertTrue(listener.indexOf("return") < listener.indexOf("isWebServerRunning()"));
        String state = source.substring(source.indexOf("private fun updateWebServerState()"));
        assertTrue(state.contains("if (!isWebServerAvailable(requireContext())) { "
                + "webServerTest.setSummary(R.string.pref_webserver_state_unavailable) return }"));
        assertTrue(state.indexOf("state_unavailable") < state.indexOf("networkIO()"));
        assertFalse(source.contains("cleanupLegacy"));
    }

    @Test
    public void legacyCleanupStaysInBackgroundRootInitialization() throws Exception {
        String source = read("model/root/RootModel.kt").replaceAll("\\s+", " ");
        assertTrue(source.contains("val executor = AppExecutors.getInstance().diskIO() "
                + "executor.execute(this::checkApplied) "
                + "executor.execute(this::cleanupLegacyNativeProcesses)"));
        assertTrue(source.contains("private fun cleanupLegacyNativeProcesses() { "
                + "WebServerUtils.cleanupLegacyWebServer() "
                + "TcpdumpUtils.cleanupLegacyTcpdump() }"));
        assertFalse(source.contains("WebServerUtils.startWebServer"));
        assertTrue(read("model/root/TcpdumpUtils.kt").contains("TCPDUMP_CAPTURE_ENABLED = false"));
    }

    private static String read(String path) throws Exception {
        Path cwd = Paths.get("").toAbsolutePath();
        Path repo = Files.isDirectory(cwd.resolve("app")) ? cwd : cwd.getParent();
        String language = path.endsWith(".kt") ? "kotlin" : "java";
        return new String(Files.readAllBytes(repo.resolve(
                "app/src/main/" + language + "/org/adaway/" + path)), StandardCharsets.UTF_8);
    }
}
