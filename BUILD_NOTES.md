This file marks the build-validation commit after the generic AI provider/model repair.

<!-- Build trigger: central AEM signing -->

### Browser search suggestions

The normal browser's address bar and start-page search show matching local history and favorites.
For Google, Bing, DuckDuckGo and YouTube, online suggestions are enabled by default and partial
search text is sent to the selected provider after a short delay (YouTube suggestions use Google).
The popup identifies that provider. Disable **Online search suggestions** in browser settings to
use local suggestions only. Unsupported engines, including Phormi Search, use local suggestions
only; requests are not redirected to another engine. Obvious addresses, email addresses and paths
are not sent, but this heuristic cannot recognize every sensitive input. Requests contain no app
cookies, are canceled on edits or blur, and unavailable services leave local suggestions usable.
Ghost browsing uses its separate activity and does not use normal history or online autocomplete.

### Keyboard cursor workspace

The keyboard toolbar has a separate **Cursor** panel; the space key is for typing and the
system-navigation inset is no longer a hidden trackpad. Text mode offers directional and
word navigation, selection, Home/End, Delete, cut/copy/paste/select-all and undo/redo via the
active editor's standard input connection. Apps and web editors differ in which commands and
modifier keys they honor; password and other restricted editors enforce their own restrictions.

Pointer mode is explicitly activated from the panel and is confined to the visible normal
Phormi WebView while the keyboard is open. It draws an in-view pointer and dispatches touch
interactions to that same page, with trackpad movement, click, long press, drag/drop, and
buttons that scroll the main document (not independently scrollable subframes). It does not inject input into other apps, Ghost windows, browser chrome,
split-screen, locked/fullscreen views, or hidden/background tabs. It needs no system overlay
or accessibility permissions. Touch emulation is not identical to a physical desktop mouse:
websites may handle clicks, context menus, drag, scrolling, and hover differently. The pointer
and any held gesture are canceled when the panel/editor/browser closes or the tab changes.
