#!/usr/bin/env ruby
# Host-only proof: real wrappers, exact production excerpts and throwing I/O doubles.
require 'fileutils'
require 'open3'
require 'tmpdir'
require_relative 'kotlin_fixture'

REPO = File.expand_path('../..', __dir__)
JAVA_HOME = ENV.fetch('JAVA_HOME', '/opt/homebrew/opt/openjdk@21')
MAIN = 'app/src/main/kotlin/org/adaway/'
# The audited pre-fix sources are Java. HEAD already contains the fixes.
AUDIT_BASELINE = 'd51eb7aea06871c2c6ad2bbedb9ddbaaaca48d77'
baseline = ARGV == ['--baseline']

def fixture_error(message)
  warn message
  exit 2
end

fixture_error 'Usage: ruby scripts/tests/native-feature-fixes.Tests.rb [--baseline]' unless ARGV.empty? || baseline

def source(path, baseline)
  return File.read(File.join(REPO, MAIN, "#{path}.kt")) unless baseline
  file = "app/src/main/java/org/adaway/#{path}.java"
  output, status = Open3.capture2('git', '-C', REPO, 'show', "#{AUDIT_BASELINE}:#{file}")
  fixture_error "Cannot read baseline #{AUDIT_BASELINE}:#{file}" unless status.success?
  output
end

# These bounded declarations contain no delimiters in strings or comments.
def excerpt(source, signature, opening = '{', closing = '}')
  fixture_error "Missing or ambiguous #{signature}" unless source.scan(signature).size == 1
  start = source.index(signature)
  brace = source.index(opening, start) or fixture_error "Missing #{opening} for #{signature}"
  depth = 1
  finish = brace + 1
  while depth.positive? && finish < source.length
    depth += 1 if source[finish] == opening
    depth -= 1 if source[finish] == closing
    finish += 1
  end
  fixture_error "Unbalanced #{signature}" unless depth.zero?
  source[start...finish]
end

jars = [
  ['junit/junit/4.13.2', 'junit-4.13.2.jar'],
  ['org.hamcrest/hamcrest-core/1.3', 'hamcrest-core-1.3.jar']
].map do |directory, name|
  Dir[File.expand_path("~/.gradle/caches/modules-2/files-2.1/#{directory}/*/#{name}")].first ||
    fixture_error("Missing cached #{name}; no dependency downloads are performed.")
end

Dir.mktmpdir('adaway-native-features-') do |tmp|
  write = lambda do |path, content|
    target = File.join(tmp, path)
    FileUtils.mkdir_p(File.dirname(target))
    File.write(target, content)
  end
  {
    'android/content/Context.java' => <<~JAVA,
      package android.content;
      public class Context {
        public java.io.File getCacheDir() { throw new AssertionError("cache access"); }
        public String getString(int id) { return Integer.toString(id); }
      }
    JAVA
    'androidx/annotation/StringRes.java' => 'package androidx.annotation; public @interface StringRes {}',
    'androidx/annotation/WorkerThread.java' => 'package androidx.annotation; public @interface WorkerThread {}',
    'timber/log/Timber.java' => <<~JAVA,
      package timber.log;
      public class Timber {
        public static void w(Object... args) {}
        public static void e(Object... args) {}
        public static void d(Object... args) {}
        public static void i(Object... args) {}
      }
    JAVA
    'com/topjohnwu/superuser/Shell.java' => <<~JAVA,
      package com.topjohnwu.superuser;
      public class Shell {
        public static Shell cmd(String... args) { throw new AssertionError("shell command"); }
        public Result exec() { throw new AssertionError("shell execution"); }
        public static class Result {
          public int getCode() { return 1; }
          public java.util.List<String> getOut() { return java.util.Collections.emptyList(); }
        }
      }
    JAVA
    'com/topjohnwu/superuser/ShellUtils.java' => <<~JAVA,
      package com.topjohnwu.superuser;
      public class ShellUtils {
        public static String escapedString(String value) { return value; }
      }
    JAVA
    'org/adaway/model/root/ShellUtils.java' => <<~JAVA,
      package org.adaway.model.root;
      public class ShellUtils {
        public static final java.util.List<String> cleanup =
            new java.util.concurrent.CopyOnWriteArrayList<>();
        public static volatile java.util.concurrent.CountDownLatch entered, release;
        public static boolean isBundledExecutableRunning(String name) {
          throw new AssertionError("process query");
        }
        public static void killBundledExecutable(String name) {
          if (!Thread.currentThread().getName().equals("legacy-native-fixture")) {
            throw new AssertionError("process cleanup");
          }
          cleanup.add(name);
          entered.countDown();
          try {
            if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
              throw new AssertionError("fixture cleanup release timed out");
            }
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); throw new AssertionError(e);
          }
        }
        public static String mergeAllLines(java.util.List<String> lines) { return ""; }
        public static boolean runBundledExecutable(android.content.Context c, String n, String p) {
          throw new AssertionError("native launch");
        }
      }
    JAVA
    'okhttp3/OkHttpClient.java' => <<~JAVA,
      package okhttp3;
      public class OkHttpClient {
        public OkHttpClient() { throw new AssertionError("network client creation"); }
        public Call newCall(Request r) { throw new AssertionError("network request"); }
        public static class Call {
          public Response execute() throws java.io.IOException { throw new AssertionError("network"); }
        }
      }
    JAVA
    'okhttp3/Request.java' => <<~JAVA,
      package okhttp3;
      public class Request {
        public static class Builder {
          public Builder url(String url) { return this; }
          public Request build() { return new Request(); }
        }
      }
    JAVA
    'okhttp3/Response.java' => <<~JAVA,
      package okhttp3;
      public class Response implements AutoCloseable {
        public boolean isSuccessful() { return false; }
        public void close() {}
      }
    JAVA
    'org/adaway/R.java' => <<~JAVA
      package org.adaway;
      public class R {
        public static class string {
          public static final int pref_webserver_state_unavailable = 1;
          public static final int pref_webserver_state_not_running = 2;
          public static final int pref_webserver_state_running_and_installed = 3;
          public static final int pref_webserver_state_running_not_installed = 4;
          public static final int pref_webserver_enabled_key = 5;
          public static final int pref_webserver_icon_key = 6;
          public static final int pref_webserver_test_key = 7;
          public static final int pref_webserver_unavailable = 8;
          public static final int pref_webserver_state_checking = 9;
        }
      }
    JAVA
  }.each { |path, content| write.call(path, content) }

  %w[model/root/TcpdumpUtils util/WebServerUtils].each do |path|
    write.call("org/adaway/#{path}.#{baseline ? 'java' : 'kt'}", source(path, baseline))
  end

  log = source('ui/log/LogViewModel', baseline)
  vpn = source('model/vpn/VpnModel', baseline)
  if baseline
    java_recording_probes = <<~JAVA
      static class RecordingVpnModel extends Model {
        boolean recordingLogs;
        #{excerpt(vpn, 'public boolean isRecordingLogs()')}
        #{excerpt(vpn, 'public void setRecordingLogs(boolean recording)')}
      }
      static class RecordingProbe {
        final Model adBlockModel;
        final MutableLiveData<Boolean> recording;
        RecordingProbe(Model model) {
          this.adBlockModel = model;
          #{excerpt(log, 'this.recording = new MutableLiveData<>', '(', ')')};
        }
        #{excerpt(log, 'public boolean isDnsRequestLoggingUnavailable()')}
        #{excerpt(log, 'public void toggleRecording()')}
      }
    JAVA
  else
    fields = vpn.scan(/^ *private val logs = .+\n\s*@Volatile\s*private var recordingLogs = .+$/)
    getters = vpn.lines.grep(/^\s*override fun isRecordingLogs\(\): Boolean =/)
    fixture_error 'Missing or ambiguous VPN recording fields or getter' unless fields.size == 1 && getters.size == 1
    write.call('RecordingProbes.kt', <<~KOTLIN)
      import NativeRecordingHostTest.*

      internal class RecordingVpnModel : Model() {
        #{fields.first}
        #{getters.first}
        #{excerpt(vpn, 'override fun setRecordingLogs(recording: Boolean)')}
      }
      internal class RecordingProbe(private val adBlockModel: Model) {
        @JvmField #{excerpt(log, 'val recording = MutableLiveData', '(', ')')}
        #{excerpt(log, 'fun isDnsRequestLoggingUnavailable()')}
        #{excerpt(log, 'fun toggleRecording()')}
      }
    KOTLIN
  end
  write.call('NativeRecordingHostTest.java', <<~JAVA)
    import org.junit.Test;
    import static org.junit.Assert.*;
    public class NativeRecordingHostTest {
      enum AdBlockMethod { ROOT, VPN }
      static class Model {
        AdBlockMethod mode = AdBlockMethod.VPN;
        boolean state, reject;
        int calls;
        AdBlockMethod getMethod() { return mode; }
        public boolean isRecordingLogs() {
          if (mode == AdBlockMethod.ROOT) throw new AssertionError("unavailable backend query");
          return state;
        }
        public void setRecordingLogs(boolean value) { calls++; if (!reject) state = value; }
      }
      static class MutableLiveData<T> {
        T value;
        MutableLiveData(T initial) { value = initial; }
        void postValue(T next) { value = next; }
      }
      #{java_recording_probes}
      @Test public void rootRepeatedToggleAndRecreationNeverQueryOrStartBackend() {
        Model model = new Model(); model.mode = AdBlockMethod.ROOT; model.state = true;
        for (int recreation = 0; recreation < 2; recreation++) {
          RecordingProbe probe = new RecordingProbe(model);
          assertTrue(probe.isDnsRequestLoggingUnavailable());
          assertFalse(probe.recording.value);
          probe.recording.value = true;
          for (int tap = 0; tap < 3; tap++) {
            probe.toggleRecording(); assertFalse(probe.recording.value);
          }
        }
        assertEquals(0, model.calls);
      }
      @Test public void exactVpnAccessorsStillStartPauseAndSurviveViewModelRecreation() {
        RecordingVpnModel model = new RecordingVpnModel(); RecordingProbe probe = new RecordingProbe(model);
        assertFalse(probe.isDnsRequestLoggingUnavailable());
        assertFalse(probe.recording.value);
        probe.toggleRecording(); assertTrue(model.isRecordingLogs()); assertTrue(probe.recording.value);
        RecordingProbe recreated = new RecordingProbe(model); assertTrue(recreated.recording.value);
        recreated.toggleRecording(); assertFalse(model.isRecordingLogs());
        assertFalse(recreated.recording.value);
      }
      @Test public void rejectedStartPublishesFalseAcrossRepeatedRequests() {
        Model model = new Model(); model.reject = true; RecordingProbe probe = new RecordingProbe(model);
        probe.toggleRecording(); probe.toggleRecording();
        assertEquals(2, model.calls);
        assertFalse("rejected start reported active", probe.recording.value);
      }
      @Test public void rejectedStopStillPublishesTrue() {
        Model model = new Model(); model.reject = true; model.state = true;
        RecordingProbe probe = new RecordingProbe(model); probe.toggleRecording();
        assertEquals(1, model.calls);
        assertTrue("rejected stop reported inactive", probe.recording.value);
      }
    }
  JAVA

  prefs = source('ui/prefs/PrefsRootFragment', baseline)
  if baseline
    java_preferences_probe = <<~JAVA
      static class PreferencesProbe extends PreferenceHost {
        #{excerpt(prefs, 'public void onSharedPreferenceChanged(')}
        #{excerpt(prefs, 'private void configureWebServerAvailability()')}
        #{excerpt(prefs, 'private void updateWebServerState()')}
        void configure() { configureWebServerAvailability(); }
        void updateState() { updateWebServerState(); }
      }
    JAVA
  else
    write.call('PreferencesProbe.kt', <<~KOTLIN)
      import NativePreferencesHostTest.*
      import org.adaway.R
      import org.adaway.util.WebServerUtils.getWebServerState
      import org.adaway.util.WebServerUtils.isWebServerAvailable
      import org.adaway.util.WebServerUtils.isWebServerRunning
      import org.adaway.util.WebServerUtils.startWebServer
      import org.adaway.util.WebServerUtils.stopWebServer

      internal class PreferencesProbe : PreferenceHost() {
        #{excerpt(prefs, 'override fun onSharedPreferenceChanged(')}
        #{excerpt(prefs, 'private fun configureWebServerAvailability()')}
        #{excerpt(prefs, 'private fun updateWebServerState()')}
        fun configure() = configureWebServerAvailability()
        fun updateState() = updateWebServerState()
      }
    KOTLIN
  end
  write.call('NativePreferencesHostTest.java', <<~JAVA)
    import android.content.Context;
    import org.adaway.R;
    import org.junit.Test;
    import static org.junit.Assert.*;
    import static org.adaway.util.WebServerUtils.*;
    public class NativePreferencesHostTest {
      static class SharedPreferences {}
      static class Preference {
        boolean enabled = true; int summary;
        boolean isEnabled() { return enabled; }
        void setEnabled(boolean enabled) { this.enabled = enabled; }
        void setSummary(int summary) { this.summary = summary; }
      }
      static class SwitchPreferenceCompat extends Preference {
        boolean checked = true;
        boolean isChecked() { return checked; }
        void setChecked(boolean checked) { this.checked = checked; }
      }
      static class AppExecutors {
        static AppExecutors getInstance() { throw new AssertionError("scheduled network work"); }
        java.util.concurrent.Executor networkIO() { throw new AssertionError("network executor"); }
        java.util.concurrent.Executor mainThread() { throw new AssertionError("main executor"); }
      }
      abstract static class PreferenceHost {
        final Context context = new Context();
        final SwitchPreferenceCompat enabled = new SwitchPreferenceCompat();
        final SwitchPreferenceCompat icon = new SwitchPreferenceCompat();
        final Preference test = new Preference();
        static final String PREFERENCE_NOT_FOUND = "missing preference";
        public abstract void onSharedPreferenceChanged(SharedPreferences prefs, String key);
        Object getView() { return this; }
        Context getContext() { return context; }
        Context requireContext() { return context; }
        String getString(int id) { return context.getString(id); }
        @SuppressWarnings("unchecked") <T extends Preference> T findPreference(String key) {
          if (key.equals(getString(R.string.pref_webserver_enabled_key))) return (T) enabled;
          if (key.equals(getString(R.string.pref_webserver_icon_key))) return (T) icon;
          if (key.equals(getString(R.string.pref_webserver_test_key))) return (T) test;
          throw new AssertionError("unexpected preference key: " + key);
        }
      }
      #{java_preferences_probe}
      @Test public void repeatedConfigurationAndRecreationOnlyRenderDisabledControls() {
        for (int recreation = 0; recreation < 2; recreation++) {
          PreferencesProbe probe = new PreferencesProbe();
          probe.configure(); probe.configure();
          assertFalse(probe.enabled.enabled); assertFalse(probe.enabled.checked);
          assertFalse(probe.icon.enabled); assertFalse(probe.icon.checked);
          assertFalse(probe.test.enabled);
          assertEquals(R.string.pref_webserver_unavailable, probe.enabled.summary);
          assertEquals(R.string.pref_webserver_state_unavailable, probe.test.summary);
        }
      }
      @Test public void externalIconPreferenceChangeDoesNotQueryShell() {
        PreferencesProbe probe = new PreferencesProbe();
        probe.onSharedPreferenceChanged(new SharedPreferences(),
            probe.getString(R.string.pref_webserver_icon_key));
      }
      @Test public void unavailableStateDoesNotScheduleHealthProbe() {
        PreferencesProbe probe = new PreferencesProbe(); probe.updateState();
        assertEquals(R.string.pref_webserver_state_unavailable, probe.test.summary);
      }
    }
  JAVA

  unless baseline
    production_paths = %w[
      model/root/RootModel.kt model/root/TcpdumpUtils.kt util/WebServerUtils.kt
      ui/log/LogActivity.kt ui/log/LogViewModel.kt ui/prefs/PrefsRootFragment.kt
    ].map { |path| File.join(REPO, MAIN, path).dump }.join(', ')
    # Parse all six full files, including the parts outside our behavioral excerpts.
    write.call('NativeSourceSyntaxHostTest.java', <<~JAVA)
      import java.nio.file.*;
      import org.jetbrains.kotlin.cli.jvm.compiler.*;
      import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer;
      import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement;
      import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil;
      import org.jetbrains.kotlin.config.CompilerConfiguration;
      import org.jetbrains.kotlin.psi.KtPsiFactory;
      import org.junit.Test;
      import static org.junit.Assert.*;
      public class NativeSourceSyntaxHostTest {
        @Test public void allSixChangedProductionFilesParse() throws Exception {
          var disposable = Disposer.newDisposable();
          try {
            var environment = KotlinCoreEnvironment.createForProduction(disposable,
                new CompilerConfiguration(), EnvironmentConfigFiles.JVM_CONFIG_FILES);
            var parser = new KtPsiFactory(environment.getProject(), false);
            var malformed = parser.createFile("Invalid.kt", "fun invalid() { val value = }");
            assertNotNull("Parser missed a syntax error inside a function body",
                PsiTreeUtil.findChildOfType(malformed, PsiErrorElement.class));
            var paths = java.util.Set.of(#{production_paths});
            assertEquals(6, paths.size());
            for (String path : paths) {
              var file = Path.of(path);
              var tree = parser.createFile(file.getFileName().toString(), Files.readString(file));
              var error = PsiTreeUtil.findChildOfType(tree, PsiErrorElement.class);
              if (error != null) fail(path + ":" + error.getTextOffset() + " " + error.getErrorDescription());
              assertFalse(path, tree.getDeclarations().isEmpty());
            }
          } finally {
            Disposer.dispose(disposable);
          }
        }
      }
    JAVA
    root = source('model/root/RootModel', false)
    write.call('org/adaway/model/root/NativeCleanupHostTest.kt', <<~KOTLIN)
      package org.adaway.model.root
      import android.content.Context
      import org.adaway.util.WebServerUtils
      import org.junit.Test
      import java.util.concurrent.*
      import org.junit.Assert.*
      class NativeCleanupHostTest {
        #{excerpt(root, 'private fun cleanupLegacyNativeProcesses()')}
        @Test fun blockedLegacyCleanupDoesNotBlockDisabledControls() {
          ShellUtils.cleanup.clear()
          ShellUtils.entered = CountDownLatch(1)
          ShellUtils.release = CountDownLatch(1)
          val worker = Executors.newSingleThreadExecutor { Thread(it, "legacy-native-fixture") }
          val cleanup = worker.submit { cleanupLegacyNativeProcesses() }
          try {
            assertTrue(ShellUtils.entered.await(5, TimeUnit.SECONDS))
            assertFalse(cleanup.isDone)
            for (context in listOf(null, Context())) {
              assertFalse(TcpdumpUtils.startTcpdump(context))
              TcpdumpUtils.stopTcpdump()
              assertTrue(TcpdumpUtils.getLogs(context).isEmpty())
              assertFalse(TcpdumpUtils.isTcpdumpRunning())
              assertFalse(WebServerUtils.isWebServerAvailable(context))
              WebServerUtils.startWebServer(context)
              WebServerUtils.stopWebServer()
              assertFalse(WebServerUtils.isWebServerRunning())
            }
            assertFalse(cleanup.isDone)
            ShellUtils.release.countDown()
            cleanup.get(5, TimeUnit.SECONDS)
            assertEquals(listOf("webserver", "tcpdump"), ShellUtils.cleanup)
          } finally {
            ShellUtils.release.countDown()
            worker.shutdownNow()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
          }
        }
      }
    KOTLIN
  end

  # A compilation error, skipped test or unrelated assertion is not a negative control.
  write.call('NativeFixtureRunner.java', <<~JAVA)
    import java.util.*;
    import org.junit.internal.TextListener;
    import org.junit.runner.JUnitCore;
    import static org.junit.Assert.*;
    public class NativeFixtureRunner {
      public static void main(String[] names) throws Exception {
        Class<?>[] tests = new Class<?>[names.length];
        for (int i = 0; i < names.length; i++) tests[i] = Class.forName(names[i]);
        var junit = new JUnitCore();
        junit.addListener(new TextListener(System.out));
        var result = junit.run(tests);
        boolean baseline = Boolean.getBoolean("adaway.baseline");
        assertEquals(baseline ? 11 : 17, result.getRunCount());
        assertEquals(0, result.getIgnoreCount());
        assertEquals(0, result.getAssumptionFailureCount());
        if (!baseline) {
          assertTrue(result.wasSuccessful());
          return;
        }
        var expected = new HashMap<>(Map.of(
            "unavailableCaptureStartDoesNotRequireContextOrCleanup", "process cleanup",
            "unavailableCaptureStopIsInert", "process cleanup",
            "unavailableWebServerControlsAndQueriesAreInert", "process cleanup",
            "rootRepeatedToggleAndRecreationNeverQueryOrStartBackend", "unavailable backend query",
            "rejectedStartPublishesFalseAcrossRepeatedRequests", "rejected start reported active",
            "rejectedStopStillPublishesTrue", "rejected stop reported inactive",
            "externalIconPreferenceChangeDoesNotQueryShell", "process query",
            "repeatedConfigurationAndRecreationOnlyRenderDisabledControls", "process cleanup"));
        assertEquals(expected.size(), result.getFailureCount());
        for (var failure : result.getFailures()) {
          String name = failure.getDescription().getMethodName();
          assertEquals(name, AssertionError.class, failure.getException().getClass());
          assertTrue(name, expected.containsKey(name));
          assertEquals(name, expected.remove(name), failure.getMessage());
        }
        assertTrue(expected.toString(), expected.isEmpty());
      }
    }
  JAVA

  tests = %w[
    app/src/test/java/org/adaway/model/root/NativeFeatureAvailabilityTest.java
    app/src/test/java/org/adaway/ui/log/NativeFeatureUiContractTest.java
  ]
  classes = File.join(tmp, 'classes')
  FileUtils.mkdir_p(classes)
  KotlinFixture.compile(REPO, JAVA_HOME, tmp, classes, jars)
  unless baseline
    # Reuse the parser from KotlinFixture's pinned compiler, not an installed SDK or app build.
    stdlib = jars.find { |path| File.basename(path).start_with?('kotlin-stdlib-') }
    fixture_error 'Missing Kotlin fixture runtime' unless stdlib
    jars << File.join(File.dirname(stdlib), '*')
  end
  classpath = [classes, *jars].join(File::PATH_SEPARATOR)
  command = [File.join(JAVA_HOME, 'bin/javac'), '--release', '21', '-proc:none', '-cp', classpath,
             '-d', classes, *Dir[File.join(tmp, '**/*.java')], *tests.map { |p| File.join(REPO, p) }]
  fixture_error 'Fixture compilation failed' unless system(*command)
  test_names = %w[
    org.adaway.model.root.NativeFeatureAvailabilityTest NativeRecordingHostTest
    NativePreferencesHostTest
  ]
  unless baseline
    test_names += %w[
      org.adaway.ui.log.NativeFeatureUiContractTest org.adaway.model.root.NativeCleanupHostTest
      NativeSourceSyntaxHostTest
    ]
  end
  puts "Mode: #{baseline ? AUDIT_BASELINE + ' baseline (expected behavioral failures)' : 'working tree'}"
  success = Dir.chdir(REPO) do
    system(File.join(JAVA_HOME, 'bin/java'), "-Dadaway.baseline=#{baseline}",
           '-cp', classpath, 'NativeFixtureRunner', *test_names)
  end
  fixture_error 'Unexpected native feature fixture results' unless success
  # Preserve the documented red command, but only for the verified pre-fix failures.
  abort 'Verified negative control: exactly 8 expected behavioral failures in 11 tests.' if baseline
end
