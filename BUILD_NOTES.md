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
