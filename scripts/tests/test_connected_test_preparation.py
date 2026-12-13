import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / ".github/workflows/android-ci.yml"
PREPARE_ARGUMENTS = [
    ":app:assembleDebug", ":app:assembleDebugAndroidTest",
    "--dependency-verification=strict", "--stacktrace", "--console=plain",
]
RATE_LIMIT = (
    "Could not GET 'https://repo.maven.apache.org/maven2/com/squareup/okhttp3/"
    "mockwebserver/5.4.0/mockwebserver-5.4.0.pom'. "
    "Received status code 429 from server: Too Many Requests"
)


def step_script(name):
    """Extract the actual literal run block without a YAML dependency."""
    lines = WORKFLOW.read_text(encoding="utf-8").splitlines()
    marker = re.compile(r"^(\s*)- name: " + re.escape(name) + r"\s*$")
    for index, line in enumerate(lines):
        match = marker.fullmatch(line)
        if not match:
            continue
        step_indent = len(match.group(1))
        for run_index in range(index + 1, len(lines)):
            candidate = lines[run_index]
            if candidate.strip() and len(candidate) - len(candidate.lstrip()) <= step_indent:
                break
            if candidate.strip() != "run: |":
                continue
            body_indent = len(candidate) - len(candidate.lstrip()) + 2
            body = []
            for body_line in lines[run_index + 1:]:
                if body_line.strip() and len(body_line) - len(body_line.lstrip()) < body_indent:
                    break
                body.append(body_line[body_indent:] if body_line.strip() else "")
            return "\n".join(body) + "\n"
        raise AssertionError(f"Workflow step {name!r} has no literal run block")
    raise AssertionError(f"Workflow step {name!r} is missing")


class ConnectedTestPreparationTests(unittest.TestCase):
    def setUp(self):
        temporary_root = ROOT / ".gradle" / "connected-preparation-tests"
        temporary_root.mkdir(parents=True, exist_ok=True)
        self.temporary = tempfile.TemporaryDirectory(dir=temporary_root)
        self.addCleanup(self.temporary.cleanup)
        self.checkout = Path(self.temporary.name)
        (self.checkout / "scripts").mkdir()
        checker = "scripts/check_connected_results.py"
        (self.checkout / checker).write_bytes((ROOT / checker).read_bytes())
        self.bin = self.checkout / "bin"
        self.bin.mkdir()
        self.calls = self.checkout / "command-calls.jsonl"
        self.sleeps = self.checkout / "sleep-calls.jsonl"
        self.outcomes = self.checkout / "outcomes.json"
        fake_command = '''
import json, os, pathlib, sys
calls = pathlib.Path(os.environ["TEST_COMMAND_CALLS"])
previous = calls.read_text().splitlines() if calls.exists() else []
with calls.open("a", encoding="utf-8") as output:
    output.write(json.dumps(sys.argv[1:]) + "\\n")
outcomes = json.loads(pathlib.Path(os.environ["TEST_COMMAND_OUTCOMES"]).read_text())
if len(previous) >= len(outcomes):
    print(f"Unexpected extra invocation of {sys.argv[0]}", file=sys.stderr)
    sys.exit(98)
outcome = outcomes[len(previous)]
print(outcome["output"], file=sys.stderr)
sys.exit(outcome["status"])
'''
        self.write_executable(self.checkout / "gradlew", fake_command)
        self.write_executable(self.bin / "sdkmanager", fake_command)
        self.write_executable(self.bin / "sleep", '''
import json, os, pathlib, sys
with pathlib.Path(os.environ["TEST_SLEEP_CALLS"]).open("a", encoding="utf-8") as output:
    output.write(json.dumps(sys.argv[1:]) + "\\n")
''')

    @staticmethod
    def write_executable(path, code):
        path.write_text(f"#!{sys.executable}\n" + code, encoding="utf-8")
        path.chmod(0o755)

    @staticmethod
    def read_calls(path):
        return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()] \
            if path.exists() else []

    def run_step(self, outcomes, name="Prepare connected test APKs", api="37", lane="0", **env):
        self.calls.unlink(missing_ok=True)
        self.sleeps.unlink(missing_ok=True)
        self.outcomes.write_text(json.dumps([
            {"status": status, "output": output} for status, output in outcomes
        ]), encoding="utf-8")
        environment = os.environ.copy()
        environment.update({
            "PATH": str(self.bin) + os.pathsep + environment.get("PATH", ""),
            "TEST_COMMAND_CALLS": str(self.calls),
            "TEST_COMMAND_OUTCOMES": str(self.outcomes),
            "TEST_SLEEP_CALLS": str(self.sleeps),
            "API": api,
            "LANE": lane,
            "PYTHONDONTWRITEBYTECODE": "1",
            **env,
        })
        result = subprocess.run(
            ["bash", "--noprofile", "--norc", "-euo", "pipefail", "-c", step_script(name)],
            cwd=self.checkout, env=environment, capture_output=True, text=True, timeout=10,
        )
        if name == "Prepare connected test APKs":
            self.assertTrue(self.calls.exists(), result.stdout + result.stderr)
            for arguments in self.read_calls(self.calls):
                self.assertEqual(PREPARE_ARGUMENTS, arguments)
        return result

    def assert_attempts(self, count, sleeps):
        self.assertEqual(count, len(self.read_calls(self.calls)))
        self.assertEqual([[str(delay)] for delay in sleeps], self.read_calls(self.sleeps))

    def assert_logs(self, outputs):
        log_directory = self.checkout / "app/build/ci-artifacts"
        self.assertEqual(
            [f"connected-apk-build-{attempt}.log" for attempt in range(1, len(outputs) + 1)],
            sorted(path.name for path in log_directory.glob("connected-apk-build-*.log")),
        )
        for attempt, output in enumerate(outputs, start=1):
            self.assertIn(output, (log_directory / f"connected-apk-build-{attempt}.log")
                          .read_text(encoding="utf-8"))

    def test_emulator_sdk_retries_only_install(self):
        sdk_root = str(self.checkout / "fake sdk")
        image = "system-images;android-37.2;google_apis_ps16k;x86_64"
        root = f"--sdk_root={sdk_root}"
        install = [root, "--install", "platforms;android-36", "build-tools;36.0.0",
                   "platform-tools", "emulator", image, "ndk;27.2.12479018"]
        error = "Error reading Zip content from a SeekableByteChannel"
        for statuses, delays in [([0], []), ([7, 0], [5]), ([7, 8, 9], [5, 10])]:
            with self.subTest(statuses=statuses):
                outcomes = [(0, "licenses")] + [(rc, error if rc else "") for rc in statuses]
                result = self.run_step(outcomes, "Install emulator SDK packages",
                                       HOME=str(self.checkout), ANDROID_SDK_ROOT=sdk_root, IMAGE=image)
                self.assertEqual(statuses[-1], result.returncode, result.stdout + result.stderr)
                self.assertEqual([[root, "--licenses"]] + [install] * len(statuses),
                                 self.read_calls(self.calls))
                self.assert_attempts(1 + len(statuses), delays)

    def test_success_runs_once(self):
        result = self.run_step([(0, "BUILD SUCCESSFUL")])
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assert_attempts(1, [])
        self.assert_logs(["BUILD SUCCESSFUL"])

    def test_maven_rate_limit_retries_then_succeeds(self):
        result = self.run_step([(7, RATE_LIMIT), (0, "BUILD SUCCESSFUL")])
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assert_attempts(2, [30])
        self.assert_logs([RATE_LIMIT, "BUILD SUCCESSFUL"])

    def test_head_rate_limit_is_retried(self):
        result = self.run_step([(7, RATE_LIMIT.replace("GET", "HEAD")), (0, "BUILD SUCCESSFUL")])
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assert_attempts(2, [30])

    def test_exhaustion_returns_last_failure(self):
        result = self.run_step([(7, RATE_LIMIT), (8, RATE_LIMIT), (9, RATE_LIMIT)])
        self.assertEqual(9, result.returncode, result.stdout + result.stderr)
        self.assert_attempts(3, [30, 60])
        self.assert_logs([RATE_LIMIT] * 3)

    def test_other_failures_are_not_retried(self):
        failures = [
            "Compilation failed: cannot find symbol",
            "Dependency verification failed: checksum mismatch",
            "There were failing tests: java.lang.AssertionError",
            RATE_LIMIT.replace("repo.maven.apache.org", "other.example"),
            RATE_LIMIT.replace("repo.maven.apache.org", "repo.maven.apache.org.example"),
            RATE_LIMIT.replace("status code 429", "status code 503"),
            "Received status code 429 from server: Too Many Requests",
        ]
        for output in failures:
            with self.subTest(output=output):
                result = self.run_step([(19, output)])
                self.assertEqual(19, result.returncode, result.stdout + result.stderr)
                self.assert_attempts(1, [])

    def test_later_non_rate_limit_failure_is_not_retried(self):
        compile_failure = "Compilation failed: cannot find symbol"
        result = self.run_step([(7, RATE_LIMIT), (23, compile_failure)])
        self.assertEqual(23, result.returncode, result.stdout + result.stderr)
        self.assert_attempts(2, [30])
        self.assert_logs([RATE_LIMIT, compile_failure])

    def test_log_write_failure_fails_the_step(self):
        self.write_executable(self.bin / "tee", '''
import sys
sys.stdout.write(sys.stdin.read())
print("tee: No space left on device", file=sys.stderr)
sys.exit(74)
''')
        result = self.run_step([(0, "BUILD SUCCESSFUL")])
        self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
        self.assert_attempts(1, [])

    def test_connected_assertion_failure_is_single_shot(self):
        for i in range(4):
            with self.subTest(shard=i):
                result = self.run_step([(31, "There were failing tests: java.lang.AssertionError")],
                                       name="Run connected Android tests", lane=str(i))
                self.assertEqual(31, result.returncode, result.stdout + result.stderr)
                self.assert_attempts(1, [])
                self.assertEqual([[
                    ":app:connectedDebugAndroidTest", "--dependency-verification=strict", "--stacktrace",
                    "-Pandroid.testInstrumentationRunnerArguments.numShards=4",
                    f"-Pandroid.testInstrumentationRunnerArguments.shardIndex={i}",
                ]], self.read_calls(self.calls))

    def test_compatibility_is_unsharded_and_uses_explicit_classes(self):
        result = self.run_step([(0, "SUCCESS")], "Run connected Android tests", "34", "compat")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assert_attempts(1, [])
        args = self.read_calls(self.calls)[0]
        self.assertEqual([":app:connectedDebugAndroidTest", "--dependency-verification=strict",
                          "--stacktrace"], args[:-1])
        self.assertTrue(args[-1].startswith("-Pandroid.testInstrumentationRunnerArguments.class="))
        classes = args[-1].split("=")[1].split(",")
        self.assertIn("org.adaway.ui.onboarding.OnboardingFirstRunInstrumentedTest", classes)
        self.assertIn("org.adaway.ui.discover.DiscoverStateRegressionInstrumentedTest", classes)
        self.assertIn("org.adaway.vpn.VpnServiceNetworkCallbackInstrumentedTest", classes)
        self.assertIn("org.adaway.broadcast.CommandReceiverSecurityInstrumentedTest", classes)

    def test_invalid_lanes_do_not_start_instrumentation(self):
        for api, lane in [("34", "0"), ("37", "compat"), ("37", "4"), ("37", ""), ("35", "1")]:
            with self.subTest(api=api, lane=lane):
                result = self.run_step([], "Run connected Android tests", api, lane)
                self.assertNotEqual(0, result.returncode)
                self.assert_attempts(0, [])

    def test_required_check_rejects_skips_cancellations_and_failures(self):
        script = step_script("Require every Android job")
        successful = dict(BUILD="success", SUITE="success", COMPAT="success")
        for job in successful:
            for status in ("success", "skipped", "cancelled", "failure", ""):
                with self.subTest(job=job, status=status):
                    result = subprocess.run(["bash", "-e", "-c", script],
                                            env={**successful, job: status}, timeout=5)
                    self.assertEqual(status == "success", result.returncode == 0)


if __name__ == "__main__":
    unittest.main()
