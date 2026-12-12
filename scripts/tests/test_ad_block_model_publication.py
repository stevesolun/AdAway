"""Exercise the real application selector on a host JDK, without Android or a VPN."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


REPO = Path(__file__).resolve().parents[2]
MAIN = REPO / "app/src/main/kotlin"
BIN = Path(os.environ["JAVA_HOME"]) / "bin" if "JAVA_HOME" in os.environ else None
JAVA = BIN / "java" if BIN else "java"


def kotlin_lib():
    """Use the pinned wrapper's cached compiler, without invoking Gradle or downloading jars."""
    properties = (REPO / "gradle/wrapper/gradle-wrapper.properties").read_text()
    match = re.search(r"^distributionUrl=.*/(gradle-[\d.]+)-bin\.zip$", properties, re.MULTILINE)
    if not match:
        raise RuntimeError("Cannot identify pinned Gradle distribution")
    distribution = match.group(1)
    cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
    for lib in cache.glob(f"wrapper/dists/{distribution}-bin/*/{distribution}/lib"):
        runtime = next(lib.glob("kotlin-stdlib-*.jar"), None)
        if runtime:
            return lib, runtime
    raise RuntimeError(f"Missing cached Kotlin compiler/runtime for {distribution}")


# Keep startup I/O under test control. The factory gate and VPN counter make
# ownership observable without replacing the real application or method enum.
STUBS = {
    "android.content.Context": "public class Context {}",
    "android.content.SharedPreferences":
        "public interface SharedPreferences { boolean getBoolean(String k, boolean d); }",
    "android.app.Application": """public class Application extends android.content.Context {
        protected static final int MODE_PRIVATE = 0;
        public boolean created, forceEnglish;
        public int pendingReads;
        public void onCreate() { created = true; }
        public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
            if (!created) throw new AssertionError("Preferences accessed before startup");
            if (name.equals("pending")) {
                if (!Thread.holdsLock(this)) throw new AssertionError("Unprotected pending apply");
                pendingReads++;
            }
            return (key, fallback) -> "forceEnglish".equals(key) ? forceEnglish : fallback;
        }
    }""",
    "androidx.appcompat.app.AppCompatDelegate": """public class AppCompatDelegate {
        public static String tags;
        public static void setApplicationLocales(androidx.core.os.LocaleListCompat locales) {
            tags = locales.tags;
        }
    }""",
    "androidx.core.os.LocaleListCompat": """public class LocaleListCompat {
        public final String tags;
        private LocaleListCompat(String tags) { this.tags = tags; }
        public static LocaleListCompat forLanguageTags(String s) { return new LocaleListCompat(s); }
        public static LocaleListCompat getEmptyLocaleList() { return new LocaleListCompat(""); }
    }""",
    "org.adaway.helper.NotificationHelper":
        "public class NotificationHelper { public static void createNotificationChannels(Object o) {} }",
    "org.adaway.helper.PreferenceHelper": """import org.adaway.model.adblocking.*;
        public class PreferenceHelper {
            public static volatile AdBlockMethod method = AdBlockMethod.VPN;
            public static AdBlockMethod getAdBlockMethod(android.content.Context c) { return method; }
        }""",
    "org.adaway.model.source.SourceOperationCoordinator": "public class SourceOperationCoordinator {}",
    "org.adaway.model.source.PendingSourceApply":
        "public class PendingSourceApply { public PendingSourceApply(Object o) {} }",
    "org.adaway.model.source.SourceModel": """public class SourceModel {
        public int syncs;
        public SourceModel(Object o) {}
        public void syncHostEntries() { syncs++; }
    }""",
    "org.adaway.model.source.SiteCompatibilityAllowlist": """public class SiteCompatibilityAllowlist {
        public static boolean changed;
        public static int checks;
        public static boolean ensureAllowlistSync(Object o) { checks++; return changed; }
    }""",
    "org.adaway.model.update.UpdateModel": "public class UpdateModel { public UpdateModel(Object o) {} }",
    "org.adaway.ui.hosts.FilterSetUpdateService": """public class FilterSetUpdateService {
        public static int reconciliations;
        public static void syncPreferences(Object o) { reconciliations++; }
    }""",
    "org.adaway.util.AppExecutors": """public class AppExecutors {
        public static Runnable queued;
        public static AppExecutors getInstance() { return new AppExecutors(); }
        public java.util.concurrent.Executor diskIO() { return task -> queued = task; }
    }""",
    "org.adaway.util.Constants":
        'public class Constants { public static final String PREFS_NAME="main", PREFS_PENDING_SOURCE_APPLY="pending"; }',
    "org.adaway.util.log.ApplicationLog":
        "public class ApplicationLog { public static void init(Object o) {} }",
    "org.adaway.model.adblocking.AdBlockModel": """import org.adaway.model.vpn.VpnModel;
        public class AdBlockModel {
            public static final Object gate = new Object();
            public static int builds;
            private final AdBlockMethod method;
            protected AdBlockModel(AdBlockMethod method) { this.method = method; }
            public AdBlockMethod getMethod() { return method; }
            public static AdBlockModel build(android.content.Context c, AdBlockMethod method) {
                synchronized (gate) {
                    builds++;
                    return method == AdBlockMethod.VPN ? new VpnModel() : new AdBlockModel(method);
                }
            }
        }""",
    "org.adaway.model.vpn.VpnModel": """import org.adaway.model.adblocking.*;
        public class VpnModel extends AdBlockModel {
            public int invalidations;
            public VpnModel() { super(AdBlockMethod.VPN); }
            public void invalidateRulesCache() { invalidations++; }
        }""",
}

FIXTURE = """
import java.lang.management.*;
import java.util.concurrent.*;
import androidx.appcompat.app.AppCompatDelegate;
import org.adaway.AdAwayApplication;
import org.adaway.helper.PreferenceHelper;
import org.adaway.model.adblocking.*;
import org.adaway.model.source.SiteCompatibilityAllowlist;
import org.adaway.model.vpn.VpnModel;
import org.adaway.ui.hosts.FilterSetUpdateService;
import org.adaway.util.AppExecutors;
import static org.adaway.model.adblocking.AdBlockMethod.*;

public class PublicationFixture {
    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void startup(AdAwayApplication app, boolean forceEnglish, boolean changed) throws Exception {
        var operations = app.getSourceOperations();
        for (String name : new String[]{"sourceModel", "updateModel", "adBlockModel"}) {
            var field = AdAwayApplication.class.getDeclaredField(name);
            field.setAccessible(true);
            check(field.get(app) == null, name + " initialized before application startup");
        }
        app.forceEnglish = forceEnglish;
        SiteCompatibilityAllowlist.changed = changed;
        app.onCreate();
        check((app.forceEnglish ? "en" : "").equals(AppCompatDelegate.tags), "Wrong startup locale");
        check(app.getSourceModel() != null && app.getUpdateModel() != null, "Missing startup models");
        check(operations != null && app.getSourceOperations() == operations, "Coordinator replaced");
        check(FilterSetUpdateService.reconciliations == 1, "Missing schedule reconciliation");
        check(SiteCompatibilityAllowlist.checks == 0 && AppExecutors.queued != null,
              "Allowlist check must be queued on disk I/O");
        AppExecutors.queued.run();
        check(SiteCompatibilityAllowlist.checks == 1, "Allowlist check did not run exactly once");
        check(app.getSourceModel().syncs == (changed ? 1 : 0), "Unexpected runtime rule sync");
        check(app.pendingReads == 0, "Pending apply was loaded eagerly");
        check(app.getPendingSourceApply() == app.getPendingSourceApply() && app.pendingReads == 1,
              "Pending apply was not shared");
        check(AdBlockModel.builds == 0, "Startup selected a protection method");
    }

    // The first builder cannot publish while main owns the factory gate. A
    // contender must finish, reach that same gate (old code), or queue behind
    // the first caller (fixed code). The deadline only diagnoses a stuck test.
    static Thread startContender(FutureTask<?> task, Thread first) throws Exception {
        Thread worker = new Thread(task);
        worker.setDaemon(true);
        worker.start();
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!task.isDone()) {
            ThreadInfo info = threads.getThreadInfo(worker.getId());
            if (info != null && info.getThreadState() == Thread.State.BLOCKED) {
                boolean atFactory = info.getLockOwnerId() == Thread.currentThread().getId()
                        && info.getLockInfo().getIdentityHashCode() == System.identityHashCode(AdBlockModel.gate);
                if (atFactory || (first != null && info.getLockOwnerId() == first.getId())) return worker;
            }
            check(System.nanoTime() < deadline, "Contender never reached model selection");
            Thread.sleep(1);
        }
        return worker;
    }

    public static void main(String[] args) throws Exception {
        AdAwayApplication app = new AdAwayApplication();
        if (args[0].equals("startup")) {
            startup(app, Boolean.parseBoolean(args[1]), Boolean.parseBoolean(args[2]));
            return;
        }
        app.invalidateVpnRulesCache();
        check(AdBlockModel.builds == 0, "Invalidation initialized an unused model");
        if (!args[0].equals("cold")) {
            PreferenceHelper.method = ROOT;
            check(app.getAdBlockModel().getMethod() == ROOT, "Expected initial root model");
        }
        PreferenceHelper.method = VPN;
        boolean invalidate = args[0].equals("invalidate");
        int buildsBefore = AdBlockModel.builds;
        FutureTask<AdBlockModel> first = new FutureTask<>(app::getAdBlockModel);
        FutureTask<AdBlockModel> second = new FutureTask<>(() -> {
            if (!invalidate) return app.getAdBlockModel();
            app.invalidateVpnRulesCache();
            return null;
        });
        synchronized (AdBlockModel.gate) {
            Thread builder = startContender(first, null);
            check(!first.isDone(), "First caller did not reach the closed factory gate");
            startContender(second, builder);
        }
        VpnModel retained = (VpnModel) first.get(5, TimeUnit.SECONDS);
        AdBlockModel other = second.get(5, TimeUnit.SECONDS);
        check(AdBlockModel.builds == buildsBefore + 1, "Two callers built competing models");
        if (!invalidate) {
            check(other == retained, "Callers retained different models");
            app.invalidateVpnRulesCache();
        }
        check(retained == app.getAdBlockModel(), "Application replaced the retained VPN model");
        check(retained.invalidations == 1, "Invalidation missed the selected VPN model");

        PreferenceHelper.method = ROOT;
        check(app.getAdBlockModel().getMethod() == ROOT, "Method change did not replace VPN");
        app.invalidateVpnRulesCache();
        PreferenceHelper.method = VPN;
        VpnModel next = (VpnModel) app.getAdBlockModel();
        app.invalidateVpnRulesCache();
        check(next != retained && next.invalidations == 1 && retained.invalidations == 1,
              "Switching back must select and invalidate a fresh VPN model");
    }
}
"""


class AdBlockModelPublicationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        cls.root = Path(tmp.name)
        kotlin = [MAIN / "org/adaway/AdAwayApplication.kt",
                  MAIN / "org/adaway/model/adblocking/AdBlockMethod.kt"]
        sources = []
        for name, body in STUBS.items():
            path = cls.root / (name.replace(".", "/") + ".java")
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(f"package {name.rsplit('.', 1)[0]};\n{body}\n")
            sources.append(path)
        fixture = cls.root / "PublicationFixture.java"
        fixture.write_text(FIXTURE)
        # Kotlin resolves the Java doubles from source; javac then checks the actual JVM API.
        lib, runtime = kotlin_lib()
        cls.classpath = os.pathsep.join(map(str, (cls.root, runtime)))
        subprocess.run([JAVA, "-cp", lib / "*", "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", runtime,
                        "-d", cls.root, *kotlin, *sources], check=True)
        subprocess.run([BIN / "javac" if BIN else "javac", "--release", "17",
                        "-cp", cls.classpath, "-d", cls.root, *sources, fixture], check=True)

    def run_fixture(self, mode, *args):
        subprocess.run([JAVA, "-cp", self.classpath,
                        "PublicationFixture", mode, *args], check=True, timeout=20)

    def test_concurrent_first_selection(self):
        self.run_fixture("cold")

    def test_concurrent_method_change(self):
        self.run_fixture("switch")

    def test_invalidation_during_method_change(self):
        self.run_fixture("invalidate")

    def test_startup_defers_allowlist_and_syncs_only_after_changes(self):
        for force_english in ("false", "true"):
            for changed in ("false", "true"):
                with self.subTest(force_english=force_english, changed=changed):
                    self.run_fixture("startup", force_english, changed)


if __name__ == "__main__":
    unittest.main()
