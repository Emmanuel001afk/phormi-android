# Networks, local pages, data saver and VPN

## Opening LAN pages (the transfer-server case)

`PhormiNetworkPolicy` decides what the browser may open. It is deliberately explicit
instead of relying on a hidden framework default.

| Address | Behaviour |
| --- | --- |
| `https://…` | Always allowed. |
| `http://localhost`, `127.0.0.1`, `::1` | Allowed, marked "Not secure". |
| `http://192.168.x.x`, `10.x.x.x`, `172.16–31.x.x`, `169.254.x.x`, `100.64–127.x.x` | Allowed, marked "Not secure". |
| `http://name.local`, `.lan`, `.home.arpa`, `.internal` | Allowed, marked "Not secure". |
| `http://singlename:8080` (no dot) | Allowed, treated as an on-network device. |
| `http://public-site.com` | **Asks once**: "Open this address over HTTP?" with Continue / Cancel. Continue remembers the host until you clear it. |
| `file:`, `javascript:`, `intent:`, empty | Refused with an explanation. |

Settings → **Networks and data** has:

- **Flag local-network HTTP pages** (default on) — labels LAN pages as a local network in
  site information. Unticking it cannot make a LAN address unusable; it only removes the
  convenience label.
- **Allow again: HTTP sites I blocked** — clears the remembered hosts.

The policy is applied to address-bar loads, link clicks, restored tabs/history,
incoming browser intents, app/AI navigation, and Ghost mode. A main-frame request is
also checked before WebView opens its socket, including redirect targets, so a direct
`loadUrl` or an HTTPS-to-HTTP redirect cannot silently skip the warning.

The OS-level `network_security_config.xml` permits cleartext at the platform layer;
the browser policy above gates public HTTP before the top-level request proceeds.
Private-network HTTP remains usable, but the **Flag local-network HTTP pages** setting
controls the extra local-network label in site information. Turning it off does not
block the page; it is still identified as unencrypted HTTP.

The security chip in the address bar shows `!` with "Not secure" for any HTTP page and
the site-information sheet explains the connection state.

## Data saver

WebView has no compression proxy, so Phormi does not claim one and shows no invented
percentage. Data saver is a real local subset, chosen from **Features → Data saver**
(the browser owns the setting; Browser settings only reports the current mode).

| Mode | What changes |
| --- | --- |
| **Off** | Normal browsing. `LOAD_DEFAULT`, autoplay allowed, images load. |
| **Standard** | Prefer the disk cache (`LOAD_CACHE_ELSE_NETWORK`), and media requires a tap before it starts. Images still load. |
| **Text only** | Standard + image requests are **refused before download**, plus a CSS guard so existing documents hide image boxes without collapsing the layout. |

The old `always` value written by earlier builds is still read as Text only.

### Three details that make it real

- **Images are refused at request time.** `WebSettings.blockNetworkImage` is deprecated
  and does nothing from API 30, so the previous build hid images that had already been
  downloaded — saving layout, not data. `shouldInterceptRequest` now returns a 1×1 PNG
  for image requests, so the bytes never cross the network. Main-frame documents are
  never blocked, and `data:`/`blob:` images are left alone because they cost nothing.
- **A refresh still refreshes.** `LOAD_CACHE_ELSE_NETWORK` will happily serve an expired
  copy forever. Tapping ↻ (or pulling) reloads with the cache bypassed and restores the
  saving preference on the next page start, so a stale page is never un-refreshable.
- **Turning the saver off actually restores images.** The block is a document-start
  script, and those are permanent unless removed. Each WebView keeps its
  `ScriptHandler`, and switching to Off or Standard calls `remove()`, so a page cannot
  stay image-less because it once ran under Text only.
- **The mode change says what it costs.** A live document cannot be un-blocked in
  place, so switching mode reloads the current page. The chooser states that instead of
  letting the user discover a jump. Picking the mode already active does not reload.

The mode applies to every live tab immediately and to new tabs on creation. It never
proxies, rewrites or uploads browsing data.

## VPN

Phormi includes the ics-openvpn engine and runs its own Android `VpnService`. Android asks the
user for VPN permission; no separate VPN application is needed. The source is pinned in
`third_party/ics-openvpn` with its native dependencies. Engine and third-party licenses are in
Help → OpenVPN licenses and notices. The server still needs to be available: VPN Gate exits are
operated by volunteers and their privacy practices vary.

The engine reports its status and `PhormiVpnMonitor` watches Android's `TRANSPORT_VPN` networks.
A request is not a connection and an unanswered request expires after 90 seconds. On Android 12+
the owner UID is checked; another app's VPN is not claimed as Phormi's. When Android doesn't
identify an owner, the tunnel is explicitly **not confirmed** as Phormi's. A VPN transport alone
does not establish complete DNS, IPv6 or leak protection. Starting this VPN can replace another
VPN because Android permits only one active VPN per user profile.

Downloaded profiles are filtered before passing them to the upstream parser; unsupported script,
plugin and local-file directives are rejected. Some profiles need credentials or options the
embedded UI does not support and will be refused. The Android VPN permission can be denied or
revoked. No kill switch is claimed.

### The server list

| Rule | Why |
| --- | --- |
| HTTPS only, both feeds | A plain-HTTP mirror of the same endpoint was the reason the app once needed a global cleartext exemption. |
| Columns are found **by name** from the header the feed publishes, with the documented fixed order only as a fallback | The `Message` column is free text from volunteers and already ships quoted values. A comma inside one shifts every later column with a naive split, and the base64 profile lands in the wrong place - then goes to a VPN engine. |
| A decoded profile must contain `remote <host>`, a CA and a transport directive | Base64-valid garbage is what a shifted column produces. It is refused at selection time, not by the engine later. |
| Both feeds are fetched at once, inside one 25 s budget, each reporting separately | "All VPN sources empty or offline" told nobody which source failed or why. The list line now reads e.g. `VPN Gate: 99 (1.3 MB read) · Community mirror: timed out`. |
| The result is cached for 10 minutes, and a stale cache is published with its age | Each feed is roughly a megabyte; reopening the screen used to download both again. |
| Data saver **Text only** does not fetch unless Refresh is tapped | The list is a real download, and the user already chose the mode that refuses them. |
| Rows show the operator's ping as `ping 17 ms as measured by the operator`, plus who runs the exit node and how long they keep logs | Those numbers are measured at the operator, usually in Japan, not here - and a privacy tool that hides who runs the exit node and that they keep two weeks of logs is not doing its job. |
| The saved server stays highlighted in the list | It survived in preferences and nowhere on screen, so reopening the VPN left the user guessing which row was theirs. |

### Diagnostics

The VPN diagnostics show the operating system's tunnel evidence, engine state, request age,
notification permission and detected native engine files. Detecting libraries alone does not prove
a connection.

## Validation

```bash
python3 tools/audit_project.py   # no plain-HTTP endpoints, cleartext policy is explicit
python3 tools/audit_vpn.py       # state comes from evidence; no stored connection flag
gradle testDebugUnitTest         # PhormiNetworkPolicyTest, PhormiVpnStatePolicyTest,
                                 # PhormiVpnSourcePolicyTest
```
