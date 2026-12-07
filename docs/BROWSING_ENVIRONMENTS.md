# Browsing environments

A **browsing environment** is a named WebView profile: its own cookies, storage,
saved logins, HTTP auth data and geolocation grants. Two environments can be signed
into the same website as two different accounts at the same time, and neither can
read the other's data.

Environments are separate identities, not separate windows. Tab groups organise
tabs; environments separate *who a tab is*. A tab has exactly one environment for
its whole life unless it is deliberately moved, and moving it reloads the page
inside the other environment's session.

## Requirement

Named environments need the AndroidX WebView feature `MULTI_PROFILE`, which the
installed WebView provider either has or does not. Phormi asks
(`PhormiEnvironmentManager.isSupported()`) instead of assuming:

- when it is supported, `Default` plus every named environment exist;
- when it is not, `Default` is the only environment, the chooser offers nothing
  else, the badge never appears, and **New environment** is disabled with the
  reason on the button. A selection that cannot be honoured is never offered.

## Where the environment is visible

| Surface | What it says |
| --- | --- |
| Identity row, under the address bar | `◎ Work` while the active tab is not in `Default`. Tap to move this tab. |
| Browsing environments screen | One row per environment: open tab count, when it was last used, and `new tabs use this` on the selected one. |
| Tab overview | Each card names its environment in **every** layout, including the default list, and search matches it. |
| Menu | `◎  Browsing environments` opens the screen above. |

The badge lives on the **identity row** under the address bar rather than on a tab
chip on purpose. The tab strip is wide-screen chrome: on a phone it is not shown at
all, so a colour on a chip would be invisible exactly where the mistake happens -
acting on a page that is already open under an identity the user did not mean.

It does not live inside the address field either, which is where the first version
of it sat. A 360dp phone spends 244dp of the top row on fixed buttons - back,
forward, refresh, the tab count and the menu - leaving the address field about
112dp. A pill in there took width from the one thing that field is for, and the tab
group's badge, which shares the row, would have taken what was left. As a sibling
row each identity gets the width its name needs and the URL keeps its field. The row
is `gone` while both badges are hidden, so a tab in `Default` and in no group shows
exactly the browser it showed before either feature existed.

The overview's list is the default layout, and it used to drop its status line
entirely to stay compact - so a tab's environment was invisible there by default, and
invisible in the browser too. A compact row now keeps the identity and drops only the
decoration ("Current", "Not started"), which the row already shows by itself.

The badge reports the environment of the **active tab**, not the setting for future
tabs. Those are different things: the setting decides what a new tab starts in,
while the badge answers "who am I on this page right now?".

`Default` gets no badge. Almost every tab is `Default`, so a permanent pill would
be chrome noise the user learns to ignore, and the moment it changes to a real name
is the moment it matters. Hidden also covers the unsupported case, where nothing
but `Default` can exist.

`Ghost` tabs badge as `◎ Ghost`. Tapping says why they cannot be moved: a Ghost tab
is forgotten when it closes, so it stays in the Ghost environment.

## Choosing versus moving

Two different actions, kept apart because confusing them is how a page ends up in
the wrong identity:

- **Choose for new tabs** — the environments screen. Selecting a row sets what new
  tabs and the URL launcher will use. Open tabs are untouched.
- **Move this tab** — tap the badge. The dialog names the environment the tab is
  using now, and choosing another one rebuilds that tab's WebView inside the new
  profile and reloads its page. Picking the environment it is already in does
  nothing, so a page is not reloaded and its scroll position lost for no reason.

## Deleting an environment

Deleting destroys everything logged in inside it, so it is guarded twice:

1. **Refused while tabs belong to it.** The count is read from the saved session at
   the moment of the tap, not from the rendered row, because the browser can open a
   tab in between. WebView itself refuses to delete a profile a live WebView is
   using, but only while that WebView exists - with the browser backgrounded the
   tabs are merely persisted, and they would be restored into an environment that no
   longer exists. The refusal names the count: `Close 2 tabs in Work first, then
   delete it.`
2. **Confirmed when it is allowed**, saying plainly that cookies, saved logins and
   site data inside that environment go with it and that websites there will sign
   the user out.

`Default` and `Ghost` are never deletable. The environment chosen for new tabs is
moved back to `Default` only after a delete that actually happened, so a refusal
never silently changes what new tabs use.

## Retirement after 30 days

A named environment that has not been used for 30 days is removed automatically.
The rule is deliberately narrow:

- an environment open in a tab is never retired, however old its last use is;
- `Default` and `Ghost` are never retired;
- an environment is retired only when it has a recorded last-used stamp older than
  the cutoff.

Creation dates the environment, so the stamp exists from the start. Profiles that
predate that - or that a path forgot to date - are **adopted**: the first time the
cleanup sees one, it records that moment instead of deleting it. Without adoption
an undated profile could never satisfy the 30-day promise, and with a naive reading
of it a brand-new environment could be deleted for being new.

The cleanup runs at most once a minute, and only writes the stored stamps when it
actually adopted or retired something.

## Names

A name is refused, with a reason, before the WebView is asked:

- blank, or longer than 40 characters (it has to survive a phone-width pill);
- `Default` or `Ghost`, in any casing - both are reserved;
- a case-insensitive clash with an existing environment. WebView profile names are
  case-sensitive, so `work` beside `Work` would be two environments no user can tell
  apart in a list;
- anything containing `/ \ : * ? " < > |` or a control character. Profile names
  become directory names below the WebView data directory.

Names are trimmed everywhere they are read, so a profile stored as `" Work "` is one
environment, not two.

## The URL launcher

The environments screen can open an address inside the selected environment, for
legitimate manual testing. What typed text becomes is decided by
`PhormiNetworkPolicy.launchTarget`, the same policy that owns every other address
decision in the browser:

| Typed | Opened | Why |
| --- | --- | --- |
| `example.com` | `https://example.com` | public sites stay HTTPS |
| `192.168.1.20:8080` | `http://192.168.1.20:8080` | a LAN box usually speaks HTTP only; forcing TLS made it unreachable |
| `localhost:3000`, `nas:8080`, `printer.local` | `http://…` | loopback, private ranges, `.local`/`.lan` names and single-label devices with a port |
| `HTTP://Example.com/Path` | `http://example.com/Path` | the scheme is lowercased because callers match on it, and the host because host names are not case-sensitive. The path keeps its case, because paths are. |
| `https:example.com` | `https://example.com` | a scheme with no authority is repaired |
| `kotlin tutorial`, `kotlin` | Phormi search | a phrase is a search; so is a single word, which as a hostname resolves nowhere |
| `file:`, `about:`, `data:`, `javascript:`, `intent:`, `mailto:` | refused | not schemes this browser opens; the screen says so instead of doing nothing |
| blank, `https://`, punctuation only | refused | nothing to open |

The launcher hands the address to the browser, which applies the environment to the
new tab's WebView and dates it. It does not pre-create the profile: doing that from
both sides would only hide which step failed.

## What environments are not

- **Not per-site containers.** Nothing is chosen by domain; the tab decides, and it
  keeps that environment across navigation.
- **Not a VPN or a proxy.** The network path is unchanged; see
  `NETWORKS_DATA_VPN.md`.
- **Not synced.** Environments live in the WebView profile store on this device.
- **Not coloured or annotated.** Those belong to tab groups, which organise tabs
  rather than identities; see `TAB_OVERVIEW.md`.
- **Not an incognito mode.** `Ghost` is that, and it is a separate thing: a Ghost tab
  is forgotten when it closes and is not part of the saved session.

## Where the rules live

`PhormiEnvironmentPolicy` holds every decision - which environments exist and in
what order, what a row says, what may be deleted and why not, what the badge shows,
which names are usable, what the cleanup retires and what it adopts. It is pure
Kotlin with no Android imports, so all of it is pinned by
`PhormiEnvironmentPolicyTest` on a plain JVM.

`PhormiEnvironmentManager` is the only class that talks to the WebView profile store
or to the stored tab session: it lists, creates, applies, dates, counts and deletes.
`TabEnvironmentActivity` and the browser chrome only render what those two decide.

`tools/audit_environment.py` guards the shape: one list implementation, the badge on
the identity row (a sibling of the top toolbar, never inside the address field it
would squeeze and never inside the wide-screen-only tab strip) and gated on the
active tab, a delete that counts before it confirms,
the launcher going through the shared address policy, the keys named in one place,
and no `text =` assignment inside an `EditText` initializer.
