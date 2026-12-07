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

### What Phormi owns, and what it does not

- **A VPN needs a TUN interface and the Android `VpnService` role.** That belongs to an app, not
  to a WebView. Phormi could own it, but that would be "Phormi the VPN app", not the browser. It
  does not: no local TUN, no packet draining, no second tunnel. An earlier build did, and blocked
  the whole phone whenever a VPN was enabled.
- **OpenVPN is free and open source, but it still needs a server.** The client is free; a tunnel
  always terminates somewhere - a VPN Gate volunteer in this case, or your own server.
- Phormi drives the documented `de.blinkt.openvpn` remote API (`OpenVpnController`), which is
  implemented by **OpenVPN for Android**. Two other clients are declared in `<queries>` and tried
  in order - `net.openvpn.openvpn` and `com.openvpn.client` - but neither publishes that API, so
  in practice a working setup means OpenVPN for Android is installed. The screen says so up front
  rather than after a server has been picked.
- `PhormiVpnEngineValidator` answers whether an embedded native engine ships in this APK. It does
  not: the diagnostics sheet reports "No embedded OpenVPN native engine is packaged in this APK."

### What "connected" means

A request is not a connection, so nothing is persisted as one. `PhormiVpnMonitor` runs for as long
as the process does - started from `PhormiRepairApplication`, not from the VPN screen - and derives
the state from two independent sources:

| Source | What it proves |
| --- | --- |
| `ConnectivityManager` default-network callback, testing `NetworkCapabilities.TRANSPORT_VPN` | Whether this device's traffic is actually inside a tunnel. It cannot lie about routing, and it works even if the engine is killed. |
| `IOpenVPNStatusCallback` on the engine's remote API | What the attempt is doing: starting, dialling, waiting for a prompt on the engine's own screen, connected, paused, refused, unreachable, stopped. |

`PhormiVpnStatePolicy.verdict()` turns those two into one statement, strongest evidence first:

1. **A VPN transport carries the default network** → connected. If the engine also reports
   `CONNECTED`, it is Phormi's tunnel; otherwise the tunnel is reported as **not confirmed** -
   "A VPN tunnel is up · not confirmed as Phormi's" - because traffic really is being routed and
   Phormi will not claim credit it cannot verify.
2. **No supported client installed** → said before any server is picked.
3. **The engine refused, or could not reach the server** → reported as two different failures.
4. **A request is open and inside its budget** → "Connecting", with "Nothing is protected until
   the tunnel is up". A request expires after **90 seconds**: a prompt the user walked away from
   inside the engine's app never returns a result, so the screen stops claiming progress instead
   of spinning forever.
5. **An attempt the engine visibly started and then stopped** → "The attempt was stopped". The
   engine's first status push replays its history, so a stop only counts as news once real
   movement has been seen; otherwise a fresh bind would look like a cancelled attempt.
6. **The engine claims `CONNECTED` while the OS sees no tunnel** → called out as a contradiction,
   never repeated as a connection.
7. Otherwise → off. A per-app VPN that is not carrying the device's traffic is mentioned, and is
   not reported as a tunnel.

There is no stored connection boolean any more - an older build kept one, and the monitor removes
the leftover key on start. An open request is a timestamp that expires, so the failure mode a
stored flag caused is gone: Connect disabled forever behind a button that still looked enabled, an
unswipeable "Connected" notification with no tunnel, and a reconnect shortcut that refused to run
because it believed the flag.

Buttons follow the verdict, and both button drawables now have a real `state_enabled="false"`
state - an inert control has to look inert before it is tapped. While an attempt is open the
second button reads **Cancel attempt**, because that is what it does.

### The shade entry

`PhormiVpnNotification.update(context, verdict)` publishes what the policy decided. A verdict that
asks for no notification removes whatever is there, so there is no path that posts and cancels in
the same call - which is what the old `show(connected = false)` did, making the "connecting" entry
invisible and leaving the false "Connected" one as the only survivor. An ongoing entry exists only
for a tunnel the operating system can see, and nothing is posted at all when `POST_NOTIFICATIONS`
has not been granted; the screen says so instead.

### Disconnecting

`OpenVpnController.disconnect()` binds first when nothing is bound. It used to call
`api?.disconnect()` on a null binder - reaching nothing at all - while the screen printed
"Disconnected". The word is now printed only once the OS agrees that no tunnel is carrying traffic.

### Reconnecting

**Features → Reconnect** (`menu_vpn_quick`, `VpnActivity.EXTRA_AUTO_CONNECT`) runs when a profile
is saved, a client is installed, no tunnel is up and no attempt is open. Otherwise the menu row
says why before it is tapped (`reconnectHint`) and the screen repeats it in full
(`reconnectBlockedReason`). A stuck attempt no longer disables it: an expired request is over, so
retrying is allowed.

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

**VPN diagnostics** on the VPN screen prints the verdict, then every input that produced it -
device tunnel, engine report, whether a request is open and for how long, whether the engine
showed movement, which client Phormi is bound to, which are installed, whether notifications are
allowed - and then the embedded-engine check. A claim on that screen can be checked against the
thing that produced it.

## Validation

```bash
python3 tools/audit_project.py   # no plain-HTTP endpoints, cleartext policy is explicit
python3 tools/audit_vpn.py       # state comes from evidence; no stored connection flag
gradle testDebugUnitTest         # PhormiNetworkPolicyTest, PhormiVpnStatePolicyTest,
                                 # PhormiVpnSourcePolicyTest
```
