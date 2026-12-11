"""The rules Phormi Desktop shares with Phormi for Android, word for word.

Every function here has a twin in the Android app's Kotlin policy objects, and both twins are
held to the same table of decisions in ``tools/policy_vectors/``. Those vectors are *generated
from the shipping Android code* (``PhormiEnvironmentPolicy``, ``PhormiGhostPolicy``,
``PhormiTabOverview``, ``PhormiBrowserChrome``), not written by hand, so the desktop cannot
drift from the phone without a test going red on one side or the other:

- ``desktop/tests/test_policy_parity.py`` runs this module against the vectors;
- ``app/src/test/java/com/uong/phormi/PhormiDesktopParityTest.kt`` runs the Kotlin originals
  against the same file, in CI, on every commit.

What is shared is deliberately limited to the rules that mean the same thing on both platforms:
what an environment is called, which environment a new tab belongs to, what deleting one costs
and how that is worded, which names may become a directory, and how a private session keeps and
then loses its storage. What differs is the platform's own answer to "can you isolate storage at
all" — on Android that is an API level, here it is which webview the operating system handed us
(see :mod:`phormi_desktop.platform`). The composition of those two answers is shared, and the
vectors pin it.

Pure standard library, no imports from the rest of the package, so it runs anywhere Python does
— including a headless CI job with no webview installed.
"""

from __future__ import annotations

import unicodedata
from dataclasses import dataclass
from typing import Iterable, Optional, Sequence
from urllib.parse import urlsplit

DEFAULT = "Default"
GHOST = "Ghost"

#: Same glyph as the Android menu entry, so the badge reads as the feature it belongs to.
BADGE_GLYPH = "◎"

#: Long enough for a real name, short enough to survive a pill.
MAX_NAME_LENGTH = 40

#: Environment names become directory names, so the characters a filesystem refuses are
#: refused here first. This is the same list the Android app rejects, and it happens to be
#: exactly the list Windows refuses in a filename — one rule that serves both platforms.
FORBIDDEN_NAME_CHARS = ('/', '\\', ':', '*', '?', '"', '<', '>', '|')

#: Every private profile is named with this prefix, so stale ones can be recognised.
PROFILE_PREFIX = "PhormiGhost_"

#: The suffix this app gives its private storage directory. Anything else belongs to somebody
#: else and must never be deleted.
DATA_SUFFIX = "ghost"

#: Where the webview keeps its data, below the application's own directory. The same name the
#: Android app uses, so a profile directory looks the same on both platforms.
DATA_DIRECTORY_NAME = "app_webview"

#: A private session whose webview can hold an in-memory profile (WebView2's InPrivate).
ISOLATION_IN_PRIVATE = "in-private"

#: A private session in a real directory that is erased instead (WebKitGTK's persistent store).
ISOLATION_FOLDER = "folder"


def count_label(count: int) -> str:
    """``1 tab`` / ``3 tabs`` — the plural rule every sentence below is built from."""
    return f"{count} {'tab' if count == 1 else 'tabs'}"


def normalize(name: Optional[str]) -> str:
    """The environment a name means: trimmed, or ``Default`` when there is nothing there."""
    if name is None:
        return DEFAULT
    trimmed = name.strip()
    return trimmed if trimmed else DEFAULT


def is_default(name: Optional[str]) -> bool:
    return normalize(name) == DEFAULT


def is_ghost(name: Optional[str]) -> bool:
    return normalize(name).lower() == GHOST.lower()


def is_managed(name: Optional[str]) -> bool:
    """Only a user-created named environment can be deleted or retired."""
    return not is_default(name) and not is_ghost(name)


def environments(raw: Iterable[Optional[str]], supported: bool) -> list[str]:
    """The environments a chooser may offer.

    ``supported`` is the platform's answer to "can this webview hold separate profiles at all".
    Without it there is exactly one environment, and pretending otherwise is how a chooser ends
    up offering a selection that cannot be honoured. Ghost is excluded: it is not a choice, it
    is what a private session uses.
    """
    if not supported:
        return [DEFAULT]
    named = [
        normalized
        for normalized in (normalize(name) for name in raw)
        if normalized and normalized.lower() != GHOST.lower()
    ]
    distinct: list[str] = []
    for name in [DEFAULT, *named]:
        if name not in distinct:
            distinct.append(name)
    # Default first (its sort key is empty), the rest case-insensitively, and equal keys keep
    # the order they arrived in — the same stable sort the Kotlin comparator performs.
    ordered = sorted(
        enumerate(distinct),
        key=lambda pair: (0 if pair[1] == DEFAULT else 1, "" if pair[1] == DEFAULT else pair[1].lower(), pair[0]),
    )
    return [name for _, name in ordered]


def new_tab_environment(
    requested: Optional[str],
    standing: Optional[str],
    opener: Optional[str],
    ghost: bool = False,
) -> str:
    """Which environment a new tab belongs to.

    Ghost, then an explicit request, then a standing choice the user made on purpose, then the
    environment of the tab this one was born from, then Default. A sticky UI selection is not
    in that list as such: ``standing`` only counts when it names a managed environment, so a
    row tap on Default or Ghost cannot quietly become the browser's default.
    """
    if ghost:
        return GHOST
    if requested and requested.strip():
        return normalize(requested)
    if standing and standing.strip() and is_managed(standing):
        return normalize(standing)
    if opener and opener.strip():
        return normalize(opener)
    return DEFAULT


def name_problem(proposed: Optional[str], existing: Sequence[str]) -> Optional[str]:
    """Why a proposed environment name cannot be used, or ``None`` when it can.

    Checked before a directory is created or a webview is asked, so a name that would collide,
    overflow the pill, or land in a profile path is rejected with a reason instead of failing
    somewhere deeper.
    """
    name = (proposed or "").strip()
    if not name:
        return "Enter a name for the environment."
    if len(name) > MAX_NAME_LENGTH:
        return f"Use {MAX_NAME_LENGTH} characters or fewer."
    if any(char in FORBIDDEN_NAME_CHARS or ord(char) < ord(" ") for char in name):
        return f"Avoid {' '.join(FORBIDDEN_NAME_CHARS)} in an environment name."
    if is_default(name):
        return "Choose a different name: every tab starts in the default environment."
    if is_ghost(name):
        return "Ghost is reserved for tabs that are forgotten when they close."
    clash = next((known for known in existing if known.lower() == name.lower()), None)
    # Profile names are case-sensitive, so "work" beside "Work" would be two environments no
    # user can tell apart in a list.
    if clash is not None:
        return f"An environment named {clash} already exists."
    return None


def refusal(name: Optional[str], open_tab_count: int) -> Optional[str]:
    """Why an environment cannot be deleted, or ``None`` when it can."""
    if is_default(name):
        return "The default environment always exists and cannot be deleted."
    if is_ghost(name):
        return "Ghost is reserved for tabs that are forgotten when they close."
    if open_tab_count > 0:
        return f"Close {count_label(open_tab_count)} in {name} first, then delete it."
    return None


@dataclass(frozen=True)
class DeletePlan:
    """What deleting an environment takes, and what to say about it."""

    #: Why it cannot be deleted at all; ``None`` when it can.
    refusal: Optional[str]
    #: Tabs the browser has to close first; 0 when there are none to close.
    tabs_to_close: int
    #: What the confirmation has to say the delete costs.
    warning: str
    #: The action the confirmation offers, or ``None`` when there is nothing to offer.
    action: Optional[str]


def delete_plan(name: Optional[str], open_tab_count: int) -> DeletePlan:
    """Whether a delete may happen, and what it takes.

    Built on :func:`refusal` so the rule stays in one place. The difference is what happens
    next: an environment that is Default or Ghost cannot be deleted and the answer is a
    sentence, but an environment that merely has tabs open in it can be, and the answer is the
    action that closes them.
    """
    normalized = normalize(name)
    blocked = None if is_managed(normalized) else refusal(normalized, 0)
    count = max(open_tab_count, 0) if blocked is None else 0
    # The tabs are named in the warning because they are part of what the delete does, not a
    # side effect of it: the user has to know the pages they had open go too.
    tabs_go = f" Its {count_label(count)} close with it." if count > 0 else ""
    warning = (
        f"This removes the cookies, saved logins and site data inside {normalized}. "
        f"Websites in it will sign you out, and it cannot be undone.{tabs_go}"
    )
    if blocked is not None:
        action = None
    elif count > 0:
        action = f"Close {count_label(count)} and delete"
    else:
        action = "Delete"
    return DeletePlan(refusal=blocked, tabs_to_close=count, warning=warning, action=action)


def is_blank_url(url: Optional[str]) -> bool:
    """The addresses that mean "nothing is loaded here"."""
    trimmed = (url or "").strip().lower()
    return trimmed in ("", "about:blank", "about:newtab", "chrome://newtab")


def host(url: Optional[str]) -> str:
    """Compact host label: ``https://www.example.com/path`` -> ``example.com``.

    Anything that is not a parseable absolute address gives an empty string rather than a
    guess, because the callers turn empty into a placeholder of their own.
    """
    try:
        name = urlsplit((url or "").strip()).hostname or ""
    except ValueError:
        return ""
    name = name.lower()
    return name[4:] if name.startswith("www.") else name


def tab_label(title: str, address: str, tab_id: int) -> str:
    """What a tab chip says: the page title, then its host, then a plain placeholder."""
    cleaned = (title or "").strip()
    if cleaned and not is_blank_url(cleaned):
        return cleaned
    named_host = host(address)
    return named_host if named_host else f"Ghost tab {tab_id}"


def incoming_url(raw: Optional[str]) -> Optional[str]:
    """Only an ordinary web address is carried into a new window; anything else is ignored.

    ``file:``, ``javascript:`` and ``content:`` targets a page asks to open are dropped here,
    which is the desktop's version of the same rule the Android Ghost window applies.
    """
    value = (raw or "").strip()
    if "://" not in value:
        return None
    scheme = value.split("://", 1)[0].lower()
    return value if scheme in ("http", "https") else None


def next_active_index(closed_index: int, remaining: int) -> int:
    """Which tab takes over when one closes: the neighbour before it, else the first.

    ``closed_index`` is the index the tab held *before* it was removed and ``remaining`` the
    number left after. -1 means nothing is left to select.
    """
    if remaining <= 0:
        return -1
    if closed_index <= 0:
        return 0
    return min(closed_index - 1, remaining - 1)


def stale_profiles(existing: Iterable[str], restored: Optional[str]) -> list[str]:
    """Private profiles left on disk by sessions that are over.

    A private profile is session-only, so any profile with the prefix that is not the one this
    session restored belongs to a session that ended — including one the system killed before
    it could clean up — and is deleted at start-up. Names without the prefix are never
    touched: those are the user's named browsing environments.
    """
    keep = (restored or "").strip()
    return [
        name
        for name in existing
        if name.lower().startswith(PROFILE_PREFIX.lower()) and name.lower() != keep.lower()
    ]


def private_data_directory(data_dir: Optional[str], suffix: Optional[str]) -> Optional[str]:
    """The private storage directory a session may erase, or ``None`` when it may not.

    This path is deleted wholesale, so it is only ever returned for the suffix this app sets
    itself: an empty suffix means the shared default directory, and any other name belongs to
    something that is not a Phormi private session. ``None`` is the safe answer, and callers
    leave the disk alone when they get one.
    """
    if data_dir is None:
        return None
    root = data_dir.strip().rstrip("/")
    if not root.strip():
        return None
    if suffix is None:
        return None
    name = suffix.strip()
    if name != DATA_SUFFIX:
        return None
    if any(char in ("/", "\\", ".") for char in name):
        return None
    return f"{root}/{DATA_DIRECTORY_NAME}/{name}"


def can_run(platform_can_isolate: bool, storage_ready: bool) -> bool:
    """Whether a private session can be honest about being private.

    The same composition the Android app uses: the platform must be able to give this session
    storage of its own, *and* that storage must actually have been prepared. On Android the
    first half is an API level; here it is which webview the operating system handed us, and
    the second half is whether the private directory was created (and any leftover erased).
    """
    return platform_can_isolate and storage_ready


def can_offer(platform_can_isolate: bool) -> bool:
    """Whether a private session may be offered at all, asked before any storage exists.

    Deliberately weaker than :func:`can_run`: the offer is made from a window that has not
    prepared a directory yet, and answering the stronger question there is how the Android app
    once refused Ghost mode on every device and blamed the platform for it.
    """
    return platform_can_isolate


def blocked_reason(platform_can_isolate: bool, storage_ready: bool) -> Optional[str]:
    """What to tell the user when a private session may not open, or ``None`` when it may.

    The message names the consequence rather than a version number, and both refusals end the
    same way: what the user most needs to hear is that turning a private window down cost them
    nothing, because the fallback this replaced erased their logins.
    """
    if can_run(platform_can_isolate, storage_ready):
        return None
    if not platform_can_isolate:
        return (
            "This system's webview cannot give a private window storage of its own, so it would "
            "share your normal browsing's cookies and logins — or erase them. Nothing was erased "
            "and normal browsing is unchanged."
        )
    return (
        "Phormi could not open a private storage directory on this system, so a private window "
        "would share one with your normal browsing. Nothing was erased and normal browsing is "
        "unchanged."
    )


def isolation(in_private_supported: bool) -> str:
    """How this session keeps, and then loses, its storage.

    Two ways to be private, and the second is not a downgrade in what it erases: where the
    webview can hold an in-memory profile the session uses it, and where it cannot the session
    uses a real directory that is already separate from normal browsing and erases the whole
    directory instead — at the start of a fresh session, so it cannot inherit the last one, and
    again on exit.
    """
    return ISOLATION_IN_PRIVATE if in_private_supported else ISOLATION_FOLDER


# ---------------------------------------------------------------------------------------------
# Turning a typed query into a page.
#
# The table below is `PhormiSearchProviders` and the destination rule is
# `PhormiGhostPolicy.searchDestination`. Both are shared rather than reimplemented for the same
# reason the Android app keeps them in one object: the omnibox is not the only surface that turns
# a query into a page, and two copies of one table is how a browser ends up searching somewhere
# the user did not choose.
# ---------------------------------------------------------------------------------------------

#: The engine a profile uses until the user picks one. `PhormiBrowserPreferences.DEFAULT_SEARCH_PROVIDER`.
DEFAULT_SEARCH_PROVIDER = "Google"

#: Where a search goes when the chosen engine cannot be opened as an ordinary page.
#: `PhormiGhostPolicy.FALLBACK_PROVIDER` and its private `FALLBACK_SEARCH`.
FALLBACK_PROVIDER = "Google"
FALLBACK_SEARCH = "https://www.google.com/search?q="

#: `PhormiSearchProviders.all`, in order, as (name, browse page). Only the *browse* destination is
#: ported: the fetch destinations belong to Phormi Search's own multi-engine results page, which
#: the desktop build does not render.
SEARCH_PROVIDERS: tuple[tuple[str, str], ...] = (
    ("Google", "https://www.google.com/search?q={query}"),
    ("Bing", "https://www.bing.com/search?q={query}"),
    ("DuckDuckGo", "https://duckduckgo.com/?q={query}"),
    ("Brave", "https://search.brave.com/search?q={query}"),
    ("Yahoo", "https://search.yahoo.com/search?p={query}"),
    ("Ecosia", "https://www.ecosia.org/search?q={query}"),
    ("Mojeek", "https://www.mojeek.com/search?q={query}"),
    ("Startpage", "https://www.startpage.com/sp/search?query={query}"),
    ("Qwant", "https://www.qwant.com/?q={query}&t=web"),
    ("Yandex", "https://yandex.com/search/?text={query}"),
    ("Swisscows", "https://swisscows.com/en/web?query={query}"),
)

#: Engines the browser offers but Phormi Search does not fetch — `PhormiSearchProviders.browseOnly`.
BROWSE_ONLY_PROVIDERS: tuple[tuple[str, str], ...] = (
    ("YouTube", "https://www.youtube.com/results?search_query={query}"),
)

#: Characters `java.net.URLEncoder` leaves alone. Python's own quoter keeps `~` and escapes `*`,
#: which is the other way round, so the encoder is written out rather than borrowed.
_ENCODE_SAFE = frozenset(
    "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.-*_"
)


def url_encode(query: str) -> str:
    """`java.net.URLEncoder.encode(query, "UTF-8")`, byte for byte.

    Spaces become ``+``, and the four punctuation characters Java treats as safe (``.`` ``-``
    ``*`` ``_``) are left alone while everything else — including ``~``, which Python's quoter
    would keep — is percent-encoded from its UTF-8 bytes. Getting this wrong is invisible in a
    test that only uses ASCII words, which is why the vectors include ``a*b~c``, ``café`` and an
    emoji.
    """
    out: list[str] = []
    for byte in query.encode("utf-8"):
        char = chr(byte)
        if char in _ENCODE_SAFE:
            out.append(char)
        elif char == " ":
            out.append("+")
        else:
            out.append(f"%{byte:02X}")
    return "".join(out)


def offered_names() -> list[str]:
    """Every engine the browser offers, whether Phormi Search fetches it or not."""
    return [name for name, _ in SEARCH_PROVIDERS] + [name for name, _ in BROWSE_ONLY_PROVIDERS]


def browse_url(name: Optional[str], query: str) -> Optional[str]:
    """The page to open for an engine, or ``None`` when no such engine is known.

    Exact, case-sensitive match on the name, because that is what the shared table does: an
    engine list that fuzzy-matched would send a query to a provider the user never picked.
    """
    wanted = name or ""
    for candidate, template in SEARCH_PROVIDERS + BROWSE_ONLY_PROVIDERS:
        if candidate == wanted:
            return template.replace("{query}", url_encode(query))
    return None


def search_destination(provider: Optional[str], query: str) -> str:
    """Where a typed search goes: the engine the user chose, never a hard-coded one.

    A private window is the last place to send a query somewhere the user did not pick, so the
    provider is a parameter all the way down. An engine that cannot be opened as an ordinary page
    falls back to :data:`FALLBACK_PROVIDER` — the same destination the shared table gives that
    engine — and a query that is only whitespace goes nowhere at all.
    """
    encoded = url_encode(query.strip())
    if not encoded.strip():
        return ""
    return (
        browse_url((provider or "").strip(), query)
        or browse_url(FALLBACK_PROVIDER, query)
        or FALLBACK_SEARCH + encoded
    )


# ---------------------------------------------------------------------------------------------
# What typed text means: an address or a search.
#
# `PhormiNavigation` — one heuristic shared by the toolbar omnibox and the new-tab search field,
# ported whole. Its guarantee is the important part: a typed non-web scheme (`javascript:`,
# `data:`, `file:`) becomes a *search*, never a page load, so nothing that is not http or https
# reaches the webview. Refusing it instead would be a third behaviour, and loading it would be
# the bug this rule exists to prevent.
# ---------------------------------------------------------------------------------------------

KIND_SEARCH = "SEARCH"
KIND_ADDRESS = "ADDRESS"

#: Java's `Character.isWhitespace` is not Python's `str.isspace`: a non-breaking space is
#: whitespace to Python and not to Java. The difference decides whether "caf\u00a0example.com" is
#: one token or two, so the predicate is written out rather than borrowed.
_JAVA_WHITESPACE = frozenset(" \t\n\u000b\f\r\u001c\u001d\u001e\u001f")
_JAVA_NOT_WHITESPACE_SPACES = frozenset("\u00a0\u2007\u202f")


def _category(char: str) -> str:
    return unicodedata.category(char)


def _is_whitespace(char: str) -> bool:
    if char in _JAVA_WHITESPACE:
        return True
    if char in _JAVA_NOT_WHITESPACE_SPACES:
        return False
    return _category(char) in ("Zs", "Zl", "Zp")


def _is_letter(char: str) -> bool:
    """`Character.isLetter`: any Unicode letter category."""
    return _category(char).startswith("L")


def _is_digit(char: str) -> bool:
    """`Character.isDigit`: decimal digits only, so "²" is not one."""
    return _category(char) == "Nd"


def _trim(value: str) -> str:
    """`String.trim()`, which trims `Char::isWhitespace` and nothing else."""
    start = 0
    end = len(value)
    while start < end and _is_whitespace(value[start]):
        start += 1
    while end > start and _is_whitespace(value[end - 1]):
        end -= 1
    return value[start:end]


def _before(value: str, delimiter: str) -> str:
    """`substringBefore`: the whole string when the delimiter is absent."""
    return value.split(delimiter, 1)[0]


def _after_last(value: str, delimiter: str) -> str:
    """`substringAfterLast`: the whole string when the delimiter is absent."""
    return value.rsplit(delimiter, 1)[-1]


@dataclass(frozen=True)
class Target:
    """What the omnibox decided: a page to open, or a query to search for."""

    kind: str
    value: str


def looks_like_host_name(raw: str) -> bool:
    """Whether typed text is a host name rather than a phrase.

    Stricter than "has a dot and no space", because that test treats "version 1.5" and "what.is"
    the same way. The top-level label has to be at least two *letters* — which is why an IP
    address is a search, not a destination — and every label has to be letters, digits or hyphens.
    """
    value = _trim(raw)
    if not value or any(_is_whitespace(char) for char in value):
        return False
    if "." not in value:
        return False
    tld = _before(_before(_after_last(value, "."), "/"), ":")
    if len(tld) < 2 or not all(_is_letter(char) for char in tld):
        return False
    host = _before(_before(_before(value, "/"), ":"), "?")
    parts = host.split(".")
    return len(parts) >= 2 and all(
        part and all(_is_letter(char) or _is_digit(char) or char == "-" for char in part)
        for part in parts
    )


def resolve_navigation(raw_input: str) -> Optional[Target]:
    """What typed text means, or ``None`` when nothing was typed.

    Non-web schemes come back as :data:`KIND_SEARCH` with the text unchanged: the search engine
    then receives it as a query, which is harmless, instead of the webview receiving it as a
    navigation, which is not.
    """
    raw = _trim(raw_input)
    if not raw:
        return None
    lowered = raw.lower()
    if lowered.startswith("http://") or lowered.startswith("https://"):
        return Target(KIND_ADDRESS, raw)
    if "://" in raw:
        scheme = _before(raw, "://").lower()
        if scheme != "http" and scheme != "https":
            return Target(KIND_SEARCH, raw)
        return Target(KIND_ADDRESS, raw)
    if looks_like_host_name(raw):
        return Target(KIND_ADDRESS, f"https://{raw}")
    return Target(KIND_SEARCH, raw)
