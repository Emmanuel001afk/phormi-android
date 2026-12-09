# Browser security controls

## Cleartext navigation

All top-level HTTP destinations pass through `PhormiNetworkPolicy` before a page request
is allowed. The address bar, in-page links, restored/deferred tabs, incoming URLs,
AI-requested navigation, and Ghost mode use the same gate. `shouldOverrideUrlLoading`
handles interactive navigation, while `shouldInterceptRequest` is the pre-socket fallback
for app-originated loads and redirect targets. Public HTTP downloads use the same explicit
consent before the transfer is queued. A public HTTP host is remembered only after the user
explicitly chooses Continue. Private-network addresses remain available; the local-network
setting only controls their label in site information.

Cancelling the warning costs a suspended tab nothing but the page it was asking for: it
stays suspended with its address, title, search and navigation snapshot, and tapping it
asks again (`PhormiTabResumePolicy`). Only a navigation with no page behind it - an address
typed into a live tab - becomes a New tab.

## Browser Lock PIN

New local PINs must be 8–64 ASCII digits. Phormi stores a random-salted
PBKDF2-HMAC-SHA-256 verifier instead of an unsalted fast hash. Four failed attempts are
allowed before lockout; subsequent delays increase exponentially up to five minutes.
Older SHA-256 PIN records are upgraded to the salted format after a correct verification.
Android device authentication remains the preferred alternative and recovery method.

The verifier and backoff policy are covered by `PhormiPinSecurityTest`. The local lock is
an app-level convenience control, not a replacement for the device's screen lock or a
hardware-backed credential vault.

## Browser AI sensitive fields

DOM-based browser AI and the accessibility-driven assistant share the sensitive-field
classifier. It considers input type, autocomplete, name/id, placeholder, accessibility
label/description and Android's password metadata, including numeric-password input
classes. Sensitive controls are omitted from the AI's control list, cannot be filled by
AI, and are blocked as coordinate tap targets. Password/PIN/OTP/CVV, API/private keys,
and card/account credentials must be entered by the user. Likely 12–19 digit payment-card
numbers are redacted from AI text context, including accessibility text exposed to the
assistant.

`PhormiSensitiveFieldPolicyTest` covers OTP, CVV, numeric-password and ordinary-field
cases. This is a conservative local filter, not a guarantee that arbitrary page text or
pixels contain no sensitive data; review the page before sharing it with an AI provider.

## Ghost mode

Ghost mode is a **separate process** (`android:process=":ghost"`) with a **separate
Chromium data directory** (`WebView.setDataDirectorySuffix`, set in
`PhormiRepairApplication` before any WebView exists, from the suffix
`PhormiGhostPolicy.DATA_SUFFIX` so the process that sets it and the session that erases it
cannot drift apart) and — where WebView supports multi-profile — a **separate WebView
profile** named `PhormiGhost_<random>` that is deleted when the session ends. Every rule
about what it may and may not do lives in `PhormiGhostPolicy`, which is plain Kotlin and
covered by `PhormiGhostPolicyTest` on a plain JVM.

**It refuses to open when it cannot be private.** What makes Ghost private is the separate
Chromium data directory the `:ghost` process runs in: its own cookie jar, its own storage,
its own cache, none of it shared with normal browsing. That needs API 28, and the suffix
has to have been set for the process that is running. Missing either means the window
would share storage with normal browsing — or erase it — so Ghost says why and closes, and
the browser does not offer the button on a device that would refuse it.

**There are two ways to be private, and the second is not a weaker promise.** Where WebView
supports multi-profile, a session gets a named profile inside that data directory and the
profile is deleted on exit. Where it does not — the feature check answers for the installed
WebView provider's version, not for the device — the session uses the data directory's own
profile, which is already separate from normal browsing, and the whole directory is
**erased instead**: before a fresh session opens, so that it cannot inherit the last one's
cookies and logins, and again when the session ends. A directory that cannot be erased
stops Ghost opening rather than starting a "private" session inside somebody's leftovers.
Requiring multi-profile *as well*, which the first version of this gate did, turned a
private window off on devices that could have had one — and the button then blamed Android
for a restriction the platform does not have.

**The offer and the run are two different questions.** Whether the suffix was really set can
only be answered inside the `:ghost` process, where it is set: in every other process that
flag is false before Ghost has ever been opened. Asking it from the browser — to decide
whether to offer the button — refused Ghost mode on **every device**, and the message named
Android as the reason. `PhormiGhostPolicy.canOffer` is the weaker question any process may
ask; `canRun` is the one Ghost asks of itself once it is running.

**It never erases the default profile.** The fallback this replaced responded to a missing
multi-profile feature by calling `removeAllCookies`, `WebStorage.deleteAllData` and
`GeolocationPermissions.clearAll` — which belong to the *default* profile, so closing Ghost
logged the user out of everything in their normal browser — and it called `clearCache`,
which is per-application, so closing any private tab wiped the browser's cache as well.
A private session now deletes exactly what it owns and nothing else: its own profile, or
the private data directory that is its own — a path `PhormiGhostPolicy.privateDataDirectory`
only ever returns for the suffix this app sets itself, so an empty suffix (the shared
default directory) or a foreign one is refused rather than erased. The suffix is **write-only**
in the public API — `WebView` has a setter and no getter — so the name comes from
`PhormiGhostPolicy.DATA_SUFFIX`, the constant the process read when it set it, and the proof that
it was really set comes from `PhormiRepairApplication.ghostStorageReady`, which only the `:ghost`
process can answer. A path that was guessed at is not a licence to delete a directory tree. What
the directory is named for is documented Chromium layout (`<data dir>/app_webview/<suffix>`); if a
future platform stores it elsewhere, the erase finds nothing and deletes nothing, and the guarantee
that still holds is the important one: a Ghost session can never read or write the identities in
the browser's own directory, because that directory is not the one it runs in.

**Nothing shared is written to keep it private.** An HTTP host the user accepts inside a
private session is remembered for **that session only**: the shared cleartext-host
preference is never written from the `:ghost` process, where the write would be invisible
to the main process, could race it, and would outlive the session it came from. A
**location decision is not remembered** at all — no `locationStore` — so a site that asks
for a location asks again next session. Media grants stay one-shot, as they always were.
The screen is `FLAG_SECURE`, the keyboard gets `IME_FLAG_NO_PERSONALIZED_LEARNING`, and a
download is offered with its consequence stated: it leaves the private session.

**It follows the user's choices.** The **engine the user chose** answers a typed search
(the shared `search_provider` key, resolved through `PhormiSearchProviders.browseUrl`, so
the omnibox and a Ghost window cannot offer different engines), as do the text size and
the JavaScript setting. A private window is not a reason to send a query somewhere the
user did not pick.

**A window a page opens becomes a Ghost tab.** Multi-window support is enabled and
`onCreateWindow` is implemented, so `window.open()` and `target="_blank"` — which were
simply dropped here, killing sign-in flows that open a popup — now open a private tab in
the same profile, exactly as they open a tab in the normal browser.

`tools/audit_menu.py` guards all of it.
