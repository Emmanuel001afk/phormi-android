# Phormi for desktop

The Windows desktop browser, rendering through the operating system's own webview —
**WebView2** on Windows, WebKitGTK on Linux, WKWebView on macOS — reached through **pywebview**,
which asks the platform for a webview instead of shipping one. That is the same arrangement the
phone has with Android WebView, and it is the reason this build is small: no browser engine is
bundled, so the engine gets its security updates from the operating system, not from us.

The deliverable is one file, `PhormiDesktop.exe`, built by CI on `windows-latest` and published as
the `PhormiDesktop-windows` artifact.

---

## The two rules that shape everything

**One window is one profile.** pywebview decides where website data goes *once per process*:
`webview.start` writes `private_mode` and `storage_path` into module state, and the platform module
reads that state when it builds the webview (`platforms/winforms.py:740-757`, which turns
`storage_path` into WebView2's `UserDataFolder`). Two profiles in one process are therefore not
difficult, they are impossible. So a tab that belongs to another environment opens that
environment's own window, and a private session is a process of its own — the desktop version of
the phone's `:ghost` process split.

**A refusal is a sentence, not a greyed-out button.** Where the webview cannot do something, the
app says what it cannot do and why, in words the user can act on, and says what was *not* done:

> WKWebView's private mode clears the website data of the store your normal browsing uses, so a
> private window would log you out of everything else. Nothing was erased and normal browsing is
> unchanged.

That sentence exists because of a bug the Android app shipped and then removed: a "private" window
that erased the user's normal browsing to make itself private. A control that cannot work is not
drawn as a control that might.

## Layout

On Windows with WebView2, the two-row desktop toolbar and tab views are hosted in one resizable
WinForms shell with native window controls. The toolbar itself is trusted HTML, not native WinForms
buttons. They move, resize, minimize and close together. Browser tools have a categorized sidebar
(or horizontal navigation on narrow windows), while Windows manages the outer frame. The previous build used separate top-level
windows for the toolbar and each page, which explains why they appeared separated. Other
pywebview renderers still use that older layout. Each website remains a distinct WebView2 view
without access to the privileged toolbar bridge; the bridge exposes only an explicit API.

The Windows adapter pins pywebview 6.2.1 and defers WebView2 controller initialization until the
native parent is ready. It contains an adaptation of pywebview's BSD-licensed initialization;
its full license is in `third_party/pywebview-LICENSE.txt` and is bundled with the executable.

## The package

| Module | What it decides |
| --- | --- |
| `policy.py` | The rules shared with the Android app: environment names, which environment a new tab belongs to, what a delete costs and how it is worded, the private-directory guard, the search table, the omnibox heuristic. Pure stdlib. |
| `platform.py` | Which webview the OS handed us, and what it may be asked to do — with the pywebview source lines each capability is read from. |
| `storage.py` | Where a profile's website data lives, and what may be deleted. |
| `persistence.py`, `tab_groups.py` | Per-profile tabs, named groups, colours, notes and membership; private sessions never persist them. |
| `history.py`, `downloads.py` | Per-environment history and download records; private sessions never write them. |
| `library.py`, `page_tools.py` | Per-environment collections, saved scroll positions and page outlines; private libraries are memory-only. |
| `capsules.py`, `accounts.py`, `mail_lab.py` | Portable tab snapshots, account-provider shortcuts, and explicit session-only disposable mail. |
| `ask.py`, `news.py`, `suggestions.py`, `reader.py`, `translation.py` | Explicit provider chat, on-demand feeds, privacy-aware autocomplete, local text extraction and consented third-party translation. |
| `private_lock.py` | Cross-process leases preventing concurrent Ghost or named-environment processes from deleting a live profile. |
| `windows_shell.py`, `windows_webview.py` | The Windows-only shell and pinned, attributed WebView2 initialization adapter. |
| `settings.py` | The choices that belong to the user rather than to one profile: the search engine and the standing new-tab environment. |
| `session.py` | What this process is, the command line that starts another profile's process, and whether this process may start at all. |
| `browser.py` | Tabs, navigation, environments, Ghost — written against an injectable `Backend`, so it is testable with no display. |
| `layout.py` | Where the bar and the page sit. Arithmetic, so a test can check it without a screen. |
| `chrome.py` | The chrome bar's HTML/CSS/JS, as one self-contained string. |
| `notify.py` | How a sentence reaches the user when a windowed `.exe` has no console — and how it knows when nobody is there to read one. |
| `backend_pywebview.py` | The only module that imports `webview`. |
| `launcher.py` | The entry point **of the `.exe` only**. A packager runs the script it is given with no parent package, so the package's own `__main__.py` cannot be that script: its relative imports would fail inside the bundle while working everywhere else. This imports the package by name and catches a failure to import it at all. |
| `start_page.py` | The desktop new-tab page and local home search. Loaded as HTML, never fetched, and given no bridge, because the page window later holds websites. |
| `windows_vpn.py` | Reads Windows VPN profiles and opens Windows-managed VPN controls; never stores VPN passwords. |
| `vpn_directory.py` | Explicitly requested public VPN Gate and community mirror directory preview; does not connect or execute profiles. |
| `__main__.py` | The entry point of `python -m phormi_desktop`: resolve the webview, decide whether the process may start, create windows, run, then forget a private directory. |

Everything that decides anything is importable without a display, which is why the suite runs on a
headless CI job.

## The shared contract

`tools/policy_vectors/` holds 1,170 decisions — environment names, new-tab targets, delete plans,
private directories, availability, the search table, the omnibox heuristic — **generated from the
shipping Kotlin** (`PhormiEnvironmentPolicy`, `PhormiGhostPolicy`, `PhormiTabOverview`,
`PhormiSearchProviders`, `PhormiNavigation`), not written by hand. Two suites read the same files:

- `desktop/tests/test_policy_parity.py` asks the Python port;
- `app/src/test/java/com/uong/phormi/PhormiDesktopParityTest.kt` asks the Kotlin originals, in CI,
  on every commit.

Change a rule on one side and one of the two goes red. Regenerating means compiling the policy
objects plus a printer and running it — and it **must** run with `-Dstdout.encoding=UTF-8`, because
a JVM whose stdout is not UTF-8 turns the non-ASCII cases (`café`, an emoji) into `?`, and a
corrupted input still produces a plausible-looking expected value.

What is shared is limited to rules that mean the same thing on both platforms. What differs is the
platform's answer to "can you isolate storage at all": on Android that is an API level
(`sdkInt >= 28`), here it is which webview arrived. The *composition* of that answer with the
storage answer is shared, and the vectors pin the composition rather than the input.

## Capability matrix

Every row is a fact read out of pywebview 6.2.1's platform modules, with the line it came from:

| Renderer | Webview | Environments | Private windows | Evidence |
| --- | --- | --- | --- | --- |
| `edgechromium` | WebView2 (Windows) | yes | yes | `props.UserDataFolder = cache_dir` (`edgechromium.py:79`), `props.set_IsInPrivateModeEnabled(...)` (`:81`) |
| `gtkwebkit2` | WebKitGTK (Linux) | yes | yes, not both at once | `WebsiteDataManager(base_data_directory=storage_path)` (`gtk.py:167-168`) under an `if private_mode: … elif storage_path:` with `WebContext.new_ephemeral()` (`:158`) |
| `wkwebview` | WKWebView (macOS) | no | no | `WKWebsiteDataStore.defaultDataStore()` (`cocoa.py:626`), `storage_path` ignored; private mode clears every data type from that shared store (`:632-644`) |
| `mshtml` | legacy Windows (IE Trident) | no | no | reads neither `storage_path` nor `private_mode` |
| `qt` / `cef` | QtWebEngine / CEF | never selected | never selected | both carry their own Chromium, which is the one thing this app must not do |

An unknown renderer is treated as the weakest case rather than guessed at, because both answers
decide whether a promise is made to the user.

## Running it

```sh
cd desktop
python3 -m pip install -r requirements.txt
python3 -m phormi_desktop --environment Work https://example.com
python3 -m phormi_desktop --ghost                 # a private window, in its own process
python3 -m phormi_desktop --capabilities          # what this system's webview can do
python3 -m phormi_desktop --renderer wkwebview --ghost   # refuse, in WKWebView's words
python3 -m unittest discover -s tests -t .        # no display needed
```

Profiles live under `%APPDATA%\Phormi\profiles\<Name>` on Windows,
`~/Library/Application Support/Phormi/profiles/<Name>` on macOS and
`~/.local/share/phormi/profiles/<Name>` on Linux; the private directory is
`<base>/app_webview/ghost`, the same shape the Android rule produces. User choices live in
`<base>/settings.json`, outside every profile, so deleting an environment does not delete them and
a private window can read them without writing them.

## Building the .exe

```sh
cd desktop
python3 build_exe.py --zip      # suite, then PyInstaller, then smoke the built binary
```

`build_exe.py` has three stages, each of which can fail the build: the suite, PyInstaller with
`PhormiDesktop.spec`, and a **smoke test of the built binary**. The smoke runner starts the binary
with `PHORMI_NO_DIALOG=1`, because the binary is windowed and a build machine has nobody to click a
dialog away: a report that cannot reach a console would otherwise open a modal message box and sit
there until the timeout, and a hung check is indistinguishable from a slow one. The same variable is
what a spawned profile window inherits, for the same reason from the other side — its answer belongs
in the bar that asked for it, not stacked on top of it. The dialog path itself is tested with an
injected presenter, which needs no screen and no person. The smoke stage checks exit codes
and effects on disk, never printed text, because the `.exe` is windowed and has no stdout to read —
a smoke test that greps a windowed binary's output is a smoke test that always passes. What it
asserts is what the app promises: a private window is refused on `mshtml`, `wkwebview`, `qt` and
`cef` and creates nothing; a process started with `--close-and-delete` deletes its own profile;
and the **default environment survives a delete asked for by hand**, because a flag on a command
line is not a decision.

CI: `.github/workflows/desktop-exe.yml` runs the rules and the audit on Ubuntu, then builds,
smokes and publishes the binary on `windows-latest`.

### What CI can and cannot prove

Windows CI exercises the source WinForms/WebView2 shell, website/toolbar bridge isolation,
private lifecycle and selected browser interactions. The frozen executable is smoke-tested
without a display. These automated checks are not an interactive visual review of the frozen GUI,
a live VPN test, or proof that every website and provider works.

## Installing it on Windows

```sh
cd desktop
python3 build_installer.py --skip-smoke    # compile PhormiDesktop-Setup.exe with Inno Setup
python3 build_installer.py --skip-compile  # install it, use it, uninstall it, and check each
```

The installer is `desktop/installer/PhormiDesktop.iss`, compiled by Inno Setup, which the Windows
runner image already carries. It needs `dist/PhormiDesktop.exe` from the build above, and Microsoft's
WebView2 bootstrapper at `desktop/installer/WebView2/MicrosoftEdgeWebview2Setup.exe` — the workflow
downloads that and checks its signature, and `.gitignore` keeps it out of the repository because it
is Microsoft's file and not ours.

What it does on the machine it runs on:

- installs **per-user**, into `%LOCALAPPDATA%\Programs\Phormi`, so it asks for no administrator.
  Anyone who wants it in Program Files for every account is offered that choice instead.
- puts **Phormi** in the Start Menu, with the uninstall beside it, and offers a desktop shortcut.
- appears in Windows' list of installed applications with a name, a version, a publisher and the
  product's own icon — the version being the one `phormi_desktop/version.py` states, which is also
  the one the program answers `--version` with, so the three cannot disagree.
- runs Microsoft's WebView2 bootstrapper **only** if this machine has no WebView2 runtime, and waits
  for it, so the installer never reports success while the renderer is still arriving. That needs
  network access on the installing machine; Phormi carries no engine of its own, and this is what
  that costs at install time.
- refuses to run on Windows 7 or 8, where Microsoft ended WebView2 support and there would be
  nothing to render with.
- leaves `%APPDATA%\Phormi` alone when it uninstalls. That folder is your environments, your saved
  pages and your settings; an uninstaller that takes them has deleted something nobody asked it to.

It is **unsigned**, so SmartScreen will warn. That is the absence of a certificate and not a
statement about the program.

## What is not here, and which kind of "not" each one is

The Windows interface is designed for desktop use rather than copying the Android interface.
The lists below distinguish implemented features from platform limitations and unfinished work.

**Available on Windows.** Windows VPN profile controls; system, light and dark app appearance; home search; back/forward/reload; tab groups with colour, task note,
membership, ordering and session restoration; a thumbnail tab overview; per-environment history;
saved pages; side-by-side split browsing; find in page; print requests and Windows clipboard link copying; per-site desktop/mobile user-agent requests; and WebView2 downloads with
progress, pause/resume, cancellation, opening, folder access and removal from the list. Downloads still use a native Save As dialog; removing a record does not delete its file.
Private download records stay in memory, but files the user downloads remain on disk.
Completed downloads can be previewed in the tools panel: UTF-8 text/code (first 256 KB),
common images (up to 4 MB), and small audio/video files (up to 8 MB, codec support depends on
WebView2). ZIP files up to 50 MB can be listed, and supported small text, image, audio and video members previewed without extracting
files; entry count, size and compression limits apply. Unsupported formats, including PDF, can be opened
in another application. Text and archive names are displayed as text, not run as markup.
Collections and saved page positions are per environment; Ghost keeps its own memory-only library.
The page outline extracts headings locally. Capsule export creates an Android-compatible version-1
file containing open web addresses, titles and an optional note; import validates it and opens tabs
in the current environment without closing existing tabs. URLs and notes may contain private data,
and exporting from Ghost explicitly saves them outside its private session. Print requests use the page's WebView2 print dialog; the printer or PDF save is controlled by Windows and has not been interactively verified in CI. Saved positions are scroll coordinates, not semantic
object anchors, and can move when a page's layout changes; open the saved page before jumping.

The address bar suggests saved pages and history. Online suggestions are **off by default**, use
only supported selected search providers, and are never sent in Ghost windows. The reader is a
local text-extraction view, not a full article-layout engine; the original page remains loaded.
News fetches BBC feeds only when requested. Ask is a basic chat with a user-configured
OpenAI-compatible HTTPS endpoint: the key and conversation are session-only, and page text is sent
only when explicitly selected. It does not perform autonomous browser actions or discover models.
Translation, after confirmation, sends the current page address (including query parameters) to
Google Translate in a new tab; it can only work for pages accessible to that service.

The tab overview captures visible WebView2 tabs in memory only, keeping at most 24 previews.
An unvisited or uncapturable tab shows a title placeholder. Windows defaults to desktop requests;
choosing mobile for a host changes the user agent, but does not emulate phone dimensions, touch,
or mobile client hints. Download pause/resume applies to live
WebView2 operations; a download cannot be resumed after the browser process exits.

To use split browsing, open two tabs in the same window, open **Tools → Tabs**, and choose
**Split with this** on the other tab. Both pages remain live; the selected tab is on the left and
is controlled by the shared address bar and toolbar. Select a tab in the tab strip to change which
page the toolbar controls. **End split** leaves both tabs open. Split layout is temporary and is
not restored on restart. The two pages use the same environment/profile; split does not combine
separate environments or provide isolation between the pages beyond ordinary browser behavior.

**Still incomplete.** This is not an exact APK replica. PDF page-position restoration and full
mobile-device emulation are not implemented. Groups do not yet provide all Android group filters
and gesture interactions. Quick Access uses
pages the user saves, rather than ranking browsing history. Android's custom keyboard, mobile
fullscreen rotation and embedded Android VPN service do not run in this Windows build. The APK's
browser-task AI automation, browser/site lock and the remaining Security Center controls, the APK's full media/ZIP/code viewers and built-in PDF viewer, keyboard/sticker
tools, and several mobile settings have not been ported. Download previews are a limited desktop
alternative, not full-featured viewers. The Windows collections, page outline, and approximate saved
scroll positions are desktop alternatives, not full ports of the APK's Capsule, Navigation Lens or
semantic Object Anchors. Capsule files can be imported and exported, but Android's in-app capsule
storage and management are not fully replicated. Third-party service availability and
live provider compatibility are not established by the offline or mocked integration tests.

**Platform and profile limits.** This pywebview adapter uses one profile per process. Named
environments and Ghost therefore open separately; Windows itself does not impose that restriction.
Only one Ghost process per Phormi data directory and one process per named environment are
allowed at a time. OS file locks prevent another Phormi process from deleting a live profile;
close a named environment before requesting deletion. Private sessions on WKWebView,
MSHTML, Qt or CEF are refused rather than sharing or clearing normal browsing data. Windows
WebView2 private behavior is checked separately from the ordinary browser tests.

**Needs something this repository does not have.** Code signing. There *is* an installer —
`PhormiDesktop-Setup.exe`, above — and it installs per-user, appears in the Start Menu and in
Windows' installed applications, and uninstalls without touching your data. What it cannot be is
signed: SmartScreen warns on any unsigned `.exe` from the internet, and signing needs a certificate
this repository does not have. The published files are the installer, the `.exe` and a zip.

**Website scripts.** The Security panel can enable or disable document JavaScript on Windows
WebView2, per environment. Changes take effect on each tab's next navigation, so reload every open
page; scripts already running can continue until then. New tabs use the chosen setting before their
first navigation. Disabling scripts can break sites and the local home-page search; the toolbar
remains available. Phormi's own page tools may still inject scripts, and this control does not block
cookies, clear site data, or lock the browser. Ghost changes are memory-only. This is one Security
Center control, not a full port of Android's Security Center.

**Clear website data.** The Security panel can request WebView2 to clear all site data for the
current environment, including cookies, website storage and service workers. Phormi waits for the
WebView2 completion result, but open sites may immediately recreate data. Other environments are
not cleared. This action does not clear Phormi browsing history, downloaded files, saved passwords,
or the network disk cache. It can sign you out of websites and cannot be undone.

**Reminders.** Tools → Reminders saves local review-only reminders per browsing environment;
Ghost reminders are memory-only. A badge appears when a reminder is due while Phormi is open, and
an overdue reminder appears when the environment is reopened. Phormi does not run instructions
automatically. Unlike Android reminders, there are no Windows notifications or alerts while the
application is closed. Reminder text may be sensitive and normal-environment reminders are stored
on disk; they are not synchronized.

**Website accounts.** The account hub opens fixed provider pages in the current environment or in
the Windows default browser. It records only recently opened provider names and timestamps, not
credentials or sign-in status; Ghost keeps this list in memory. External-browser sessions do not
transfer into Phormi, and some providers block embedded sign-in.

**Disposable email.** Mail.tm and Mail.gw can create a session-only mailbox, fetch up to five
plain-text messages, and request deletion. This is an explicitly user-initiated third-party service:
the provider can read messages and may change or stop its API. Passwords and tokens are kept in
memory, not saved. Closing Phormi forgets access but does not guarantee remote deletion; self-hosted
servers and durable mailbox recovery are not implemented. Automated checks use a simulated provider,
not a live mailbox.

**Windows VPN.** The VPN panel shows the public OpenVPN server preview first and Windows
profiles below it. Public servers have a disabled “Connect unavailable” control because Phormi
cannot yet connect to them. The Windows section lists profiles reported by Windows and offers
connect/disconnect through Windows' own RAS dialog, plus a shortcut to Windows VPN settings for
adding and editing profiles. It does not discover or control arbitrary VPN apps. Profile credentials and routing remain under Windows' control. Windows must have a
compatible VPN profile configured; this does not import Android/OpenVPN profiles, provide a VPN
server, implement a kill switch, or guarantee leak protection. Refresh shows Windows-reported
status; opening a dialog alone does not confirm a connection. Android Phormi uses an embedded
OpenVPN engine and its own server/profile experience; the Windows interface currently uses Windows
profiles instead and does not provide equivalent Android OpenVPN functionality. Shared profiles are listed where
Windows permits access; ambiguous names are managed via Settings. Automated tests do not establish
compatibility with every provider or prove a live VPN connection.

The Windows VPN panel also has an **opt-in directory preview** for VPN Gate and a community
GitHub mirror. Fetching contacts both services and exposes your IP address to them, even in Ghost.
Entries are unverified, volunteer-operated and may be stale; the operator may observe traffic.
Country, performance and logging claims are supplied by the directory, not verified by Phormi.
Results are held in memory, capped and searchable; profiles are discarded and cannot be connected
to in this preview. A narrow profile-format preflight rejects file paths, scripts, unsupported
directives, mismatched or private endpoints and malformed inline PEM encoding before reporting a
pass. It does not verify certificates or private keys. This preflight does not validate server identity or mean it is safe to run the profile;
engine-side protections and a full connection lifecycle are still required. A working Windows OpenVPN engine, driver, secure connection lifecycle and
end-to-end tunnel tests are still needed before Android VPN functionality is equivalent. A separate
[Windows engine lab](../.github/workflows/windows-openvpn-lab.yml) verifies a pinned, signed
OpenVPN Community MSI on an ephemeral runner; it is a compatibility investigation, not yet an
app-bundled engine or proof of a VPN connection. Installing a VPN driver and service on a user's
Windows machine requires their administrator approval. The lab pins the amd64 OpenVPN 2.7.9
I002 installer and checks the SHA-256 published in the versioned
[winget manifest](https://github.com/microsoft/winget-pkgs/tree/master/manifests/o/OpenVPNTechnologies/OpenVPN/2.7.902)
as well as its Authenticode signature. OpenVPN Community is GPLv2; distribution must comply with
its licensing and source-availability requirements.
There is no automatic fallback between Windows profiles and the public OpenVPN directory.

**Windows default browser.** Install using `PhormiDesktop-Setup.exe`, then choose Phormi in
Windows **Settings → Apps → Default apps**. The browser's Settings panel has a shortcut to that
page. The installer registers HTTP and HTTPS as capabilities; it never changes your existing
default without your choice, and uninstall removes only Phormi's registration. Standalone EXE
copies are not registered. Windows manages the actual selection, and some versions may require
choosing HTTP and HTTPS individually. Local `.htm`/`.html` files are not registered as supported.
An external web link opens in a separate normal-profile window; that window does not overwrite the
saved tab session of an existing window. It is not a Ghost window. Simultaneous link launches and
Windows Default apps integration require a successful Windows installer test before release.

**Windows keyboard shortcuts.** Ctrl+L or Alt+D focuses the address bar; Ctrl+T opens a
new tab; Ctrl+W closes the current tab; Ctrl+Tab and Ctrl+Shift+Tab switch tabs; F5 or Ctrl+R
reloads; Alt+Left/Right navigates back/forward; Ctrl+F opens Find; Ctrl+Shift+N requests a Ghost
window. These shortcuts are handled by Phormi while its WebView has focus; normal editing keys
like Ctrl+C and Ctrl+V stay with the page. Some website or system shortcuts may differ.

**Home search.** The local new-tab page has an address/search field. It uses an
unprivileged JavaScript port of the same navigation heuristic and provider table as the toolbar;
its decisions are checked against the Python policy and Android-derived vectors. The home page
and websites still have no access to the toolbar's privileged Python bridge. Selecting a different
search engine refreshes open home pages.

## `desktop/windows` — the C# prototype

`desktop/windows/Phormi.Desktop/` is the earlier four-file WinForms + WebView2 prototype: a
`TabControl` capped at five tabs, an address bar, middle-click to close, `NewWindowRequested`
folded back into the current tab, and a `SharedBrowserState` JSON contract (schema 1) that nothing
in the Android app reads or writes yet.

It renders through WebView2 directly, so it is the most Windows-native thing in the repository, and
it stays as that reference. It is not the shipping build, and the gaps are the ones this package
exists to close: it never sets a `CoreWebView2Environment` user-data folder, so all five tabs share
one cookie jar; it has no private mode and no environments; it does not persist or restore a
session; and its omnibox sends anything it does not recognise to a hard-coded engine, which is what
`policy.search_destination` exists to prevent. Building it needs the .NET 8 SDK on Windows and no
CI job does that today.
