# Kotlin DNS migration, 2026-12-12

Scope: the non-root VPN packet processor and DNS package. The worker,
service, model, runtime rule database, application ID and update channel
are unchanged. These are debug checks, not a signed release or ESET result.

## Validation

- Strict dependency verification: debug and instrumentation APKs built,
  release and directRelease compiled. Debug JVM: 787 passed, 3 skipped,
  0 failed. Lint: 0 errors, 32 warnings. The DNS wire flag test requires
  Android logging and ran on both emulators, not on the host JVM.
- The separate host VPN runtime fixture passed 14 checks. The strict
  tracked-source license boundary passed.
- Android 15 and 16 each passed 85 tests from packages `org.adaway.vpn` and
  `org.adaway.model.vpn`, with 7 assumption skips and no failures. Enabled
  `adawayLiveVpnSmoke` and `adawayLiveNetworkSmoke` after VPN consent.
  The seven skips cover legacy network callbacks and binding, the explicitly
  offline notification, and separate app-exclusion fixtures.
- An earlier Android 15 package run timed out waiting for RUNNING with
  WAITING_FOR_NETWORK. No connected network was reported, and example.com
  also failed without a VPN. The full group passed after restarting that
  emulator alone and verifying connectivity. No app changes between runs.
  Pre-29 descriptor behavior, physical devices and the full UI suite were
  not tested in this migration.

## Correctness

- KT-DNS-001: the new isolated proxy test sent one query before initialization.
  The pre-migration Java proxy forwarded it (expected 0, actual 1). The Kotlin
  proxy forwarded none. The normal worker initializes first. This test does
  not establish a leak in an active tunnel.
- After normal VPN consent on a disposable Android 15 emulator, the live
  tunnel returned a negative answer with an SOA for a blocked test host,
  redirected a second test host to 203.0.113.42 and returned an upstream
  A record for example.com. The lifecycle test observed start and stop in
  the Home screen without reopening it.
- Android 16 initially had DNS failures including unrelated system downloads.
  Home reported no blocking rules loaded. After switching the emulator to
  mobile data and retrying Update hosts, Home showed 87.7k block rules and
  active protection. With the VPN on, doubleclick.net failed to resolve
  while www.ynet.co.il and ksp.co.il resolved. With the VPN off,
  doubleclick.net resolved. These are DNS controls, not visual ad counts.
- The query queue owns one 65,535-byte receive buffer instead of allocating
  one for every upstream reply. It copies only the received bytes and clears
  the used range before invoking the callback. The mixed-packet timing below
  does not measure this socket path.

## Local timing

Android 15 arm64 emulator, 4 cores, 4 GiB RAM, same test APK, same database.
Alternate installing the previous Java and new Kotlin debug APKs with
`adb install -r`. For each installation run:

```sh
adb shell am instrument -w -e adawayMeasureDns true \
  -e class org.adaway.vpn.dns.DnsPacketProxyRuntimeTruthTest#mixedTrafficKeepsDecisionsIsolatedAcrossWarmCacheHits \
  org.adaway.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s AdAwayDnsTiming:I
```

Each run verifies 3,000 warmup and 12,000 measured requests, alternating
suffix block, exact allow and redirect. Times below are nanoseconds per
call to handleDnsRequest. The event loop records requests without network
access. Packet creation and result assertions are outside the timer.

| Run | Debug build | p50 | p95 | p99 |
| --- | --- | ---: | ---: | ---: |
| 1 | Java | 48583 | 141750 | 299292 |
| 1 | Kotlin | 22958 | 34584 | 75375 |
| 2 | Java | 47875 | 129709 | 282708 |
| 2 | Kotlin | 22958 | 34375 | 66583 |
| 3 | Java | 46083 | 119042 | 264917 |
| 3 | Kotlin | 25125 | 40000 | 116791 |

Java debug SHA-256: `e584c3bd437f023661ccb4fd39c5bbc9659f0d0d29d585b637b3209148d39d4b`.
Kotlin debug SHA-256: `320fb8a922fbeb29270dbf360cf72042cca498949a04769bc3084f27c2510519`.

The new path also removes per-request debug logging. These results cannot
isolate the effect of language choice, predict release performance, or
measure network latency, cold lookups, battery life or web page speed.
