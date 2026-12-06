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
- **Per-site choices:** **Browser settings → Website layout → Per-site choices** lists
  every website that keeps its own layout, whichever way it leans, and tapping one lets it
  follow the default again (`Clear all` empties the list). Removing a choice marks the
  policy dirty, so open tabs re-resolve when you return to the browser, exactly as they do
  after the default itself changes. A choice outlives the tab it was made in, so it is
  listed rather than left invisible.
- Host matching ignores case and a leading `www.`.

## What changes

- User agent: desktop Chrome on Linux (`X11; Linux x86_64`), keeping the mobile
  WebView's Chrome major version. `Mobile` is stripped from the token list, so a site
  never receives a UA that claims to be both desktop and mobile.
- User-agent client hints: mobile/desktop, platform, architecture, bitness, model,
  brand/full-version list, and form factors where the installed WebView supports them.
- Layout viewport: **the desktop layout width**, 980 CSS pixels. A document-start script
  replaces whatever `width=device-width` the page asked for, and a `MutationObserver`
  keeps it replaced for pages that write their own viewport later.
- Overview scaling (`loadWithOverviewMode`, `setInitialScale(0)`) fits that width to the
  screen, pinch zoom stays available with `user-scalable=yes, maximum-scale=5` even on a
  page that asks for a locked viewport, and the user's text zoom still applies on top.

### Why the layout width, and why 980px

The user agent only changes what a server sends. A responsive site still decides its
layout from the viewport it was given, so while the viewport is a phone's width the page
keeps rendering its mobile layout and the toggle looks like it did nothing - which was
the reported complaint: the page reloaded to exactly the same thing.

Chromium reaches the same conclusion from the other side. Request-desktop-site sets
`prefs.viewport_meta_enabled = false`, the author's `<meta name=viewport>` is dropped in
`Document::setViewportDescription`, and the page falls back to the `min-width: 980px` in
Chromium's own `viewportAndroid.css`. The change that did this was motivated by
"from the user point of view it's just very frustrating when you click 'Request Desktop
Site' and the page reloads to exactly the same thing."

WebView exposes no switch for the viewport meta, so Phormi forces the same width with a
document-start script - the one place that runs before the page can lay itself out, and
the mechanism Phormi already uses for image blocking and tab-memory tracking.

980px and not a larger desktop slab: a 1280px viewport scaled into a ~412dp phone once
shrank text to about a third of its size and pushed edge controls off the usable area.
980px is Chrome's own fallback, so a page tuned for Chrome's desktop mode is tuned for
this too, and readability is carried by overview scaling plus the user's text zoom rather
than by narrowing the layout back to the phone.

## When the mode is applied

- Before omnibox navigation, new-tab loads, deferred-tab resume, and tab restoration.
- Before ordinary main-frame link navigations and cross-host redirects.
- Before Back/Forward when the target history entry belongs to another host.
- To every live tab when the global default changes; live website tabs are reloaded so
  the change is visible immediately. Dormant tabs apply the resolved mode on resume.
- Toggling the current host also updates other live tabs on that same host.
- The desktop width is held for the whole life of the document by the document-start
  script, so a rotation needs no re-injection; a resize reflow runs instead. On a WebView
  too old for document-start scripts the same script is applied after load and again
  after rotation.
- Switching a site back to mobile removes its script, so the page really does get its own
  viewport again.

## Validation

- `PhormiDesktopModeTest`: host resolution in both directions, `www.`/case folding, the
  mutual exclusion of the two override sets, the per-site choice list and its removal, the desktop UA keeping the mobile Chrome major,
  `canToggle` over blank/local/search pages, the 980px desktop viewport (width, zoom,
  observer), the honest `platformVersion`, and the rotation reflow.
- `python3 tools/audit_desktop.py`
- `python3 tools/audit_project.py`
- `python3 tools/audit_search.py`
- `gradle testDebugUnitTest`
- `gradle lintDebug`
- Browser settings → Website layout: the **Per-site choices** row counts the stored
  exceptions, removing one drops it from both sets and lets the host follow the default
  again, and open tabs re-resolve on return to the browser.
- Device/emulator pass: one-tap per-site toggle on a responsive site (the layout must
  actually widen - GitHub, a news site), global toggle, cross-host link, Back/Forward,
  new tab, deferred tab resume, split view, rotation, text still readable at the default
  text zoom, zoom reachable on a page that forbids it, and Phormi Search remaining
  mobile-first.

The sandbox used for this change does not include Java/Gradle/Android SDK or an emulator,
so compilation, unit tests, lint, and visual behavior are validated in CI rather than locally.
