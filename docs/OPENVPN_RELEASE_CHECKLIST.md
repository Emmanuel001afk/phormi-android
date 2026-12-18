# Embedded OpenVPN release and security checklist

This is a release gate, not a legal opinion or a security certification. The Phormi owner is
responsible for approving distribution and for the rights to all Phormi and third-party code.

## Source and license obligations

* Phormi embeds ics-openvpn v0.7.69 at `f669267e2547fddca04d0bc699739137085eb633`.
  Read `third_party/ics-openvpn/doc/LICENSE.txt` and `doc/README.txt`, including the GPL terms,
  upstream's additional terms and exceptions, and the licenses of bundled components. Renaming
  or modifying the engine does not remove copyright or license obligations. Upstream says its
  external AIDL example's Apache license does not apply to an embedded client.
* `embedded-openvpn` packages the upstream license documents and `full_licenses.html`; Help links
  to the latter. The APK workflow checks that `assets/LICENSE.txt` and
  `assets/full_licenses.html` actually occur in both debug and unsigned release APKs. This check
  does not establish that every applicable notice is complete.
* The APK workflow archives the checked-out Phormi sources and recursive ics-openvpn dependencies,
  build configuration and wrapper with the APKs. Before distributing, verify that the archive
  corresponds exactly to the binary, includes all required corresponding source, modifications,
  build/install instructions and notices, and is made available in the manner required by the
  applicable licenses. A GitHub checkout or this checklist by itself does not establish compliance.
* The project currently has no repository-wide license declaration. Confirm authority from all
  copyright holders and select a compatible licensing/distribution approach; if a closed-source
  distribution is required, seek an appropriate alternative license from upstream. Do not ship
  until the owner and qualified legal counsel have approved the approach.

## Security and operational gates

* The former v0.7.62 pin included OpenSSL 3.6.0; OpenSSL published later security fixes in
  3.6.1 and 3.6.2. The upgrade to v0.7.69 replaces it with upstream's OpenSSL 4.1.0, subject to
  successful integration testing and a current advisory review. The engine and its native
  dependencies are pinned for reproducibility, **not** because this version has passed a
  vulnerability review. Review upstream security releases and each shipped
  native dependency before release; update and retest regularly. `openvpn3` is checked out as an
  upstream dependency, while this build selects the OpenVPN 2/skeleton implementation.
* Profiles from public feeds are untrusted. Phormi accepts a narrow set of directives and inline
  credential blocks, and refuses scripts, plugins, local-file references and unknown options.
  This is defense in depth, not a security audit of the upstream parser or OpenVPN. A profile's
  CA and chosen server come from the feed; a compromised feed or untrusted volunteer operator can
  compromise the privacy or integrity of traffic. HTTPS to destinations is still important.
* VPNGate servers are run by volunteers, not by Phormi. Availability, logging and confidentiality
  are not guaranteed. The profile/sample checks are not a certification of every server.
* Test consent denial/revocation, malformed profiles, cancellation, reconnection after network
  loss, process death, Android version differences, DNS and both IP families, and actual app
  traffic before distribution. There is no demonstrated always-on kill switch; no leak-proof
  guarantee should be made from a successful connection test.
* Release builds here are **unsigned**. Use an approved signing process and verify the final
  delivered artifact and certificate with `tools/verify_apk_signature.py`. Check the current
  Android foreground-service rules and relevant store policies before shipping.
