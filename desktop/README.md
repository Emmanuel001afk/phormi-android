# Phormi for desktop

The desktop replica of the Android browser, rendering through the operating system's own webview —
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

The OS webview gives one view per window and no way to draw a tab strip around somebody else's
page, so the browser is two windows:

| Window | What it is | Height |
| --- | --- | --- |
| the chrome bar | Phormi's own HTML — tab strip, address field, environments drop-down | 56 px, 476 px while the drop-down is open |
| the page | the website, in the OS webview | everything below the bar |

The chrome bar is itself a page in the same webview (`phormi_desktop/chrome.py`), which is the
point: the phone draws its chrome as views around an Android WebView, the desktop draws its chrome
as HTML around WebView2, and neither carries an engine. It talks to Python over pywebview's
bridge, so every button lands on a `Browser` method and every answer is the same `{ok, message}`
shape — a refusal is displayed exactly as it was worded.

## The package

| Module | What it decides |
| --- | --- |
| `policy.py` | The rules shared with the Android app: environment names, which environment a new tab belongs to, what a delete costs and how it is worded, the private-directory guard, the search table, the omnibox heuristic. Pure stdlib. |
| `platform.py` | Which webview the OS handed us, and what it may be asked to do — with the pywebview source lines each capability is read from. |
| `storage.py` | Where a profile's website data lives, and what may be deleted. |
| `persistence.py` | The profile's own tab list, inside the profile directory. |
| `settings.py` | The choices that belong to the user rather than to one profile: the search engine and the standing new-tab environment. |
| `session.py` | What this process is, the command line that starts another profile's process, and whether this process may start at all. |
| `browser.py` | Tabs, navigation, environments, Ghost — written against an injectable `Backend`, so it is testable with no display. |
| `layout.py` | Where the bar and the page sit. Arithmetic, so a test can check it without a screen. |
| `chrome.py` | The chrome bar's HTML/CSS/JS, as one self-contained string. |
| `notify.py` | How a sentence reaches the user when a windowed `.exe` has no console — and how it knows when nobody is there to read one. |
| `backend_pywebview.py` | The only module that imports `webview`. |
| `launcher.py` | The entry point **of the `.exe` only**. A packager runs the script it is given with no parent package, so the package's own `__main__.py` cannot be that script: its relative imports would fail inside the bundle while working everywhere else. This imports the package by name and catches a failure to import it at all. |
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
python3 -m unittest discover -s tests -t .        # 115 checks, no display needed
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

### What CI cannot prove

No job here opens a real window: the Windows runner has no interactive desktop, and a GUI launch
that hangs is worse than a check that is missing. So the packaged binary is verified by behaviour
that needs no display, and the windowed path (geometry, showing and hiding page windows, the bridge
to the chrome page) is verified against a recording backend in `desktop/tests/fake_backend.py`
rather than against a live webview. Running the `.exe` on a real machine is still the last step,
and it is a step a human has to take.

## What is not here yet

Stated plainly, because a replica that quietly omits half the phone is worse than one that says
what it omits:

- no tab groups, tab overview grid, or Quick Access shortcuts;
- no history, bookmarks, downloads UI, or find-in-page;
- no search suggestions — the omnibox resolves a typed query through the shared table and opens it;
- no per-site desktop-mode toggle, no reader mode, no translate, no PDF page-position restore;
- no multi-monitor geometry: the bar takes the primary screen;
- no sync with the phone, and no code signing or installer — the artifact is the `.exe` and a zip;
- no window menu, no keyboard-driven tab reordering.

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
