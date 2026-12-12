# Building Phormi as a desktop `.exe` on the operating system's webview

*What the desktop equivalent of Android WebView is, what it can be asked to do, and how a single
`PhormiDesktop.exe` gets built and proved in CI.*

The Android app renders through Android WebView: Chromium that the platform provides and updates,
wrapped in a view the app draws its own chrome around. Nothing is bundled, so the engine's security
updates come from the OS and the APK stays under 10 MB. This document is the desktop half of that
idea — the investigation, the evidence, and the build.

---

## 1. What the desktop equivalent of Android WebView is

Every modern desktop OS ships a webview, and each one is a different engine with different storage
semantics:

| OS | Webview | Engine | Who updates it |
| --- | --- | --- | --- |
| Windows 10/11 | **WebView2** | Chromium (Edge) | Microsoft, evergreen runtime |
| macOS | **WKWebView** | WebKit (Safari) | Apple, with the OS |
| Linux | **WebKitGTK** | WebKit | the distribution |

WebView2 is the direct analogue of Android WebView — the same engine family, provided by the
platform, updated by the platform, and available on Windows 11 out of the box. Windows 10 machines
may not have the runtime; that is what the *evergreen bootstrapper* installer is for, and it is why
the build does not bundle one (a bundled runtime is ~180 MB and an update channel we would own).

The bridge used to reach them is **pywebview** 6.2.1: a thin Python layer that asks the OS for a
webview and exposes window, navigation, cookie and JS-bridge operations. It does not draw anything
itself and it does not carry an engine — which is the whole reason it is the right shape for this
app. Its platform modules publish the renderer they chose as a module-level string, and that string
is what the desktop build reasons with:

```
webview/platforms/edgechromium.py:55   renderer = 'edgechromium'
webview/platforms/gtk.py:46            renderer = 'gtkwebkit2'
webview/platforms/cocoa.py:53          renderer = 'wkwebview'
webview/platforms/mshtml.py:38         renderer = 'mshtml'
webview/platforms/cef.py:25            renderer = 'cef'
```

### Why not the obvious alternatives

- **Electron** bundles Chromium and Node. ~200 MB installed, its own update channel, and a browser
  engine that is not the platform's — the exact opposite of what the Android app does.
- **Tauri** is the right *idea* (Rust shell, OS webview) but this sandbox and CI have no Rust
  toolchain, and the shared rules would have to be ported to a third language with no way to run
  them locally.
- **WPF/WinForms + WebView2 directly** is what the earlier C# prototype in `desktop/windows/` does.
  It is the most Windows-native option and it stays in the tree as that reference, but it is
  Windows-only, needs the .NET SDK to build, and — in the prototype as it stands — never sets a
  `CoreWebView2Environment` user-data folder, so its five tabs share one cookie jar.
- **Qt / CEF through pywebview** both carry their own Chromium. They are listed in the capability
  map and deliberately never selected: `BUNDLED_ENGINE_RENDERERS` exists so that "we could support
  it" never turns into "we bundled an engine".

## 2. The storage model, mapped

This is where the desktop is *stronger* than the phone, and where the platform differences bite.

| Android | Desktop | Evidence |
| --- | --- | --- |
| `WebView.setDataDirectorySuffix("ghost")`, API 28+ | `webview.start(private_mode=True, storage_path=…)` | `platforms/winforms.py:740-757` picks `cache_dir`; `platforms/edgechromium.py:79-81` sets `props.UserDataFolder = cache_dir` and `props.set_IsInPrivateModeEnabled(_state['private_mode'])` |
| Multi-profile (`ProfileStore`), one data directory | A **directory per environment** | `props.UserDataFolder` on Windows; `WebsiteDataManager(base_data_directory=storage_path)` (`platforms/gtk.py:167-168`) on Linux |
| `:ghost` process, because a suffix is process-wide | **A process per profile**, because `storage_path` is process-wide | `webview.start` writes `_state['private_mode']`/`_state['storage_path']` once (`webview/__init__.py:216-235`) |
| `canOffer(sdkInt)` — an API level | `capabilities(renderer)` — which webview arrived | `phormi_desktop/platform.py` |
| `canRun(sdkInt, storageReady)` | `can_run(platform_can_isolate, storage_ready)` | the composition is shared and the vectors pin it |
| `privateDataDirectory(dataDir, "ghost")` | `storage.ghost_folder(base)` → `<base>/app_webview/ghost` | the same guard, so the same path shape on both platforms |

Three consequences worth stating, because each one is a decision a reader might otherwise think was
an oversight:

**A named environment is a directory, not a profile inside a directory.** That is stronger than the
phone gets, and it is why environment *names* are validated before anything is created: a name
becomes a path, so the characters a filesystem refuses are refused first (`policy.name_problem`,
which is the same list the Android app rejects — and which happens to be exactly the list Windows
refuses in a filename).

**WebKitGTK cannot be private and named in one process.** `platforms/gtk.py:150-180` is an
`if private_mode: … elif storage_path: …` — an ephemeral context *replaces* the data directory.
Hence one process, one profile, on Linux too.

**WKWebView gets no private window at all, and this is the important one.** `platforms/cocoa.py:626`
uses `WKWebsiteDataStore.defaultDataStore()` and ignores `storage_path`, so there is no
per-environment folder; and its private mode then clears *every* website data type from that shared
default store (`:632-644`, with the library's own comment that the non-persistent store "preserves
cookies for some unknown reason"). A private window on macOS would therefore log the user out of
their normal browsing — precisely the failure Phormi for Android removed in its Ghost pass. So it is
refused, before a window exists, in the platform's own words:

> WKWebView's private mode clears the website data of the store your normal browsing uses, so a
> private window would log you out of everything else. Nothing was erased and normal browsing is
> unchanged.

Every refusal in the desktop build ends with **Nothing was erased and normal browsing is
unchanged.** — because what a user most needs to hear when turned down is that being turned down
cost them nothing. `tools/audit_desktop_exe.py` pins that sentence for every renderer that gets one.

## 3. How the `.exe` is built

PyInstaller, one file, windowed:

```sh
cd desktop
python3 build_exe.py --zip     # suite → PyInstaller → smoke the built binary
```

`PhormiDesktop.spec` collects what a frozen build cannot infer:

- `collect_data_files("webview")` — pywebview injects JavaScript from `webview/js` into every page
  and loads the WebView2 interop assemblies from `webview/lib`;
- `collect_submodules("webview")` — the platform modules are imported *by name* at run time, so a
  frozen build would ship without any webview to start;
- `clr` / `pythonnet` / `proxy_tools` / `bottle` — what talks to WinForms and what serves the chrome
  page's markup;
- excludes for Qt, PySide, GTK, Tk, PIL and the numeric stack — a bundled engine or toolkit is what
  this app must not carry;
- `icon=assets/phormi.ico`, generated from the shipping launcher icon
  (`app/src/main/res/mipmap-xxxhdpi/ic_launcher.png`), so the file looks like the app;
- `console=False`, because a browser must not open a terminal.

pywebview also publishes its own PyInstaller hook (`webview/__pyinstaller/hook-webview.py`,
registered through the `pyinstaller40` entry point), so the datas above are a belt-and-braces copy
of the same collection rather than the only thing standing between a working build and a blank
window.

### `console=False` has a consequence, and it is designed for

A windowed Windows binary has no stdout. The refusals this app exists to make are *sentences*, and a
refusal nobody can read is indistinguishable from a crash — so `phormi_desktop/notify.py` sends a
report to the first destination that exists: the console when there is one, otherwise the operating
system's own message dialog (`MessageBoxW`, topmost, with the error icon for a failure), otherwise
nothing, with the exit code still carrying the verdict. It also treats a stream that *exists but
raises* as no stream, which is what a windowed build's stub does.

A dialog is for a person who can click it, so a caller that started the process in order to read
its exit code says so: `PHORMI_NO_DIALOG`. Two callers set it. The build's smoke runner, whose CI
machine has no interactive desktop at all — a modal `MessageBoxW` there is not a message but a
six-hour hang, and a hung check is indistinguishable from a slow one. And `session.spawn`, because a
window started by a bar that is already on screen reports *into* that bar rather than stacking a
dialog on top of it. The variable is read rather than the window station guessed at: "is somebody
watching this screen" is not a question a process can answer reliably, and a wrong guess in the
unsafe direction is the worst failure available here.

That decision then shapes the smoke test, which is the part of the build worth reading:

```
PASS the binary answers --version
PASS the binary answers --help
PASS the bundle still contains a start page
PASS capabilities are reported for edgechromium | gtkwebkit2 | wkwebview | mshtml | qt | cef
PASS a private window is refused on mshtml | wkwebview | qt | cef and creates nothing
PASS a process started to delete its own profile deletes it
PASS the default environment survives a delete asked for by hand
PASS a ghost directory is not a deletable environment
smoke: ran=16 of 16 failed=0
```

Every check is an **exit code plus an effect on disk**, never printed text — a smoke test that
greps a windowed binary's output is a smoke test that always passes. "The bundle still contains a
start page" is that rule applied to packaging: `--start-page PATH` renders the page and writes it,
and the check reads the file, because a frozen bundle can lose a module and still answer
`--version` from one that was already imported.

One failure is still unexplained, and is written down as such. The Windows job once failed at "Run
the desktop suite" saying only `exit code 1`, while the same suite passed on ubuntu minutes earlier.
The stage now annotates its verdict and names its failing tests, and it states the child's encoding
as UTF-8 rather than inheriting cp1252 — the suite carries a search vector with an emoji in it, and
a child left to the locale can die encoding its own report. The next run passed and the encoding is
the only behavioural change between them, **but the suite also passes here with its output forced to
cp1252**, so the write that died on that runner has not been reproduced. Naming a cause this
document cannot support would be exactly the kind of confident sentence the rest of it avoids.

### What all of this did not prove

Every check above runs without opening a window, because a CI runner has no interactive desktop.
That is a sound reason, and it left a hole exactly the size of the product: **nothing ever proved
the browser looked like a browser.** A person running the `.exe` on a laptop found two defects in
the first minute that fifteen smoke cases, 129 tests and 100 injections had all passed —

* it opened onto `https://phormi.app/start`, a domain that appears nowhere in the Android app and
  resolves to nothing, because the phone's start page is a *layout in the APK* and the replica had
  invented a URL for it;
* the bar is a frameless window, so Windows drew no title bar, and its only control was a text
  button labelled "Close" — no minimise, no maximise, no ✕.

Neither is reachable from a headless runner, and neither is a packaging failure, which is the class
of thing the smoke stage was built to catch. They are the difference between an artifact that
answers questions correctly and an application a person can sit down and use. Both are fixed —
`start_page.py` renders the phone's own screen as local markup, and the bar carries `– □ ✕` — but
the honest statement is that **the last check on this product is still a human being on a real
machine**, and no amount of CI substitutes for it.

### The timeout that was not one

The first Windows run spent **six hours** in this stage and was cancelled by GitHub's default job
limit. Each case had a 180 s budget, and none of them bounded anything, because
`subprocess.run(capture_output=True, timeout=180)` does not do what it looks like it does on
Windows: when the budget expires it kills the direct child and then **drains the pipes a second
time with no timeout at all**, waiting for an end-of-file that never arrives. A onefile PyInstaller
binary is a bootloader that unpacks itself and then starts the real process, so there is always a
grandchild holding the write end of those pipes.

So the smoke runner never uses a pipe. Output goes to temporary **files**, which nothing has to wait
on; a budget expiry kills the whole tree (`taskkill /F /T /PID` on Windows, `killpg` elsewhere,
because Windows has no process groups); and every stage has a budget — suite 600 s, PyInstaller
2700 s, each case 300 s. The suite runs in a subprocess for the same reason: an in-process suite has
no timeout that means anything, since once the interpreter is inside a test nothing is left to
enforce one.

The case budget is generous on purpose. A onefile binary unpacks its whole bundle into a fresh
temporary directory before it can run a line of Python, and an antivirus scanning those DLLs makes
a cold start a matter of tens of seconds — a budget too tight reports a failure that is not one. The last two are the teeth:
`--close-and-delete` is a destructive flag, so the process that receives it consults the shared
delete plan again rather than trusting the command line, and a *flag is not a decision* — Default
and Ghost stay undeletable even when something asks for them by hand. This was verified by
injecting the defect (removing the plan check) and watching two smoke checks go red.

### A step keeps its first ten annotations, so the verdict cannot come last

The green run proved the cap as surely as the red ones did. The smoke step emitted eighteen
annotations and ten came back — the first ten in emission order. Gone were the last seven case
verdicts and the summary line that says whether the artifact is any good. The ten that survived were
the least useful ones, and the one anyone would have looked for was the first thing dropped.

So the annotation channel carries the verdict and the failures, and nothing else:

| what | where | why |
| --- | --- | --- |
| a case that passed, and how long it took | job log | nobody reads a green build's log, and the log has no limit |
| a case that failed, with what the binary said | annotation, `error` | this is what someone comes looking for |
| the stage's verdict: asked N of M, P passed | annotation, `notice` | one line, emitted once, always inside the cap |
| the artifact's size and digest | annotation, `notice` | the thing that was actually built |

Eighteen became four. And since a stage can now be read as complete when it is not, `smoke` returns
what it **asked** *and* what it **planned**, and `main` fails the build if the first is smaller than
the second while nothing failed. Only the timeout streak can do that today, and it always counts
failures — which is exactly why the check is there: a stage that quietly asks fewer questions than it
planned must never be able to report success.

### The script a packager runs is not the package

This is what the binary was actually failing on, and it is invisible from the source tree.

PyInstaller runs the script named in `Analysis` as a **top-level module with no parent package**.
Pointed at `phormi_desktop/__main__.py`, that makes the package's first relative import impossible:

    ImportError: attempted relative import with no known parent package

The package is correct. `python -m phormi_desktop` works, the 115 tests pass, and the control step
answers all three questions on the runner — because none of those run `__main__.py` as a script. Only
the bundle does. So the packaged binary answered nothing at all, not even `--version`, while every
other way of asking the same question worked.

The fix is `desktop/launcher.py`, a four-line entry script that lives *outside* the package and
imports it by name. Making `__main__.py` use absolute imports instead was the wrong shape: the frame
that reports a failure to import the package cannot live in the module that failed to import, so the
launcher catches that too, writes it to stderr where the smoke runner will find it, and exits 1.

And the whole defect is reproducible on any platform in milliseconds, without a packager:

```console
$ python3 phormi_desktop/__main__.py --version
ImportError: attempted relative import with no known parent package
```

which is what `runpy.run_path` does in `test_entry_point.py`. Three CI cycles on a Windows runner
found what one test states in a line.

### The packager has a dialog of its own

`console=False` is not the only place a windowed build decides to speak to a person.
`disable_windowed_traceback` defaults to **False**, which means PyInstaller answers an unhandled
exception with a message box that waits to be dismissed — the same defect `notify.py` exists to
avoid, one layer down, and one that `PHORMI_NO_DIALOG` cannot decline because the dialog is the
packager's rather than the app's. It is what made the bundled binary answer nothing at all, not even
`--version`: an exception during import never reaches argv, and the process then sits in front of a
dialog nobody is going to close.

So it is set to True, and a traceback becomes an exit code plus text on stderr — which the smoke
runner captures and puts in an annotation. The entry point's last frame does the same thing from the
inside: `run()` catches anything `main` did not, reports it as a sentence through the same channel as
every other message, and exits 1, while still re-raising an exit the app asked for. A bug reaches the
user as words and the build as a verdict, rather than as a process that never ends.

### Where the explanation of a failure has to live

A job log lives on a blob host that is not always reachable from wherever the failure is being
diagnosed. Annotations come back through the ordinary API. So the sentences that explain a failure
— the artifact's size and digest, each case's verdict and duration, the last thing a binary printed
before it stopped answering — are emitted as annotations rather than only written to the log. A
build whose only explanation sits behind an unreachable URL has no explanation.

It has a limit, and the limit is small: see below. But it is still the only channel that worked.

That mattered immediately. With the stages bounded and named, the smoke step failed in thirty
minutes instead of six hours and said why: five cases in a row burned their entire 300 s budget, and
the first of them is `--version`. So the fault is not in the browser, the capability map or the
dialogs — it is below the Python, in the bundle or its bootloader. Which is why the job also runs a
**control step** that asks the *unfrozen* source the same three questions: "the code hangs" and "the
bundle hangs" need opposite fixes, and one step's timing cannot tell them apart.

Two rules came out of it. A binary that cannot answer its first case is not asked the other
fourteen — two consecutive cases with no verdict ends the stage, because seventy more minutes of
identical timeouts is not diligence. And the stage reports how many cases it **asked**, not how many
it planned, since `ran=15 failed=2` reads as "thirteen passed".

## 4. The shared rules, and how they are kept shared

`tools/policy_vectors/` holds **1,170 decisions in four tables**, generated from the shipping
Kotlin rather than written by hand:

| File | Cases | Generated from |
| --- | --- | --- |
| `environment.json` | 615 | `PhormiEnvironmentPolicy`, `PhormiTabOverview` |
| `ghost.json` | 129 | `PhormiGhostPolicy` |
| `search.json` | 342 | `PhormiSearchProviders`, `PhormiGhostPolicy.searchDestination`, `URLEncoder` |
| `navigation.json` | 84 | `PhormiNavigation` |

Two suites read the same files — `desktop/tests/test_policy_parity.py` asks the Python port, and
`app/src/test/java/com/uong/phormi/PhormiDesktopParityTest.kt` asks the Kotlin originals in
`testDebugUnitTest`, on every commit. Change a rule on one side and one of the two goes red; that is
the mechanism which stops the tables becoming documentation.

Regenerating is a compile and a run of a printer over the policy objects:

```sh
kotlinc -nowarn -d gen.jar src/Gen.kt data/*.kt      # data/ = copies of the policy sources
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 \
     -cp gen.jar:kotlin-stdlib.jar GenKt > vectors.raw
```

The `-Dstdout.encoding=UTF-8` is not decoration. A JVM whose stdout is not UTF-8 writes the
non-ASCII queries (`café`, `🎉 party`) as `?`, and the *expected* values still look right because
they are percent-encoded ASCII — so the corruption is invisible unless the inputs themselves are
asserted. Both parity suites now assert that `café` and the emoji survived, and
`tools/audit_desktop_exe.py` checks the same thing on the committed file.

Porting the omnibox was the interesting one. `PhormiNavigation.resolve` guarantees that a typed
non-web scheme is never handed to the webview — `javascript:alert(1)`, `data:text/html,x` and
`file:///etc/passwd` all come back as `SEARCH`, not `ADDRESS`, so they become a query instead of a
navigation. Its `looksLikeHostName` is also stricter than the "has a dot and no space" test it
replaced, in ways that are easy to get wrong by guessing: `version 1.5` is a phrase, `what.is` is a
host, `192.168.0.1` is a phrase (the TLD must be letters), `-lead.com` is a host, `a..b` is a
phrase. All 84 cases are in the table, and the desktop port matches all of them. `url_encode`
reimplements `java.net.URLEncoder` byte for byte — Java keeps `*` and escapes `~`, Python's quoter
does the opposite — which is why the table includes `a*b~c`.

## 5. What CI proves, and what it cannot

`.github/workflows/desktop-exe.yml`:

- **`desktop-rules` (ubuntu-latest)** — `tools/audit_desktop_exe.py`, then the 148-check desktop
  suite, then a negative check that `build_exe.py --skip-build` *fails* when there is no binary to
  smoke (so the smoke stage cannot silently detach from the artifact).
- **`windows-exe` (windows-latest)** — installs pywebview + pythonnet + PyInstaller, audits again,
  reports the runner's WebView2 runtime version, then runs the suite, the build, the smoke and the
  bundle as **separate steps**, then three more for the installer — fetch the WebView2 bootstrapper,
  compile, install and uninstall — each with its own `timeout-minutes`, and publishes
  `PhormiDesktop-windows` (the `.exe`, `PhormiDesktop-Setup.exe` and a zip with a README). Separate
  steps rather than one command is a diagnostic choice: when
  a stage hangs, per-step start and end times name it, and those are readable from the API even when
  the log archive host is not — which is how the six-hour hang above was diagnosed. Every job is
  bounded too, because the alternative ceiling is GitHub's six hours, and in-progress runs are
  cancelled, because each commit on a branch supersedes the last and a superseded artifact is one
  nobody downloads. It builds `main` on push and everything else through its pull request, so a
  commit is built once rather than twice.
- **`publish-installer` (ubuntu-latest, main only)** — downloads the artifact and publishes it as a
  GitHub Release, so the installer can be had without logging in to Actions. An artifact is behind a
  login and expires; that is right for proving a build and useless for handing somebody a product.
  One rolling release rather than one per commit, because the version is the product's and not the
  build's, and the notes carry the commit so what somebody installed can be traced back. The release
  carries `PhormiDesktop-Setup.exe`, the portable zip and `PhormiDesktop-checksums.txt`.
- **`code-quality.yml`** — runs the same audit alongside the other eleven, and runs
  `PhormiDesktopParityTest` inside `testDebugUnitTest`, which is the Android side of the contract.

What no job can prove: that a real window opens. The Windows runner has no interactive desktop, and
a GUI launch that hangs is worse than a check that is missing. So the windowed path — geometry,
showing and hiding page windows, the bridge between the chrome page and Python — is verified
against a recording backend (`desktop/tests/fake_backend.py`) that asserts what the browser asked
the OS to do, and the packaged binary is verified by behaviour that needs no display. Running
`PhormiDesktop.exe` on a real machine remains the last step, and it is a human step.

### What the installer stage proves, and what it still cannot

Three steps, after the binary is smoked: fetch Microsoft's WebView2 bootstrapper, compile
`desktop/installer/PhormiDesktop.iss` with Inno Setup, then install it, use it and uninstall it. The
bootstrapper is downloaded from the URL Microsoft publishes for it and then checked rather than
trusted — a valid Authenticode signature, from Microsoft, on a real PE image, too small to be the
offline runtime and too large to be an error page — because a URL written in this repository is not a
reason to believe what came back from it.

The install stage runs the installer silently on the runner and asserts eleven things: that it
exits 0; that the program lands in the account's own programs folder, which is also the proof that
no administrator was needed; that the Start Menu has an entry a person can click; that Windows lists
the product among its installed applications with a version equal to the one the program reports and
a publisher beside it; that the installed program answers `--version`; that the installer is not so
large that it can be carrying a browser engine; that the uninstaller removes the program, the Start
Menu entry and the entry in Windows' list; and that a file written into `%APPDATA%\Phormi` before
the install is still there afterwards. That last one is the reason the check exists at all — an
uninstaller that takes the user's environments with it has not uninstalled anything.

One of the eleven failed the first time it ran, and it is worth keeping: the Start Menu check looked
for a folder of the product's own containing the shortcut, which is what an installer of the shape
Inno defaults to would make, and which passed on every machine that never ran it. The installer put
`Phormi.lnk` at the top level of the Start Menu instead — where Chrome, Edge and Firefox put theirs —
and the runner said so, listing what the folder actually held. The check now names the file.

Still honest about what none of this is: the installer is **unsigned**, so SmartScreen will warn,
because signing needs a certificate this repository does not have. And a runner is not a laptop — it
has no interactive desktop, no person, and a WebView2 runtime that was already there, so the branch
that fetches one is compiled and carried but never exercised by CI.

## 6. Where things live

| Path | What it is |
| --- | --- |
| `desktop/phormi_desktop/` | the product (see `desktop/README.md` for the module table) |
| `desktop/tests/` | 148 checks: parity, browser behaviour, layout, settings, entry point, the installer's locations and its honesty when it cannot run |
| `desktop/phormi_desktop/start_page.py` | the page a new tab opens onto, rendered locally |
| `desktop/launcher.py` | the entry point of the `.exe` only — outside the package, because a packager runs its script with no parent package |
| `desktop/PhormiDesktop.spec` | the PyInstaller build |
| `desktop/build_exe.py` | suite → build → smoke → bundle, with the artifact's sha256 |
| `desktop/build_installer.py` | compile the installer, then install, use and uninstall it, asserting each |
| `desktop/installer/PhormiDesktop.iss` | the Inno Setup script: per-user, Start Menu, WebView2 if absent, no `[UninstallDelete]` |
| `desktop/installer/find_installed_app.ps1` | asks Windows whether the product is in its installed-applications list |
| `desktop/assets/phormi.ico` | the `.exe` icon, generated from the shipping launcher PNG |
| `desktop/assets/phormi.png` | the 256 px source that `.ico` was made from, kept so the icon can be regenerated |
| `tools/policy_vectors/` | the generated contract |
| `tools/audit_desktop_exe.py` | the guardrails, including semantic checks that import the package |
| `tools/teeth_desktop_exe.py` | 142 defects injected on purpose, to prove those guardrails bite. Edits the tree, so no workflow runs it, and it refuses to start against a tree that is already red |
| `.github/workflows/desktop-exe.yml` | the build |
| `desktop/windows/Phormi.Desktop/` | the earlier C# + WebView2 prototype, kept as the Windows-native reference |
