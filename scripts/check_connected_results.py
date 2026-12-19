#!/usr/bin/env python3
"""Check AndroidJUnitRunner discovery against the reports from isolated CI devices."""

import argparse
from pathlib import Path
import xml.etree.ElementTree as ET

SHARDS = 4
# Lowering the suite floor or adding conditional skips requires explicit review.
MIN_TESTS = 1054
MAX_SKIPS = 26
MAX_COMPAT_SKIPS = 2
# Only reviewed, opt-in or permission-dependent tests may skip on a clean emulator.
ALLOWED_SKIPS = {
    "org.adaway.helper.NotificationHelperChannelInstrumentedTest#blockedChannelSuppressesAlertsWhileAppNotificationsAreEnabled",
    "org.adaway.helper.NotificationHelperChannelInstrumentedTest#channelResetStopsPreparedForegroundVpnBeforeDeletion",
    "org.adaway.model.backup.AppBackupAgentPlatformInstrumentedTest#restoredPlatformBackupStateIsPresent",
    "org.adaway.model.backup.AppBackupAgentPlatformInstrumentedTest#seedPlatformBackupState",
    "org.adaway.model.root.RootModelApplyInstrumentedTest#rootModelApplyWritesGeneratedHostsFileToWritableSystem",
    "org.adaway.model.source.SourceLoaderPerformanceTest#parseInsertSyncAndRootApply_requestedScale_recordsBenchmark",
    "org.adaway.model.source.SourceLoaderPerformanceTest#rootModelCreateHostsFile_requestedRows_recordsWriteBenchmark",
    "org.adaway.model.source.SourceLoaderPerformanceTest#sqlUpdateDedupAndCarryForward_requestedScale_recordsBenchmark",
    "org.adaway.model.source.VpnPublicationTest#optInFiveMillionVpnRulesWithDefaultWildcards",
    "org.adaway.model.update.ApkDownloadProviderInstrumentedTest#systemProviderBroadcastReachesReceiverAndRejectsUntrustedBytes",
    "org.adaway.ui.hosts.FilterListsNotificationNavigationInstrumentedTest#postedNotificationToMatchingSubscription",
    "org.adaway.ui.hosts.ScheduleBackupNotificationInstrumentedTest#exerciseBackupNotificationCase",
    "org.adaway.ui.prefs.PrefsLiveConfigurationInstrumentedTest#ipv6SwitchReplacesTunnelInBothDirectionsAcrossRecreation",
    "org.adaway.ui.prefs.PrefsLiveConfigurationInstrumentedTest#monitorSwitchReplacesWorkerInBothDirectionsAcrossRecreation",
    "org.adaway.ui.prefs.PrefsVpnRestartInstrumentedTest#bypassPreferenceReplacesTunnelWithoutStoppingService",
    "org.adaway.vpn.LegacyVpnBoundRequestLifecycleInstrumentedTest#bindStartRepeatStopWhileBoundRestartAndUnbindOwnExactlyOneRequest",
    "org.adaway.vpn.LegacyVpnNetworkCallbackLiveInstrumentedTest#realRegistrationDeliversAReadyNonVpnSelection",
    "org.adaway.vpn.LegacyVpnNetworkCallbackLiveInstrumentedTest#realSameTransportReplacementWithOldNetworkStillReportedAndVpnUnchanged",
    "org.adaway.vpn.VpnDnsTunnelInstrumentedTest#udpDnsTraversesPreparedVpnTunnel",
    "org.adaway.vpn.VpnLifecycleInstrumentedTest#frameworkStartIntentEstablishesForegroundTunnelAndResumesAfterStop",
    "org.adaway.vpn.VpnLifecycleInstrumentedTest#offlineRequestedServiceUpdatesItsForegroundNotification",
    "org.adaway.vpn.VpnLifecycleInstrumentedTest#startStopResumeEstablishesTunnelStatusTunAndHeartbeatWhenVpnConsentExists",
    "org.adaway.vpn.VpnLifecycleInstrumentedTest#visibleLeakCardTracksEstablishedAndLostTunnelWithoutReopeningHome",
    "org.adaway.vpn.worker.VpnExcludedAppsBulkUiInstrumentedTest#deselectAllIncludesVisibleAppsAndPreservesHiddenEntriesOnReopen",
    "org.adaway.vpn.worker.VpnExcludedAppsBulkUiInstrumentedTest#selectAllExcludesVisibleAppsAndPreservesHiddenEntriesOnReopen",
    "org.adaway.vpn.worker.VpnExcludedAppsLiveRoutingInstrumentedTest#bothProbeUidsBypassAfterSelectAndResolveRedirectAfterDeselect",
}
COMPAT_CLASSES = (
    "org.adaway.broadcast.CommandReceiverSecurityInstrumentedTest",
    "org.adaway.helper.NotificationHelperChannelInstrumentedTest",
    "org.adaway.ui.adware.AdwareRefreshInstrumentedTest",
    "org.adaway.ui.discover.DiscoverStateRegressionInstrumentedTest",
    "org.adaway.ui.home.HostsStartupCheckInstrumentedTest",
    "org.adaway.ui.hosts.RestoredFileGuidanceInstrumentedTest",
    "org.adaway.ui.hosts.StandaloneSourcesPickerRecreationInstrumentedTest",
    "org.adaway.ui.lists.ListsRuleFixesInstrumentedTest",
    "org.adaway.ui.lists.type.ListsAdapterAccessibilityInstrumentedTest",
    "org.adaway.ui.onboarding.OnboardingFirstRunInstrumentedTest",
    "org.adaway.ui.prefs.PrefsUpdateSchedulingInstrumentedTest",
    "org.adaway.vpn.LegacyVpnNetworkMonitorInstrumentedTest",
    "org.adaway.vpn.VpnServiceNetworkCallbackInstrumentedTest",
)


def discovery(path):
    tests = set()
    counts = set()
    status = {}
    lines = path.read_text(encoding="utf-8").splitlines()
    if not lines or lines[-1] != "INSTRUMENTATION_CODE: -1":
        raise ValueError("Unfinished AndroidJUnitRunner discovery")
    for line in lines:
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            status[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line.split(": ")[1])
            if code == 1:
                test = (status.get("class"), status.get("test"))
                if not all(test) or test in tests:
                    raise ValueError(f"Missing or duplicate discovery ID: {test}")
                tests.add(test)
                counts.add(int(status.get("numtests", "0")))
            elif code != 0:
                raise ValueError(f"Unexpected discovery status: {code}")
            status.clear()
    if counts != {len(tests)} or len(tests) < MIN_TESTS:
        raise ValueError(f"Incomplete discovery: {len(tests)} tests, runner reported {counts}")
    return tests


def report(directory):
    files = list(directory.glob("TEST-*.xml"))
    if len(files) != 1:
        raise ValueError(f"{directory}: expected exactly one device report")
    root = ET.parse(files[0]).getroot()
    if (root.tag != "testsuites" or root.get("failures") != "0" or root.get("errors") != "0"
            or root.find(".//failure") is not None or root.find(".//error") is not None):
        raise ValueError(f"{directory}: invalid or failing test report")
    tests = set()
    skipped = set()
    for case in root.iter("testcase"):
        test = (case.get("classname"), case.get("name"))
        if not all(test) or test in tests:
            raise ValueError(f"{directory}: missing or duplicate test ID: {test}")
        tests.add(test)
        if case.find("skipped") is not None:
            skipped.add(test)
    if (not tests or root.get("tests") != str(len(tests))
            or root.get("skipped") != str(len(skipped))):
        raise ValueError(f"{directory}: empty or inconsistent test report")
    print(f"{directory.name}: {len(tests)} tests, {len(skipped)} skipped")
    return tests, skipped


def require_exact(label, expected, actual):
    if expected != actual:
        raise ValueError(f"{label}: missing {sorted(expected - actual)[:5]}, "
                         f"unexpected {sorted(actual - expected)[:5]}")


def verify(directory):
    def lane(index):
        return directory / f"connected-evidence-{index}"

    require_exact("Device reports", {lane(i) for i in range(SHARDS)} | {lane("compat")},
                  set(directory.iterdir()))
    expected = discovery(lane(0) / "discovery.txt")
    seen = set()
    skips = set()
    for index in range(SHARDS):
        tests, skipped = report(lane(index))
        if seen & tests:
            raise ValueError(f"Overlapping Android 17 shards: {sorted(seen & tests)[:5]}")
        seen.update(tests)
        skips.update(skipped)
    require_exact("Android 17", expected, seen)
    compat, compat_skips = report(lane("compat"))
    require_exact("Compatibility classes", set(COMPAT_CLASSES), {test[0] for test in compat})
    require_exact("Android 14", {test for test in expected if test[0] in COMPAT_CLASSES}, compat)
    for platform, skipped in (("Android 17", skips), ("Android 14", compat_skips)):
        unexpected = {f"{name}#{method}" for name, method in skipped} - ALLOWED_SKIPS
        if unexpected:
            raise ValueError(f"{platform}: unexpected skips: {sorted(unexpected)}")
    if len(skips) > MAX_SKIPS or len(compat_skips) > MAX_COMPAT_SKIPS:
        raise ValueError(f"Unexpected skip count: Android 17 {len(skips)}, Android 14 {len(compat_skips)}")
    print(f"Android 17: {len(seen)} unique tests, {len(skips)} skipped, no failures. "
          f"Android 14: {len(compat)} compatibility tests, {len(compat_skips)} skipped, no failures.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compat-classes", action="store_true")
    parser.add_argument("directory", type=Path, nargs="?")
    args = parser.parse_args()
    if args.compat_classes:
        print(",".join(COMPAT_CLASSES))
    elif args.directory:
        verify(args.directory)
    else:
        parser.error("expected a report directory or --compat-classes")
