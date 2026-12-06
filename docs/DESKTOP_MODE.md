# Desktop mode

Phormi's desktop mode requests a desktop user agent, desktop user-agent client hints,
and a desktop layout viewport for ordinary websites. Phormi Search's local results page
stays mobile-first because it is rendered by the app itself.

## Using it

- **Current website:** tap **▣ Desktop site** in the menu sheet that ⋮ opens (or in the
  full catalogue under Browse). This is a direct one-tap toggle for the current host; it
  does not open a scope chooser. The row shows `Desktop site · On` or `Desktop site · Off`
  for *this* page, and the page reloads immediately.
- **When the row is inert:** on a blank tab, on a local page, and on Phormi Search's own
  results renderer there is no website to switch, so the row is dimmed, drops the `· On/Off`
  suffix (the global default is not this page's state) and explains itself to TalkBack.
  `PhormiDesktopMode.canToggle(url, localHost)` is the single predicate behind both the row
  and the toggle, so the menu can never offer what the toggle is about to refuse.
- **All websites:** open **Browser settings → Website layout → Use desktop sites by
  default**. Changing this default clears per-site choices and reloads open website
  tabs when you return to the browser.
- A host can opt in while the global default is mobile, or opt out while the global
  default is desktop. The explicit mobile override wins if both sets ever contain the
  same host.
- Host matching ignores case and a leading `www.`.

## What changes

- User agent: desktop Chrome on Linux (`X11; Linux x86_64`), keeping the mobile
  WebView's Chrome major version. `Mobile` is stripped from the token list, so a site
  never receives a UA that claims to be both desktop and mobile.
- User-agent client hints: mobile/desktop, platform, architecture, bitness, model,
  brand/full-version list, and form factors where the installed WebView supports them.
- Layout viewport: **the real screen width** (`window.screen.width / devicePixelRatio`,
  `initial-scale=1`). The page receives a desktop user agent and desktop CSS, but text
  is rendered at a size the phone can actually display.
- Overview scaling (`loadWithOverviewMode`) keeps the wide layout inside the screen;
  pinch zoom and the zoom controls remain available.

### Why not a fixed 1280px viewport?

A fixed 1280 CSS-pixel viewport scaled into a ~412dp phone shrinks text to about a
third of its size and pushes edge controls off the usable area. That was the
"desktop mode hides parts of the page and I can't read it" complaint. The viewport is
now derived from the device, and the same script is re-applied after rotation, when
the screen width has changed.

## When the mode is applied

- Before omnibox navigation, new-tab loads, deferred-tab resume, and tab restoration.
- Before ordinary main-frame link navigations and cross-host redirects.
- Before Back/Forward when the target history entry belongs to another host.
- To every live tab when the global default changes; live website tabs are reloaded so
  the change is visible immediately. Dormant tabs apply the resolved mode on resume.
- Toggling the current host also updates other live tabs on that same host.
- After a rotation, the width-aware viewport and a resize reflow are re-applied without
  reloading the page.

## Validation

- `PhormiDesktopModeTest`: host resolution in both directions, `www.`/case folding, the
  mutual exclusion of the two override sets, the desktop UA keeping the mobile Chrome major,
  `canToggle` over blank/local/search pages, the viewport script and the rotation reflow.
- `python3 tools/audit_desktop.py`
- `python3 tools/audit_project.py`
- `python3 tools/audit_search.py`
- `gradle testDebugUnitTest`
- `gradle lintDebug`
- Device/emulator pass: one-tap per-site toggle on GitHub, global toggle, cross-host
  link, Back/Forward, new tab, deferred tab resume, split view, rotation, and Phormi
  Search remaining mobile-first.

The sandbox used for this change does not include Java/Gradle/Android SDK or an emulator,
so compilation, unit tests, lint, and visual behavior are validated in CI rather than locally.
