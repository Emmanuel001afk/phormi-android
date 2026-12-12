"""The start page: the phone's ``activity_start_page.xml``, rendered as a local page.

The phone's start page is not a website. It is a layout in the APK — a logo, the word "Phormi",
"A little more room to explore.", a search box, an action row and a grid of Quick Access tiles
(``app/src/main/res/layout/activity_start_page.xml``). The first version of this replica opened
``https://phormi.app/start`` instead: a URL that appears nowhere in the Android app and resolves to
nothing, so the packaged browser opened onto a dead page and looked like a browser that could not
browse. This module is the correction, and the desktop format of the same screen.

Two things about it are deliberate, and both follow rules this package already keeps.

**It carries no bridge.** pywebview exposes ``js_api`` to *every* page loaded in a window, so a
window that will one day hold ``https://someone.elses.site`` must never be given one — a remote page
that can call ``api.delete_selected_environment`` is not a browser. The start page is therefore plain
markup: Quick Access tiles are ordinary links, which is all a start page needs them to be.

**A control that cannot work is not drawn.** The phone's start page has its own search box because
the phone has no permanent address bar; the desktop bar is always on screen above this page and
holds the real omnibox, so a second box here would either duplicate it or — worse — resolve a typed
``example.com`` as a *search* through a plain HTML form instead of through
:func:`phormi_desktop.policy.resolve_navigation`, which is the one rule the phone and the desktop
share and the reason the two answer the same question the same way. So the box is not drawn, and the
page says where the address bar is. The same applies to Tabs, Saved, Files, Ask, News and the AI
button: not built yet, so not drawn, and listed as missing rather than left to be clicked and fail.
"""

from __future__ import annotations

import html
from typing import Sequence

from . import chrome

#: What a tab holds when it is showing this page rather than a website. Not a URL, and deliberately
#: not a scheme a webview would try to fetch: it is a marker the browser recognises before it asks
#: the operating system's webview to load anything.
START_PAGE = "phormi:start"

#: The phone's own words, from ``activity_start_page.xml`` (``start_page_title``,
#: ``start_page_subtitle``). Copied rather than reworded, because a replica that changes the
#: product's voice is not a replica.
TITLE = "Phormi"
SUBTITLE = "A little more room to explore."

#: What the phone's start page offers that this one does not yet, named rather than drawn as dead
#: buttons. Kept here so the page and ``desktop/README.md`` cannot drift apart silently.
NOT_HERE_YET = (
    "Saved pages",
    "Downloads",
    "Ask",
    "News",
    "Tab groups",
    "History",
)

_MARKUP = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>__TITLE__</title>
<style>
__PALETTE__
__CSS__
</style>
</head>
<body>
<main>
  <header>
    <div id="logo" aria-hidden="true">&#9678;</div>
    <div id="branding">
      <h1>__TITLE__</h1>
      <p id="subtitle">__SUBTITLE__</p>
    </div>
  </header>

  <p id="where-the-bar-is">
    The address bar is the strip above this page, and it is always there. Type an address or a
    search into it and press Enter.
  </p>

  <section>
    <h2>Quick access</h2>
    __TILES__
  </section>

  <section id="missing">
    <h2>Not here yet</h2>
    <p>__MISSING__</p>
    <p class="note">
      These are not switched off and they are not broken. They have not been written.
    </p>
  </section>

  <footer>__ENVIRONMENT__</footer>
</main>
</body>
</html>
"""

_CSS_BODY = """
* { box-sizing: border-box; }
html, body {
  margin: 0; padding: 0; background: var(--background); color: var(--text);
  font: 15px/1.5 "Segoe UI", system-ui, -apple-system, "DejaVu Sans", sans-serif;
}
main { max-width: 720px; margin: 0 auto; padding: 40px 24px 64px; }
header { display: flex; align-items: center; gap: 12px; }
#logo {
  width: 44px; height: 44px; border-radius: 12px; background: var(--accent);
  color: var(--on-accent); font-size: 24px; display: flex;
  align-items: center; justify-content: center;
}
h1 { margin: 0; font-size: 28px; font-weight: 700; line-height: 1.1; }
#subtitle { margin: 6px 0 0; font-size: 13px; color: var(--secondary); }
#where-the-bar-is {
  margin: 24px 0 0; padding: 14px 16px; background: var(--surface);
  border: 1px solid var(--border); border-radius: 12px;
  font-size: 14px; color: var(--secondary);
}
section { margin-top: 32px; }
h2 { margin: 0 0 12px; font-size: 13px; font-weight: 700; letter-spacing: .02em; }
#tiles { display: grid; grid-template-columns: repeat(auto-fill, minmax(96px, 1fr)); gap: 10px; }
a.tile {
  display: block; padding: 14px 8px; background: var(--surface);
  border: 1px solid var(--border); border-radius: 12px; text-decoration: none;
  color: var(--text); text-align: center; overflow: hidden;
}
a.tile:hover { border-color: var(--accent); background: var(--accent-soft); }
a.tile .host { display: block; font-size: 12px; word-break: break-all; }
#empty {
  padding: 18px 16px; background: var(--surface); border: 1px dashed var(--border);
  border-radius: 12px; font-size: 14px; color: var(--secondary);
}
#missing p { margin: 0 0 6px; font-size: 14px; color: var(--secondary); }
#missing .note { font-size: 13px; color: var(--secondary); }
footer {
  margin-top: 40px; padding-top: 16px; border-top: 1px solid var(--border);
  font-size: 12px; color: var(--secondary);
}
"""


def _palette_block() -> str:
    """The brand's colours as CSS variables, from the one table ``chrome.py`` keeps.

    Built from :func:`phormi_desktop.chrome.css_variables` rather than retyped, so the start page
    and the bar cannot drift into two slightly different Phormis — and both stay tied to
    ``app/src/main/res/values/colors.xml``, which is where the phone's colours live.
    """
    return ":root {\n" + "\n".join(
        f"  {name}: {value};" for name, value in chrome.css_variables().items()
    ) + "\n}"


def _tile(url: str) -> str:
    """One Quick Access tile, as a plain link.

    A plain link on purpose: this page has no bridge to Python, and a tile does not need one. The
    label is the host rather than a fetched favicon — the phone gets its favicons from a third-party
    service per tile, and a start page that leaks which sites you keep to that service before you
    have visited any of them is not a trade this replica makes silently.
    """
    label = url.split("//", 1)[-1].split("/", 1)[0] or url
    safe = html.escape(url, quote=True)
    return (f'<a class="tile" href="{safe}"><span class="host">'
            f'{html.escape(label)}</span></a>')


def start_page_html(quick_access: Sequence[str] = (), environment: str = "",
                    private: bool = False) -> str:
    """The start page as one self-contained document, in the brand's own palette.

    ``quick_access`` is the user's own list, read from the settings file the bar writes; it is not a
    set of sites chosen for them. When it is empty the page says so rather than filling the grid
    with somebody else's favourites.
    """
    if quick_access:
        tiles = '<div id="tiles">' + "".join(_tile(url) for url in quick_access) + "</div>"
    else:
        tiles = (
            '<div id="empty">Nothing here yet. Open a page and press the star in the bar above to '
            "keep it here. Once Phormi keeps a history, this fills from the sites you actually "
            "use.</div>"
        )
    where = ["Private window" if private else environment] if (private or environment) else []
    footer = (
        "This window is private. It forgets its directory when it closes and never stores a tab "
        "list." if private else (where[0] if where else "")
    )
    return (
        _MARKUP.replace("__PALETTE__", _palette_block())
        .replace("__CSS__", _CSS_BODY)
        .replace("__TITLE__", html.escape(TITLE))
        .replace("__SUBTITLE__", html.escape(SUBTITLE))
        .replace("__TILES__", tiles)
        .replace("__MISSING__", html.escape(", ".join(NOT_HERE_YET)))
        .replace("__ENVIRONMENT__", html.escape(footer))
    )


def is_start_page(target: object) -> bool:
    """Whether a tab is showing this page rather than a website."""
    return target == START_PAGE
