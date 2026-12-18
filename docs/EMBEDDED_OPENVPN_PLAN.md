# Embedded ics-openvpn: integration investigation

Status: **updated embedded engine passed controlled and public-server emulator checks** on the working branch. This is not a release-readiness or security certification; see the remaining gates below.

## Upstream and licensing

Upstream [ics-openvpn](https://github.com/schwabe/ics-openvpn) v0.7.69 is pinned at commit `f669267e2547fddca04d0bc699739137085eb633`; its native dependencies are pinned by its own submodules. This version must receive an ongoing security-update review. Its `doc/LICENSE.txt` identifies GPL v2 terms with additional terms and exceptions, and its `doc/README.txt` distinguishes embedding the engine from using the external Apache-licensed API. It requires checking the licenses of bundled components as well. Phormi has no repository-wide license file. Before distributing an integrated build, the project owner should ensure they have the necessary rights in all Phormi code and dependencies, satisfy applicable source, notice and distribution obligations, or obtain an alternative license from the upstream copyright holder. Publishing a repository alone is not automatically proof of compliance.

## Build work

The upstream project is an Android **application**, not a supported AAR. Its engine includes Android Java/Kotlin, resources, a VPN service, OpenVPN native components, and several pinned Git submodules. A proper integration needs a maintainable, pinned source import or fork; an adapted Android library module and manifest; and CI checkout of the native submodules. Upstream's build requires Android SDK/NDK, CMake, SWIG and native tooling. Upstream v0.7.69 declares SDK 37 and NDK 30, while Phormi builds its embedded sources with SDK 36 and NDK 29. Their compatibility must be validated by the build and device tests rather than assumed. Native builds and license notices must be included reproducibly for every supported ABI.

Avoid wholesale manifest merging: upstream declares exported activities and an external control service, package-query permissions, its own Application, and other app-specific components. Add only required components and permissions, protect the `VpnService` with `BIND_VPN_SERVICE`, and validate the selected foreground-service type and Play requirements for the actual implementation. Keep external control interfaces unexported or remove them unless specifically required.

## Runtime work

1. Parse the selected VPNGate profile using the embedded engine's parser and reject unsupported or unsafe directives with a useful error. Do not claim universal profile compatibility.
2. Request Android VPN consent from a foreground activity. Start the foreground service only after approval, and handle denial, revoked permission, process death and user cancellation.
3. Route engine status and stop/reconnect actions into `PhormiVpnMonitor`; retain the distinction between a request, engine progress and an OS-confirmed tunnel. An arbitrary other application's VPN is not proof that Phormi's tunnel is active. Avoid activity-lifetime ownership of the service and avoid leaking profiles or credentials to logs.
4. Update the UI, diagnostics, policy tests, audit scripts and notifications to describe the embedded engine. Remove the external API bridge and package queries only when the replacement passes verification.
5. Disclose that public VPNGate servers are volunteer-operated and that availability and privacy are not guaranteed. Android allows only one active VPN per user/profile; another VPN may be replaced.

## Verification before declaring complete

- Build clean debug and release APKs with pinned source and all supported ABIs; inspect the APK for actual native binaries and license notices.
- Exercise consent accepted/denied, malformed and unsupported profiles, connection failure, disconnect, retry, process/activity recreation and airplane/network changes.
- Test against a controlled OpenVPN server, verify network routing and DNS/IPv4/IPv6 behavior and test VPNGate profiles separately on real devices and an emulator. Never claim a kill switch or leak protection without demonstrating it.
- Run existing JVM, source audits and device tests. Record exact Android versions, ABIs, server profiles and results. Confirm current platform foreground-service rules and store policy before release.

## Verification recorded

The v0.7.69 upgrade passed [controlled build and device run 50339467684](https://github.com/Emmanuel001afk/phormi-android/actions/runs/50339467684): debug and unsigned release builds, JVM tests, packaged native binaries/notices, and three Android 10 x86_64 device tests, including DNS, IPv4, IPv6, malformed and unreachable profiles, server-restart recovery and reconnect. The separate [public VPNGate run 50339480882](https://github.com/Emmanuel001afk/phormi-android/actions/runs/50339480882) passed one test with no skips, including an HTTPS request over at least one live VPNGate profile.

The following earlier runs used v0.7.62 and are retained as historical context.

GitHub Actions [run 50145721712](https://github.com/Emmanuel001afk/phormi-android/actions/runs/50145721712) passed the debug build, JVM tests, packaged native library checks for arm64-v8a, armeabi-v7a and x86_64, and 3 Android instrumentation tests on an Android 10 (API 29), x86_64 emulator. The controlled-server test exercised Phormi's monitor and activity consent flow, connected over UDP to a disposable OpenVPN server using inline certificates and AES-256-GCM, received HTTP traffic from an address reachable through that tunnel, and verified disconnect. No separate VPN client app was installed for the test.

GitHub Actions [run 50328877577](https://github.com/Emmanuel001afk/phormi-android/actions/runs/50328877577) additionally built the unsigned release APK and checked the native binaries and bundled license files in both APKs. On an Android 10 x86_64 emulator, the controlled server pushed default IPv4/IPv6 routes and DNS; the test fetched HTTP over IPv4 and IPv6, resolved a synthetic hostname through the VPN DNS server, disconnected, then repeated the connection and checks. These are controlled-path tests, not comprehensive leak tests or tests of automatic recovery after network loss.

GitHub Actions [run 50333519601](https://github.com/Emmanuel001afk/phormi-android/actions/runs/50333519601) ran one public VPNGate instrumentation test (zero failures or skips): at least one live community-feed profile connected and carried an HTTPS request on an Android 10 x86_64 emulator. This best-effort check runs separately because public volunteer servers may be unavailable. Inspection of 98 profiles from the community mirror found the same basic directive set in each; neither observation proves all servers are compatible or safe.

In [run 50333632656](https://github.com/Emmanuel001afk/phormi-android/actions/runs/50333632656), the controlled-server test restarted the server and observed the embedded engine report interruption and reconnection before HTTP traffic resumed. It also rejected a malformed profile, cancelled an unreachable-server attempt without reporting a connection, and successfully connected again. These tests do not cover every network-loss, permission-revocation or process-death case.

These results do not prove arbitrary VPNGate servers work, that all traffic or DNS is protected in all configurations, or that the app implements a kill switch. Physical devices, other Android versions and ABIs, recovery across different network changes, further failure cases and release/security approval remain open. The local environment has no Android toolchain or device; GitHub Actions provides the build and emulator. See `docs/OPENVPN_RELEASE_CHECKLIST.md` for signing, source and licensing gates.
