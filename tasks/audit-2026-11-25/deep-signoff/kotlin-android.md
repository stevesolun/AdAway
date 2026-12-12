# AdAway 13.5.14b: Android migration and verification

December 12, 2026. This is **beta evidence**, not stable sign-off. The supported
validation target for this pass is local DNS filtering on non-root Android.
The [Galaxy investigation](galaxy-install-review.md) separates the previous
public build from the candidate. No experiment here establishes the reason ESET
interrupted the user's download or install on Samsung firmware.

## Scope and compatibility

- The app has 195 Kotlin production source files and the release stub has four.
  No Java source remains under either `src/main`. Tests can still call the
  Kotlin code from Java. Generated Room sources, Android resources, build
  tooling, dependencies and the native modules are not language-migration targets.
- Gradle uses JDK 21, built-in Kotlin and KSP for Room. The conversion retained
  the [version 32](../../../app/schemas/org.adaway.db.AppDatabase/32.json)
  identity `22b2397a4159629572f0696fa71d27b6` in debug, release and directRelease.
  [Version 33](../../../app/schemas/org.adaway.db.AppDatabase/33.json) has the
  same identity. A new data-only migration follows the existing 31 steps:
  it invalidates local freshness for cached subscriptions so the next permitted
  refresh rechecks their contents. It never rewrites the user's personal rules.
- [DNS conversion](kotlin-dns.md) records the baseline. DNS now uses a single
  read snapshot per decision, invalidates the old cache by replacement and
  discards results from retired workers. A failed rule lookup returns a local
  DNS failure rather than forwarding an unchecked query.
- Importing a document no longer needs a working network. A stale row refresh
  cannot clear a disabled filter. Manual selection, scheduled refresh and
  receipt handling are tested separately. A separate hosts-file installation
  is not performed by the document reader.

## Scale

Three Android 15 emulator runs, debug build, generated local input. Measurements
are elapsed times on this host, not a hardware requirement, speedup claim, or
page-load or network latency benchmark. Different fixtures are not an A/B test.

| Test and instrumentation argument | Observed result |
| --- | --- |
| `SourceLoaderPerformanceTest#vpnImportSkipsRootCopiesAndResolvesFromThePublishedGeneration`, `adawayPerfVpnLines=5000000` | 5,000,000 mixed lines; 4,750,000 accepted; 4,500,000 active after deduplication. Parse 283,581 ms; validate, count and publish 38,297 ms; VPN sync 1 ms. No root stage, root copy or large materialized runtime copy. |
| `VpnPublicationTest#optInFiveMillionVpnRulesWithDefaultWildcards`, `adawayVpn5M=true` | Actual source import of 5,000,000 distinct blocked hosts with default wildcard rules. 189,890 ms to return; first 100 distinct VPN model queries 37 ms combined. Asserted all rows active and no root copies. |
| `SourceLoaderPerformanceTest#parseInsertSyncAndRootApply_requestedScale_recordsBenchmark`, `adawayPerfLines=5000000` | 4,500,000 runtime rows; 2,375 progress events; parse 117,120 ms, sync 6,205 ms, local export 2,345 ms and 150,601,704 bytes. No privileged apply or rooted-device claim. |

The mixed benchmark checks that staged rows are invisible before publication.
Its 500 direct DAO queries bypass the VPN LRU. Exact matches, children of three
suffix formats and clean names have asserted results. Median 137 microseconds,
p95 494 microseconds, maximum 1,138 microseconds. Separate probes checked that
a child of an exact rule stayed allowed and the redirect target was preserved.
The default small regression uses 2,000 lines; large runs require explicit
arguments on a disposable emulator with ample storage.

Repeat during final QA: the mixed VPN run on Android 15 took 141.431 s
including the assertions. It accepted 4,750,000 lines and published 4,500,000
active rows. Parse 111,720 ms, validate/publish 29,339 ms, VPN sync 3 ms;
500 direct queries had median 196, p95 1,204 and maximum 5,702 microseconds.
This repeat predates the final directory URL selection and wording changes.

Android 14 rerun with the revised app: all four checks at 100,000 and
1,000,000 lines passed, including carry-forward, duplicate handling and local
IPv4/IPv6 export. The VPN path published 90,000 and 900,000 active rows.
For the million-line fixture the VPN parse took 34,585 ms, validation and
publication 6,683 ms and sync 1 ms. Of 500 direct lookups the median was
243 microseconds and p95 was 1,951 microseconds.

The Android 14 five-million-line mixed run also passed: 4,750,000 accepted,
4,500,000 active. Parse 156,079 ms, validation and publication 31,965 ms,
sync 3 ms. The 500 direct lookups had median 312, p95 783 and maximum
1,091 microseconds. These are rule engine timings, not network or page loads.

Another Android 14 run during concurrent suites and a build, after upgrading
the parser and database, again passed with 4,750,000 accepted and 4,500,000
active. Parse 220,990 ms, validation and publication 130,299 ms, sync 9 ms.
The 500 lookups had median 2,054, p95 11,793 and maximum 132,402 microseconds.
This predates the final spaced-selector and feedback changes. These timings
demonstrate variability under contention, not a performance guarantee.

## Targeted device checks

Counts below refer to focused invocations during development. They overlap
with each other and the full suite and must not be added to its total.

- Android 11: 40 Discover and category cases, 67 database and importer cases,
  32 personal-rule and domain checks, 17 backup checks and four live VPN
  settings checks passed. The live recovery, tunnel and DNS run passed ten
  and skipped its deliberately offline case; that case passed separately with
  Wi-Fi and mobile data off. Two separate app UIDs exercised VPN exclusions.
- Android 11: all 15 cases in `scripts/tests/check_schedule_backup_queue.py`
  matched the sampled Android pending queue using the local transport. Absence
  is bounded by the sampling window, not proof no future backup can occur.
- Android 14: 49 source/receipt and offline cases passed. Nine notification
  cases covered foreground, background, new task, completed, grouped, cancel,
  retry, canceled directory failure and denied notifications. The real Android
  download provider delivered an untrusted fixture that did not reach install.
- Android 15: the local Android backup transport backed up seeded settings.
  Clearing only the disposable test app, restoring the local set and asserting
  the restored state passed, including schedules that must remain disabled.
  This is not a Google cloud restore or a physical-device test.
- The same-document regression failed before the fix for the separate Apply
  path and passed afterward on Android 14. Its companion verifies the VPN
  neither starts nor shows an unnecessary prompt.
- Android 11: 95 updater cases passed, including real provider handoff of
  untrusted bytes, staged permission denial and delayed calls. Four focused
  checks initially failed: missing explicit installer MIME type, and stalled
  provider enqueue, polling verification and permission-return verification.
  The retry tests keep the original call blocked until a new transfer starts.
  No late installer or deletion of the replacement was observed.
- Android 11: all 44 schedule cases passed. Both global and targeted updates
  revalidate row identity and successful retrieval before advancing a URL
  schedule. Android 14: all 48 selected directory cases passed. The
  delayed-ledger regression uses a flushed recorder; a preliminary test that
  did not flush the recorder was discarded. Rotation during preparation of
  a 6,000-ID command can cancel it before it reaches WorkManager.
- Android 11: the same switch tap and test APK stored a cached archive URL
  with the earlier build and the usable raw mirror after the path fix.
  The 23-case rerun passed including ordinary bulk rejection, explicit retry,
  old-worker cancellation, removal persistence and the Home counters.
  A preliminary assertion about the return value of performClick was not
  used as evidence. The regression checks both Room and the URL cache.
- Home navigation initially timed out on Android 14 and reproduced on 11:
  a reserved IP rendered the legacy correction notice instead of the bare
  host expected by the test. Screen inspection confirmed the correct tab.
  Separate valid and legacy fixtures now assert exact text after recreation.
- Android 15 notification rerun: permission denied, foreground, background,
  new task, completed, grouped, cancel, retry and directory failure after
  cancellation passed. The permission was restored between test sessions.

## Integrated regression checks

- Before the new parser cases the default strict JVM run passed 914 and
  skipped three live tests. After the fixes a fresh full run with
  `ADAWAY_LIVE_GIT_TESTS=true`, strict dependency verification and no build
  cache passed **919/919**, including public GitHub, Gist and GitLab metadata.
  The 17 tracker checks also passed separately after the final evidence edit.
  The host Python suite passed 142/142, the release cleanup suite covered 24
  mocked scenarios and the real GitHub CLI accepted the attestation policy
  arguments. The latter required the local SDK environment and does not prove
  provenance of a hosted file. Debug lint: no errors, 90 warnings, 31 hints.
  The largest warning groups were 65 Kotlin convenience API suggestions
  and 14 unused resources.
- The two superseded 1,031-case runs (Android 14 and 15) each had 1,004
  passes, 26 skips and the one invalid redirect fixture failure above.
  The subsequent 1,034-case Android 14 suite passed 1,008, skipped 26 and
  failed none. The two new progress tests below were not in that build.
- KT-HOME-001: on a signed Android 15 fresh install the terminal bar remained
  for minutes. A test holding the writer during timeout reproduced this on
  Android 11 (8 passed, 1 failed). The fix passed all 9 publication cases,
  including a second import overlapping the old timeout.
- KT-UI-005: all 23 checker cases passed on Android 11. Android 14 rendered
  the revised English and Hebrew More and Domain Checker screens at 1.6 font
  scale; the subtitle wraps and the input and Check button remain visible.
  The separate [DNS comparison](galaxy-install-review.md#local-14b-walkthrough)
  explains why the result is labeled a rule preview.
- The Android 11 recovery, lifecycle and tunnel rerun passed 10 cases with
  the explicitly offline-only test skipped. That test passed separately
  after disabling both emulated networks, which were then restored.
- The revised release [installed over public 12b](galaxy-install-review.md#revised-signed-14b)
  on Android 11, with a disabled source and a personal rule preserved.
  Repeated 95 updater tests and three bound-network cases on Android 11,
  and 55 bulk, recovery and unsupported-rule tests on Android 14: all passed.
- Two UI fixtures now use their own database for Update All. Adding a second
  document reproduced the restored-file test's row-order assumption on
  Android 14. Both classes passed together after correction on Android 11
  and 14, 14 cases per device in opposite orders.
- A new release-body check failed against the prior workflow. With the
  disclosure included, all 81 security package tests passed. Both changed
  workflows passed actionlint. Parsed the local PowerShell pre-tag sample
  and checked positive and negative commands for all five exit-code guards.
- Android 14 after the progress fix: 1,010 passed, 26 skipped, zero failed.
  Android 15 with the revised wording but before the final test fixes:
  1,009 passed, 26 skipped, one failed (KT-QA-004). Android established
  `tun0` at 16:42:52.115 guest time, the worker published RUNNING at .118,
  and ConnectivityService began attaching the interface at .161. A single
  snapshot between those events raced. Home already observes capability
  updates. The test now waits up to the same 20 seconds for foreground,
  RUNNING, VPN ownership and the interface together on start and resume.
  Ten online cases passed, followed by ten separate successful executions
  of the start/stop/resume case on 15. No production assertion changed.
- The 1,036-test Android 14 rerun after the wording and isolation changes
  again passed 1,010 and skipped 26. Android 15 exposed KT-QA-005: running
  the real local update action before the synthetic Stop and Pause cases
  reproduced it on 14. Resetting the prior timer in the fixture allowed the
  same sequence to pass once and then six more times with the same assertions.
- The next complete 1,036-case Android 15 run recorded 1,009
  passes, 26 skips and the single KT-QA-005 failure. The earlier VPN lifecycle
  race did not recur.
- KT-HOME-002 and KT-HOME-003: standalone and targeted database rebuilds
  retained a busy message after completing. Both initial tests reproduced
  the lingering message. Review also exposed an old check publishing after
  a new mutation and an idle event preceding status cleanup. Both reproduced
  in deterministic Room tests. The combined 39-case Home and source group
  passed, then the extended 15-case publication group passed including an
  injected failed metadata write, cancellation, overlap and rollback.
- The first strict run after adding MIG-001 passed 916/917. The release
  tracker failed to name the remaining open proof. Corrected the status and
  verified the 17 tracker cases, without changing the evidence gate.
- Before the filter parsing fix, both Android 14 and 15 completed 1,042
  cases each: 1,016 passed, 26 skipped, no failures. The earlier Home and
  lifecycle failures did not recur.
- Two earlier Android 14 test recordings contained process crashes before
  the fixes: a stale foreground start missed its acknowledgement deadline
  (KT-VPN-007), and a mistyped telemetry switch crashed Settings while
  inflating the screen (KT-PREF-001). On the final debug pair the four
  VpnRecoveryInstrumentedTest cases and RestoredSettingsInstrumentedTest
  passed together without a new crash. These overlap the full suites.
- A preliminary manual Android 14 instrumentation launch four seconds after
  installation ran while credential storage was locked. MonitoringInstrumentation
  reached application startup before preferences were available. Discarded
  that run and repeated after unlock. Wait for `am get-started-user-state 0`
  to report `RUNNING_UNLOCKED`, not just an ADB connection. The app registers
  for boot completion, not locked boot. The signed Android 16 reboot check
  is recorded in the [upgrade review](galaxy-install-review.md#filter-upgrade-on-signed-candidates).
- KT-PARSE-001 through 003: two of 85 parser tests and four of five
  focused device cases failed against the earlier parser. After correcting
  scriptlets and redirects, an additional spaced selector still failed one
  of 85 JVM and one of five device checks. After fixing both forms, 323 JVM
  tests and 12 Android 14 cases passed. They cover mixed block and allow
  lists, rollback on unsupported-only revisions, localized feedback, old
  database migrations and the refresh retry. A successful full response
  permits conditional requests again. A failure leaves the existing rules
  in service and the list due for another attempt.

- With the Room 33 upgrade, Android 14 finished 1,047 cases: 1,021 passed,
  26 conditional skips and no failures. The final spaced-selector and feedback
  changes passed the focused 323 JVM and 12 device checks above. The final
  unfiltered Android 14 and 15 runs are reported separately in the pull
  request together with the protected CI results.

- KT-QA-006: [Android 14 CI](https://github.com/stevesolun/AdAway/actions/runs/48994955066/job/150702278053)
  failed before the archive mirror test injected its tap. Android 16 at
  1080x1920 and 420 dpi reproduced the same visibility assertion. Reusing
  the existing header collapse and row positioning, then waiting for the
  entire switch, passed on that viewport with the real input and subscription
  checks intact. This follow-up changes instrumentation, not the app.

## Signed interaction checks

These December 12 checks supplement the older control inventory. They do
not turn a passing test into a claim about every variant. All used the
revised local 14b, not the historical candidate or a hosted artifact.

| Controls | Observations |
| --- | --- |
| P-05, PU-05 | Android 11: verbose logging persisted on reopen and was restored to off. Sending crash reports was unavailable. Disabling periodic hosts updates disabled Sync on update. Restored the original switches. No wall-clock delivery claim. |
| P-07, G-02, G-04 | Preferences opened DNS Log. Started recording, queried four names through the tunnel, refreshed and saw both blocks and both allowed names. Paused, sorted twice, retained the same names, got the long-press copy confirmation and verified the HTTPS handoff for example.org. Cleared the log; Back returned to Preferences. No clipboard read or browser terms accepted. |
| P-08 | Help and Support handed the browser GitHub and PayPal HTTPS links respectively. No transaction or sign-in. |
| N-05 | The VPN notification opened Home. Pause restored resolution of the personal block and DoubleClick. Resume from the stopped notification blocked both again, leaving example.org available. |
| S-04, S-05, S-06 | Long-press shortcuts reached Preferences and DNS Log on Android 11 and Your lists on 15. All three were registered on 11 but only two displayed alongside the VPN notification. |
| WF:SITE-001 through 003, partial | Android 16 with the custom list and three defaults: Chrome displayed and scrolled Ynet and Walla. Left the cookie banner untouched. KSP reached the privacy screen. No claim about cosmetic filtering, consent-gated content or every site. |
| Discover multi-select | Android 15: checked two DNS-safe lists, confirmed Subscribe selected, and both loaded without a manual update. Show subscribed retained both. Cancel preserved both subscriptions. Confirming removal restored the three defaults and about 87,700 blocked hosts. DoubleClick remained blocked and example.org resolved. Home incorrectly retained the sync message (KT-HOME-002). |

## Release decision

Do not label a build stable without the [release gates](../../../RELEASING.md#stable-releases),
including a release-matched physical device run. A clean emulator scan does
not override an antivirus warning. Do not disable protection or install an APK
that a device blocks. The [review ledger](../files.csv) distinguishes reviewed
files from unreviewed or changed evidence. The [defect log](../bugs.csv) is the
record of the individual findings and their verification status.
