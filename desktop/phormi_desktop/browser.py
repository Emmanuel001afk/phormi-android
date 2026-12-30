"""Tabs, the address bar, environments and Ghost — the browser's behaviour, without a webview.

Everything here is written against :class:`Backend`, a dozen methods that a real pywebview
adapter implements and a test fake records. That split is the reason a browser can be tested on
a headless CI job: the decisions (which environment a tab belongs to, what a delete costs, when a
private session may start) are ordinary Python, and only the last step — asking the operating
system's webview to show a page — belongs to the backend.

Two shapes are worth stating before reading the code:

*On Windows, one native shell hosts the chrome and the page views.* Each tab keeps its own
unprivileged webview; the shell's toolbar has a narrow separate bridge. Other platforms retain
the older separate-window layout.

*A process is a profile.* pywebview chooses the website-data folder once per process, so a tab
that belongs to another environment is opened by starting that environment's process — and a
private session is a process of its own, which is the desktop version of the phone's ``:ghost``
process.
"""

from __future__ import annotations

from dataclasses import dataclass
from threading import Lock
from typing import Any, Callable, Optional, Protocol, Sequence
from urllib.parse import urlsplit

from . import accounts, ask, capsules, downloads, file_preview, library, mail_lab, history as history_module, layout, news, persistence, policy, private_lock, reminders, security, session as session_module, settings as settings_module, start_page as start_page_module, storage, suggestions, tab_groups, translation, site_mode
from .platform import Capabilities
from .chrome_bridge import ChromeBridge

BLANK = "about:blank"
#: The marker a tab holds when it is showing the local start page rather than a website. Not a
#: URL: the phone's start page is a layout in the APK, not a page on the internet, and the first
#: version of this replica pointed at a domain that does not exist — so the packaged browser's
#: first act was to fail to load something. See :mod:`phormi_desktop.start_page`.
START_PAGE = start_page_module.START_PAGE

#: What a tab on the start page is called, since it has no title and no host to be named after.
START_PAGE_LABEL = "New tab"


@dataclass
class Tab:
    """One open page."""

    tab_id: int
    url: str
    title: str = ""
    handle: Any = None
    environment: str = policy.DEFAULT
    group_id: Optional[str] = None

    @property
    def label(self) -> str:
        return policy.tab_label(self.title, self.url, self.tab_id)


@dataclass(frozen=True)
class Outcome:
    """What an action did, in a sentence the user can be shown."""

    ok: bool
    message: str
    spawned: Optional[list[str]] = None


class Backend(Protocol):
    """What Phormi asks an operating system's webview to do."""

    def set_open_request_handler(self, handler: Callable[[Any, str], None]) -> None: ...
    def set_download_manager(self, manager: Any) -> None: ...
    def set_site_mode_resolver(self, resolver: Callable[[str], str]) -> None: ...
    def set_shortcut_handler(self, handler: Callable[[str], None]) -> None: ...
    def focus_chrome(self, target: str) -> None: ...
    def script_control_available(self) -> bool: ...
    def clear_site_data(self, handle: Any) -> dict: ...
    def set_website_script_enabled(self, enabled: bool) -> bool: ...
    def control_download(self, item_id: str, action: str) -> bool: ...
    def open_download(self, path: str, show_folder: bool = False) -> bool: ...
    def renderer(self) -> Optional[str]: ...
    def screen(self) -> tuple[int, int]: ...
    def control_html(self) -> str: ...
    def create_window(self, *, title: str, url: Optional[str] = None, html: Optional[str] = None,
                      js_api: Any = None, rect: layout.Rect, frameless: bool = False,
                      on_top: bool = False, resizable: bool = True) -> Any: ...
    def load_url(self, handle: Any, url: str) -> None: ...
    def load_html(self, handle: Any, markup: str) -> None: ...
    def minimize(self, handle: Any) -> None: ...
    def maximize(self, handle: Any) -> None: ...
    def restore(self, handle: Any) -> None: ...
    def navigation(self, handle: Any, action: str) -> bool: ...
    def find_text(self, handle: Any, text: str) -> Optional[bool]: ...
    def toggle_reader(self, handle: Any) -> Optional[str]: ...
    def page_text(self, handle: Any) -> Optional[str]: ...
    def page_tool(self, handle: Any, operation: str, url: str = '', x: int = 0, y: int = 0) -> Any: ...
    def copy_text(self, text: str) -> bool: ...
    def open_external_url(self, url: str) -> bool: ...
    def capture_preview(self, handle: Any) -> Optional[str]: ...
    def current_url(self, handle: Any) -> Optional[str]: ...
    def title_of(self, handle: Any) -> Optional[str]: ...
    def set_title(self, handle: Any, title: str) -> None: ...
    def move(self, handle: Any, rect: layout.Rect) -> None: ...
    def focus(self, handle: Any) -> None: ...
    def hide(self, handle: Any) -> None: ...
    def show(self, handle: Any) -> None: ...
    def supports_split(self) -> bool: ...
    def set_split(self, left: Any, right: Any) -> None: ...
    def destroy(self, handle: Any) -> None: ...
    def spawn(self, command: Sequence[str]) -> bool: ...
    def run(self) -> None: ...
    def quit(self) -> None: ...


def normalize_address(text: Optional[str], engine: Optional[str] = None) -> tuple[Optional[str], Optional[str]]:
    """What the address bar's text means: a page to open, a search, or nothing at all.

    Two shared rules, in the order the phone applies them. :func:`phormi_desktop.policy.resolve_navigation`
    decides whether the text is an address or a query — and a typed non-web scheme is a *query*,
    never a navigation, so nothing but http and https can reach the webview.
    :func:`phormi_desktop.policy.search_destination` then decides where a query goes: the engine
    the user chose, defaulting the way the phone defaults. The engine is a parameter rather than a
    constant because no surface may pick one for the user — the omnibox, a new tab and a private
    window all ask, and all get the same answer.

    ``None`` for the address means nothing was typed, so there is nothing to do; callers decide
    whether that is a new tab on the start page or an Enter pressed in an empty field.
    """
    target = policy.resolve_navigation(text or "")
    if target is None:
        return None, None
    if target.kind == policy.KIND_ADDRESS:
        return target.value, None
    return policy.search_destination(engine, target.value) or BLANK, None


class Browser:
    """The browser: what is open, where it belongs, and what the chrome window shows."""

    def __init__(self, backend: Backend, session: session_module.Session,
                 start_url: Optional[str] = None) -> None:
        self.backend = backend
        self.session = session
        self.start_url = start_url or START_PAGE
        self.tabs: list[Tab] = []
        self.active: int = -1
        self.split_tab_id: Optional[int] = None
        self.next_id = 1
        self.control: Any = None
        self.panel_open = False
        self.maximized = False
        self.notices: list[str] = []
        self.profile_folder = session_module.profile_folder(session)
        self.record = persistence.SessionRecord() if session.ghost else persistence.read(self.profile_folder)
        self.groups: list[tab_groups.Group] = []
        #: Read by every window, including a private one; written by none that is private.
        self.settings = settings_module.read(session.base_dir)
        # Never construct or write a history store for a private process.
        self.history = None if session.ghost else history_module.History(self.profile_folder)
        self.downloads = downloads.Downloads(self.profile_folder, private=session.ghost)
        self.library = library.Library(self.profile_folder, private=session.ghost)
        self.reminders = reminders.Reminders(self.profile_folder, private=session.ghost)
        self.script_policy = security.ScriptPolicy(self.profile_folder, private=session.ghost)
        self.accounts = accounts.Accounts(self.profile_folder, private=session.ghost)
        self.mail_lab = mail_lab.MailLab()
        self._news_cache: list[dict] = []
        self._ask_history: list[dict] = []
        self._ask_identity: Optional[tuple[str, str, str]] = None
        self._ask_lock = Lock()
        self._tab_previews: dict[int, str] = {}
        self._last_history_url: Optional[str] = None
        self._ghost_lock: Optional[private_lock.PrivateLock] = None
        self._environment_lock: Optional[private_lock.EnvironmentLock] = None

    # --- what this system can do ------------------------------------------------------
    @property
    def capabilities(self) -> Capabilities:
        return self.session.capabilities

    @property
    def standing_choice(self) -> Optional[str]:
        """The "new tabs open here" choice, when it is one this system can honour."""
        return self.settings.standing_choice(self.capabilities.profile_folders)

    @property
    def search_engine(self) -> str:
        """The engine a typed query goes to, shared by every window of this installation."""
        return self.settings.engine()

    @property
    def environment_label(self) -> str:
        return self.session.environment_label

    # --- start-up ---------------------------------------------------------------------
    def start(self) -> Outcome:
        """Prepare storage, then open the chrome bar and the tabs this process is for."""
        refusal = session_module.start_refusal(self.session)
        if refusal:
            return Outcome(False, refusal)
        if self.backend.script_control_available():
            if not self.backend.set_website_script_enabled(self.script_policy.enabled):
                return Outcome(False, 'Website script settings could not be applied. No browser window was opened.')
        if policy.is_managed(self.environment_label) and self.capabilities.profile_folders:
            self._environment_lock = private_lock.EnvironmentLock(self.session.base_dir, self.environment_label)
            if not self._environment_lock.acquire():
                self._environment_lock = None
                return Outcome(False, f"{self.environment_label} is in use or could not be locked. Close its window first. Nothing was erased.")
        if self.session.close_and_delete:
            try:
                return self._close_and_delete()
            finally:
                if self._environment_lock:
                    self._environment_lock.release()
                    self._environment_lock = None
        if self.session.ghost:
            self._ghost_lock = private_lock.PrivateLock(self.session.base_dir)
            if not self._ghost_lock.acquire():
                self._ghost_lock = None
                return Outcome(False, "Another private session is using this storage, or it could not be locked. Nothing was erased.")
            erase = storage.prepare_private(self.profile_folder, self.session.fresh)
            if not erase.ok:
                self._ghost_lock.release()
                self._ghost_lock = None
                # A private session that cannot start clean does not start: the alternative is a
                # window labelled private that is reading the last session's cookies.
                return Outcome(False, erase.reason or "The private directory could not be prepared.")
            if erase.removed:
                self.notices.append("A private directory left over from an earlier session was erased before this one started.")
        if not self.capabilities.profile_folders:
            reason = self.capabilities.environment_reason()
            if reason:
                self.notices.append(reason)
        self.backend.set_open_request_handler(self.open_page_link)
        self.backend.set_shortcut_handler(self.keyboard_shortcut)
        self.backend.set_download_manager(self.downloads)
        self.backend.set_site_mode_resolver(self.site_mode_for_url)
        self._create_control_window()
        restored = self._initial_urls()
        restoring_record = not self.session.urls and not self.session.ghost and bool(self.record.tabs)
        if restoring_record:
            self.groups = list(self.record.groups)
        for index, url in enumerate(restored):
            tab = self._create_tab(url, self.environment_label, activate=False)
            if restoring_record:
                tab.group_id = self.record.tabs[index].group_id
                if not start_page_module.is_start_page(url):
                    tab.title = self.record.tabs[index].title
        if not self.tabs:
            self._create_tab(self.start_url, self.environment_label, activate=False)
        restored_active = self.record.active if not self.session.urls and not self.session.ghost else 0
        self.active = max(0, min(restored_active, len(self.tabs) - 1))
        self.arrange()
        return Outcome(True, f"{len(self.tabs)} {'tab' if len(self.tabs) == 1 else 'tabs'} open in {self.environment_label}.")

    def _initial_urls(self) -> list[str]:
        if self.session.urls:
            # A command line is not more trusted than the address bar: it is resolved by the same
            # rule, so a target another program handed us cannot become a `javascript:` or `file:`
            # navigation either. A phrase becomes a search with the engine the user chose.
            return [
                resolved
                for resolved in (self._resolve_target(url) for url in self.session.urls)
                if resolved
            ]
        if self.session.ghost or not self.record.tabs:
            return []
        # A restored window comes back to what was open; a private one never does.
        return [tab.url or BLANK for tab in self.record.tabs]

    def _resolve_target(self, raw: str) -> Optional[str]:
        address, _ = normalize_address(raw, self.search_engine)
        return address

    def _create_control_window(self) -> None:
        width, height = self.backend.screen()
        self.control = self.backend.create_window(
            title=self._control_title(),
            html=self.backend.control_html(),
            js_api=ChromeBridge(self),
            rect=layout.control_rect(width, height),
            frameless=True,
            on_top=True,
            resizable=False,
        )

    def _control_title(self) -> str:
        badge = policy.BADGE_GLYPH + " " if self.environment_label != policy.DEFAULT else ""
        return f"Phormi — {badge}{self.environment_label}"

    # --- tabs -------------------------------------------------------------------------
    def open_tab(self, url: Optional[str] = None, requested: Optional[str] = None,
                 opener: Optional[str] = None, opener_id: Optional[int] = None) -> Outcome:
        """Open a tab, in the environment it belongs to — starting one if that is not this one."""
        address, problem = normalize_address(url, self.search_engine)
        if problem:
            return Outcome(False, problem)
        environment = policy.new_tab_environment(
            requested=requested,
            standing=self.standing_choice,
            opener=opener or (self.active_tab().environment if self.active_tab() else None),
            ghost=self.session.ghost,
        )
        if environment != self.environment_label:
            return self._open_elsewhere(environment, address or self.start_url)
        # Retain a visual preview while the old tab is still visible; never persist it.
        self._capture_active_preview()
        # Nothing typed means "a new tab", which opens the start page rather than a blank one.
        tab = self._create_tab(address or self.start_url, environment, activate=True)
        source = next((item for item in self.tabs if item.tab_id == opener_id), None)
        if source and not self.session.ghost:
            tab.group_id = source.group_id
        self.arrange()
        self.persist()
        return Outcome(True, f"Opened {tab.label} in {environment}.")

    def open_page_link(self, handle: Any, url: str) -> Outcome:
        """Open a page-requested HTTP(S) window as a tab belonging to its opener's group."""
        source = next((tab for tab in self.tabs if tab.handle is handle), None)
        try:
            parts = urlsplit(url)
            valid = (len(url) <= 4096 and parts.scheme.lower() in ("http", "https")
                     and bool(parts.hostname) and parts.username is None and parts.password is None
                     and not any(ord(char) < 32 for char in url))
        except (TypeError, ValueError):
            valid = False
        if source is None or not valid:
            return Outcome(False, "The page requested an unsupported new-window address.")
        if len(self.tabs) >= 50:
            return Outcome(False, "Too many tabs are open. Close a tab before opening another.")
        return self.open_tab(url, opener=source.environment, opener_id=source.tab_id)

    def _open_elsewhere(self, environment: str, url: str) -> Outcome:
        """A tab that belongs to another profile is opened by that profile's process.

        Not a limitation to apologise for: the other environment's cookies and site data live in
        a directory this process cannot point a webview at, and pretending otherwise is how a
        tab ends up signed in as somebody else.
        """
        if policy.is_managed(environment):
            probe = private_lock.EnvironmentLock(self.session.base_dir, environment)
            if not probe.acquire():
                return Outcome(False, f"{environment} is already open or could not be locked. Close its window first.")
            probe.release()
        command = session_module.command_line(
            self.session, environment=None if environment == policy.GHOST else environment,
            ghost=environment == policy.GHOST, url=url,
        )
        started = self.backend.spawn(command)
        if not started:
            return Outcome(False, f"Phormi could not start a window for {environment}.")
        return Outcome(
            True,
            f"Opened in {environment}, in its own window: each environment keeps its own cookies and site data.",
            spawned=command,
        )

    def _start_page_html(self) -> str:
        """The start page as this process would render it: this user's tiles, this environment."""
        return start_page_module.start_page_html(
            quick_access=self.settings.quick_access,
            environment=self.environment_label,
            private=self.session.ghost,
            search_engine=self.search_engine,
            theme=self.settings.theme,
        )

    def _create_tab(self, url: str, environment: str, activate: bool) -> Tab:
        width, height = self.backend.screen()
        on_start = start_page_module.is_start_page(url)
        handle = self.backend.create_window(
            # The start page is loaded as markup, never fetched: there is nothing to fetch, and a
            # window that will later hold somebody else's website must not be given a bridge.
            title=START_PAGE_LABEL if on_start else policy.tab_label("", url, self.next_id),
            url=None if on_start else url,
            html=self._start_page_html() if on_start else None,
            rect=layout.content_rect(width, height),
        )
        tab = Tab(tab_id=self.next_id, url=url, handle=handle, environment=environment,
                  title=START_PAGE_LABEL if on_start else "")
        self.next_id += 1
        self.tabs.append(tab)
        if activate:
            self.active = len(self.tabs) - 1
        return tab

    def active_tab(self) -> Optional[Tab]:
        if 0 <= self.active < len(self.tabs):
            return self.tabs[self.active]
        return None

    def activate(self, tab_id: int) -> Outcome:
        index = next((i for i, tab in enumerate(self.tabs) if tab.tab_id == tab_id), -1)
        if index < 0:
            return Outcome(False, "That tab is not open.")
        if index != self.active:
            self._capture_active_preview()
            if self.split_tab_id == tab_id and self.active_tab():
                self.split_tab_id = self.active_tab().tab_id
        self.active = index
        self.arrange()
        return Outcome(True, self.tabs[index].label)

    def navigate(self, tab_id: int, url: Optional[str]) -> Outcome:
        """Take the address bar's text to a page."""
        index = next((i for i, tab in enumerate(self.tabs) if tab.tab_id == tab_id), -1)
        if index < 0:
            return Outcome(False, "That tab is not open.")
        address, problem = normalize_address(url, self.search_engine)
        if problem:
            return Outcome(False, problem)
        if address is None:
            # An empty field and Enter is nothing to do, which is what the phone does with it.
            return Outcome(True, "")
        tab = self.tabs[index]
        if self.split_tab_id == tab.tab_id and self.active_tab() is not tab and self.active_tab():
            self.split_tab_id = self.active_tab().tab_id
        tab.url = address
        tab.title = ""
        self.backend.load_url(tab.handle, tab.url)
        self.active = index
        self.arrange()
        self.persist()
        return Outcome(True, tab.url)

    def home(self) -> Outcome:
        """Take the page in front of the user back to the start page."""
        tab = self.active_tab()
        if tab is None:
            return self.open_tab()
        tab.url = START_PAGE
        tab.title = START_PAGE_LABEL
        self.backend.load_html(tab.handle, self._start_page_html())
        self.persist()
        return Outcome(True, "Start page.")

    def save_quick_access(self) -> Outcome:
        """Keep the page in front of the user on the start page's Quick Access grid."""
        refusal = self._settings_refusal()
        if refusal:
            return Outcome(False, refusal)
        self.sync_from_backend()
        tab = self.active_tab()
        if tab is None or start_page_module.is_start_page(tab.url):
            return Outcome(False, "There is no page here to keep.")
        if not tab.url.startswith(("http://", "https://")):
            return Outcome(False, "Only a web address can be kept on the start page.")
        # Ordered, and without duplicates: keeping a page twice is not two tiles, it is one tile
        # the user has to look past.
        self.settings.quick_access = tuple(dict.fromkeys((*self.settings.quick_access, tab.url)))
        stored = self._save_settings(f"Kept {policy.host(tab.url) or tab.url} on the start page.")
        if stored.ok:
            self._refresh_start_pages()
        return stored

    def remove_saved_page(self, url: str) -> dict:
        """Remove a saved page; private windows never change shared preferences."""
        refusal = self._settings_refusal()
        if refusal:
            return self._as_dict(Outcome(False, refusal))
        if url not in self.settings.quick_access:
            return self._as_dict(Outcome(False, "That page is not saved."))
        self.settings.quick_access = tuple(item for item in self.settings.quick_access if item != url)
        result = self._save_settings("Saved page removed.")
        if result.ok:
            self._refresh_start_pages()
        return self._as_dict(result)

    def _refresh_start_pages(self) -> None:
        """Redraw open start pages, but not a website reached from one since the last tick."""
        self.sync_from_backend()
        for tab in self.tabs:
            if tab.handle is not None and start_page_module.is_start_page(tab.url):
                self.backend.load_html(tab.handle, self._start_page_html())

    # --- the window's own controls -------------------------------------------------------
    def _every_window(self) -> list[Any]:
        handles = [tab.handle for tab in self.tabs if tab.handle is not None]
        if self.control is not None:
            handles.append(self.control)
        return handles

    def minimize_window(self) -> Outcome:
        """Minimise the application: the bar and every page, not whichever one is in front.

        The bar is a window of its own, so minimising only the page would leave a strip floating
        over whatever the user minimised to — which reads as an application that did not minimise.
        """
        handles = self._every_window()
        if not handles:
            return Outcome(False, "There is no window to minimise.")
        for handle in handles:
            self.backend.minimize(handle)
        return Outcome(True, "Minimised.")

    def maximize_window(self) -> Outcome:
        """Maximise the page in front of the user, or give it back its size.

        The bar is left alone on purpose: it is a fixed strip, the desktop equivalent of the phone's
        toolbar, and maximising it would cover the page it exists to drive.
        """
        tab = self.active_tab()
        if tab is None or tab.handle is None:
            return Outcome(False, "There is no page to maximise.")
        if self.maximized:
            self.backend.restore(tab.handle)
            self.maximized = False
            return Outcome(True, "Restored.")
        self.backend.maximize(tab.handle)
        self.maximized = True
        return Outcome(True, "Maximised.")

    def close_window(self) -> Outcome:
        """The ✕: the same thing the Close button always did, now where a Windows user looks."""
        return self.shutdown()

    def close_tab(self, tab_id: int, reopen: bool = True) -> Outcome:
        index = next((i for i, tab in enumerate(self.tabs) if tab.tab_id == tab_id), -1)
        if index < 0:
            return Outcome(False, "That tab is not open.")
        previous_active = self.active
        tab = self.tabs.pop(index)
        self._tab_previews.pop(tab.tab_id, None)
        if self.split_tab_id == tab.tab_id:
            self.split_tab_id = None
        self._retire_empty_group(tab.group_id)
        if tab.handle is not None:
            self.backend.destroy(tab.handle)
        remaining = len(self.tabs)
        if not remaining and reopen:
            self._create_tab(self.start_url, self.environment_label, activate=True)
            remaining = len(self.tabs)
        if index != previous_active and previous_active >= 0 and self.tabs:
            self.active = min(previous_active - (1 if index < previous_active else 0), len(self.tabs) - 1)
        else:
            self.active = policy.next_active_index(index, remaining)
        if self.active >= 0:
            self.backend.focus(self.tabs[self.active].handle)
        self.arrange()
        self.persist()
        if remaining == 0:
            return Outcome(True, "The last tab closed.")
        return Outcome(True, f"Closed {tab.label}.")

    # --- geometry ---------------------------------------------------------------------
    def arrange(self) -> None:
        """Put the bar on top and the active tab underneath it; hide the rest.

        Hidden rather than closed, so a background tab keeps its page — and hidden is also how a
        tab stops being visible to a site that is playing video in it.
        """
        width, height = self.backend.screen()
        if self.control is not None:
            self.backend.move(self.control, layout.control_rect(width, height))
        content = layout.content_rect(width, height)
        active = self.active_tab()
        other = next((tab for tab in self.tabs if tab.tab_id == self.split_tab_id), None)
        if other is active or other is None or active is None:
            self.split_tab_id = None
            other = None
        self.backend.set_split(active.handle if other else None, other.handle if other else None)
        for index, tab in enumerate(self.tabs):
            if tab.handle is None:
                continue
            if index == self.active or tab is other:
                self.backend.move(tab.handle, content)
                self.backend.show(tab.handle)
            else:
                self.backend.hide(tab.handle)

    def split_with_tab(self, tab_id: int) -> dict:
        if not self.backend.supports_split():
            return {'ok': False, 'message': 'Split view requires the Windows WebView2 shell.'}
        if type(tab_id) is not int:
            return {'ok': False, 'message': 'Choose an open tab.'}
        active = self.active_tab()
        other = next((tab for tab in self.tabs if tab.tab_id == tab_id), None)
        if active is None or other is None or other is active:
            return {'ok': False, 'message': 'Choose a different open tab for split view.'}
        self.split_tab_id = other.tab_id
        self.arrange()
        return {'ok': True, 'message': 'Split view is on. Select a tab to control it in the address bar.'}

    def end_split(self) -> dict:
        self.split_tab_id = None
        self.arrange()
        return {'ok': True, 'message': 'Split view closed. Both tabs remain open.'}

    # --- the environments drop-down ----------------------------------------------------
    def panel(self, open_panel: bool) -> None:
        """Grow or shrink the bar's window to show the environments screen.

        The page underneath is left where it is: a drop-down covers, it does not squeeze, so the
        website's own layout does not jump while the user reads a list.
        """
        self.panel_open = bool(open_panel)
        if self.control is None:
            return
        width, height = self.backend.screen()
        self.backend.move(self.control, layout.control_rect(width, height, panel=self.panel_open))

    def delete_plan(self, name: str) -> dict:
        """What a delete would cost, without deleting anything.

        Asked separately from :meth:`delete_environment` so the confirmation can show the real
        price — the shared policy's ``action`` and ``warning`` — before the click, and so a
        refusal is read out instead of being discovered afterwards.
        """
        normalized = policy.normalize(name)
        plan = policy.delete_plan(normalized, self._open_tab_count(normalized))
        refusal = plan.refusal
        if refusal is None and normalized == self.environment_label:
            refusal = "Close this environment window before deleting it. Nothing was erased."
        elif refusal is None:
            probe = private_lock.EnvironmentLock(self.session.base_dir, normalized)
            if not probe.acquire():
                refusal = f"{normalized} is in use or could not be locked. Close its window first. Nothing was erased."
            else:
                probe.release()
        return {
            "name": normalized,
            "refusal": refusal,
            "tabsToClose": plan.tabs_to_close,
            "warning": plan.warning,
            "action": None if refusal else plan.action,
        }

    def _open_tab_count(self, normalized: str) -> int:
        folder = self._folder_for(normalized)
        return persistence.tab_count(folder) if folder else 0

    def _folder_for(self, normalized: str) -> Optional[str]:
        """The directory a named environment's data lives in, or ``None`` for Default."""
        if normalized == self.environment_label:
            return self.profile_folder
        if not policy.is_managed(normalized):
            return None
        return storage.environment_folder(self.session.base_dir, normalized)

    # --- persistence ------------------------------------------------------------------
    def persist(self) -> None:
        """Remember what is open — never for a private session.

        A Ghost window that writes its tab list into a directory that outlives it has left a
        record of the pages it visited, which is the mark a private session must not leave.
        """
        if self.session.ghost:
            return
        if self.session.external_link:
            return
        self.record.tabs = [
            persistence.StoredTab(url=tab.url, title=tab.title, group_id=tab.group_id) for tab in self.tabs
        ]
        self.record.groups = list(self.groups)
        self.record.active = max(self.active, 0)
        persistence.write(self.profile_folder, self.record)

    def on_window_closing(self) -> None:
        """Called while a window is still alive and about to go away.

        Only the things that must happen *before* the webview lets go of a window belong here.
        Erasing a private directory is not one of them: on Windows the webview's own child
        process still holds those files while the window exists, so the erase runs after the GUI
        loop has returned, in :meth:`shutdown`.
        """
        self.sync_from_backend()
        self.persist()

    def shutdown(self, destroy_windows: bool = True) -> Outcome:
        """Close the windows, and for a private session forget the directory.

        ``destroy_windows`` is False when the platform has already closed them, which is the
        usual case: a window the user closed does not need closing again, and asking a webview
        to destroy a window it has disposed of is how a clean exit turns into a traceback.
        """
        self.persist()
        if destroy_windows:
            for tab in self.tabs:
                if tab.handle is not None:
                    self.backend.destroy(tab.handle)
            if self.control is not None:
                self.backend.destroy(self.control)
        self.tabs = []
        self.active = -1
        self._tab_previews.clear()
        self._ask_history = []
        self._ask_identity = None
        if self._environment_lock:
            self._environment_lock.release()
            self._environment_lock = None
        if not self.session.ghost:
            return Outcome(True, "Closed.")
        erase = storage.forget_after_close(self.profile_folder)
        if self._ghost_lock:
            self._ghost_lock.release()
            self._ghost_lock = None
        if not erase.ok:
            # Said out loud rather than reported as a clean exit: the user was promised a session
            # that leaves nothing behind.
            return Outcome(False, erase.reason or "The private directory could not be erased.")
        return Outcome(True, "The private session was forgotten.")

    # --- environments -----------------------------------------------------------------
    def environments(self) -> list[str]:
        """The environments a chooser may offer, from disk and from the platform's answer."""
        known = storage.environment_folders(self.session.base_dir) if self.session.base_dir else []
        return policy.environments(known, self.capabilities.profile_folders)

    def choose_new_tab_environment(self, name: Optional[str]) -> Outcome:
        """Set — or with an empty name, take back — the standing "new tabs open here" choice."""
        refusal = self._settings_refusal()
        if refusal:
            return Outcome(False, refusal)
        if not name or not str(name).strip():
            self.settings.new_tabs = None
            return self._save_settings("New tabs open in the environment of the tab they came from.")
        problem = policy.name_problem(name, self.environments())
        if problem:
            return Outcome(False, problem)
        if not self.capabilities.profile_folders:
            return Outcome(False, self.capabilities.environment_reason() or "This webview cannot hold separate environments.")
        self.settings.new_tabs = policy.normalize(name)
        return self._save_settings(f"New tabs open in {self.settings.new_tabs}.")

    def choose_search_engine(self, name: Optional[str]) -> Outcome:
        """Set — or with an empty name, return to the default — the engine a search goes to."""
        refusal = self._settings_refusal()
        if refusal:
            return Outcome(False, refusal)
        engine, problem = settings_module.choose_engine(name)
        if problem:
            return Outcome(False, problem)
        self.settings.search_engine = engine
        saved = self._save_settings(f"Searches go to {self.search_engine}.")
        if saved.ok:
            self._refresh_start_pages()
        return saved

    def _settings_refusal(self) -> Optional[str]:
        """Why a private window changes no settings.

        The choice would outlive the session that made it, in a file outside the directory the
        session erases — which is a mark, and the one thing a private window promises not to
        leave. Reading the user's choices is fine and is what makes a private search go to the
        engine they picked; writing them back is not.
        """
        if self.session.ghost:
            return "A private window uses your settings but does not change them."
        return None

    def _save_settings(self, message: str) -> Outcome:
        stored = settings_module.write(self.session.base_dir, self.settings, private=self.session.ghost)
        if not stored:
            return Outcome(
                False,
                "Phormi could not write its settings file, so this choice will not survive "
                "closing the window.",
            )
        return Outcome(True, message)

    def open_environment(self, name: str) -> Outcome:
        if not self.capabilities.profile_folders and not policy.is_default(name):
            return Outcome(False, self.capabilities.environment_reason() or "This webview cannot hold separate environments.")
        return self._open_elsewhere(policy.normalize(name), self.start_url)

    def open_ghost(self, url: Optional[str] = None) -> Outcome:
        """Open a private window — or say why this system cannot have one."""
        if not self.capabilities.private_sessions:
            return Outcome(False, self.capabilities.private_reason() or "This webview cannot hold a private session.")
        # Give an immediate answer for the common case. The child still takes the actual lease,
        # since another process can start in the gap between this check and its launch.
        probe = private_lock.PrivateLock(self.session.base_dir)
        if not probe.acquire():
            return Outcome(False, "A private window is already using this storage, or it could not be locked. Nothing was erased.")
        probe.release()
        address, _ = normalize_address(url, self.search_engine)
        return self._open_elsewhere(policy.GHOST, address or self.start_url)

    def delete_environment(self, name: str) -> tuple[policy.DeletePlan, Outcome]:
        """What deleting an environment takes, and then taking it.

        The shared policy supplies the cost. A live environment cannot safely be closed by a
        different process; the user must close it first. The delete process acquires the same
        exclusive lease before removing stored data.
        """
        normalized = policy.normalize(name)
        folder = self._folder_for(normalized)
        open_tabs = persistence.tab_count(folder) if folder else 0
        plan = policy.delete_plan(normalized, open_tabs)
        if plan.refusal:
            return plan, Outcome(False, plan.refusal)
        if normalized == self.environment_label:
            return plan, Outcome(False, "Close this environment window before deleting it. Nothing was erased.")
        # Refuse a known live owner before starting a delete; the child takes the actual lock
        # again to close the race between this preflight and process creation.
        probe = private_lock.EnvironmentLock(self.session.base_dir, normalized)
        if not probe.acquire():
            return plan, Outcome(False, f"{normalized} is in use or could not be locked. Close its window first. Nothing was erased.")
        probe.release()
        command = session_module.command_line(self.session, environment=normalized) + [
            session_module.CLOSE_AND_DELETE_FLAG
        ]
        if not self.backend.spawn(command):
            return plan, Outcome(False, f"Phormi could not start the window that deletes {normalized}.")
        return plan, Outcome(
            True,
            f"Deletion of {normalized} was requested. The separate process will refuse if it is still in use.",
            spawned=command,
        )

    def _close_and_delete(self) -> Outcome:
        """What a process does when it was started only to delete its own profile.

        The shared plan is consulted again here rather than trusted from the command line: a flag
        is not a decision. Default and Ghost are undeletable in the policy, so they stay
        undeletable even when something spawns this process with the flag by hand — and the
        sentence that comes back is the same one the confirmation dialog would have shown.
        """
        folder = self.profile_folder
        closed = persistence.tab_count(folder)
        plan = policy.delete_plan(self.environment_label, closed)
        if plan.refusal:
            self.backend.quit()
            return Outcome(False, plan.refusal)
        erase = storage.forget(folder)
        if not erase.ok:
            return Outcome(False, storage.platform_failure(self.environment_label, erase.reason))
        self.backend.quit()
        return Outcome(
            True,
            f"{self.environment_label} closed {policy.count_label(closed)} and was deleted.",
        )

    # --- the chrome window's own API (called from its page over the js bridge) --------
    def sync_from_backend(self) -> None:
        """Take each page's own title and address from the webview.

        A page names itself after it loads, so the strip would otherwise keep showing the address
        it was opened with. Read on demand rather than pushed by events: pywebview's events fire
        on their own threads, and this way the tab list is only ever read from one place.
        """
        for tab in self.tabs:
            if tab.handle is None:
                continue
            if start_page_module.is_start_page(tab.url):
                # The local page has no web address. Once a link or home search navigates to a
                # real website, start tracking that page rather than leaving the tab on "New tab".
                url = self.backend.current_url(tab.handle)
                if not policy.incoming_url(url):
                    continue
                tab.url = url
                tab.title = ""
            title = self.backend.title_of(tab.handle)
            if title:
                tab.title = title
            url = self.backend.current_url(tab.handle)
            # about:blank and WebView2 internal/error URLs are not restorable websites. A
            # transient renderer state must not replace the last address the user can reopen.
            if policy.incoming_url(url):
                tab.url = url

    def mailbox_create(self, provider_id: str) -> dict:
        return self.mail_lab.create(provider_id)

    def mailbox_refresh(self) -> dict:
        return self.mail_lab.refresh()

    def mailbox_delete(self) -> dict:
        return self.mail_lab.delete()

    def mailbox_forget(self) -> dict:
        return self.mail_lab.forget()

    def copy_mailbox_address(self) -> dict:
        address = self.mail_lab.state()['address']
        if not address:
            return {'ok': False, 'message': 'Create a mailbox first.'}
        ok = self.backend.copy_text(address)
        return {'ok': ok, 'message': 'Mailbox address copied to the Windows clipboard.' if ok else 'The clipboard is unavailable.'}

    def open_account(self, provider_id: str, switch: bool, external: bool) -> dict:
        provider = accounts.provider(provider_id)
        if not provider or type(switch) is not bool or type(external) is not bool:
            return {'ok': False, 'message': 'Choose an account provider and action.'}
        url = provider['switch'] if switch else provider['login']
        if external:
            ok = self.backend.open_external_url(url)
            return {'ok': ok, 'message': 'Opened in your default browser; external sign-ins are separate from Phormi.' if ok else 'Could not open the external browser.'}
        try:
            outcome = self.open_tab(url, requested=self.environment_label)
        except Exception:  # noqa: BLE001 - native windows may fail to initialize
            return {'ok': False, 'message': 'Could not open the provider in Phormi.'}
        if not outcome.ok:
            return {'ok': False, 'message': outcome.message}
        recorded = self.accounts.touch(provider_id)
        return {'ok': True, 'message': 'Provider opened in this environment; opening it does not prove sign-in.' if recorded else 'Provider opened, but the recent list could not be saved.'}

    def forget_account(self, provider_id: str) -> dict:
        ok = self.accounts.forget(provider_id)
        return {'ok': ok, 'message': 'Provider removed from this list; website cookies were not changed.' if ok else 'The recent provider could not be removed.'}

    def capsule_export(self, note: str) -> dict:
        self.sync_from_backend()
        try:
            raw = capsules.capture([{'url': tab.url, 'title': tab.title} for tab in self.tabs], self.active, note)
        except capsules.CapsuleError as error:
            return {'ok': False, 'message': str(error)}
        return {'ok': True, 'message': 'Choose where to save the capsule file.', 'data': raw}

    def capsule_import(self, raw: str) -> dict:
        try:
            capsule = capsules.parse(raw)
        except capsules.CapsuleError as error:
            return {'ok': False, 'message': str(error)}
        pages = capsule['tabs']
        if len(self.tabs) + len(pages) > capsules.MAX_TABS:
            return {'ok': False, 'message': 'Close some tabs first. A window can import up to 50 tabs in total.'}
        opened = []
        for item in pages:
            before = len(self.tabs)
            try:
                outcome = self.open_tab(item['url'], requested=self.environment_label)
            except Exception:  # noqa: BLE001 - window creation can fail partway through an import
                return {'ok': False, 'message': f'Opened {len(opened)} of {len(pages)} tabs before a window failed. Existing tabs were kept.'}
            if not outcome.ok or len(self.tabs) != before + 1:
                return {'ok': False, 'message': f'Opened {len(opened)} of {len(pages)} tabs. Existing tabs were kept.'}
            opened.append(self.tabs[-1].tab_id)
        self.activate(opened[capsule['activeIndex']])
        self.persist()
        return {'ok': True, 'message': f'Opened {len(opened)} capsule tabs in this environment. Existing tabs were kept.'}

    def _library_change(self, action, *args) -> dict:
        try:
            message = action(*args)
        except library.LibraryError as error:
            return {"ok": False, "message": str(error)}
        return {"ok": True, "message": message}

    def clear_site_data(self, confirmed: bool) -> dict:
        if confirmed is not True:
            return {'ok': False, 'message': 'Site-data clearing was not confirmed.'}
        tab = self.active_tab()
        if tab is None or tab.handle is None:
            return {'ok': False, 'message': 'Open a page before clearing site data.'}
        return self.backend.clear_site_data(tab.handle)

    def set_website_scripts(self, enabled: bool) -> dict:
        if type(enabled) is not bool:
            return {'ok': False, 'message': 'Choose whether website scripts are enabled.'}
        if not self.backend.script_control_available():
            return {'ok': False, 'message': 'Website script control requires Windows WebView2.'}
        if self.script_policy.error:
            return {'ok': False, 'message': self.script_policy.error}
        old = self.script_policy.enabled
        if not self.backend.set_website_script_enabled(enabled):
            return {'ok': False, 'message': 'The script setting could not be applied to every tab. Check open tabs and retry.'}
        if not self.script_policy.save(enabled):
            restored = self.backend.set_website_script_enabled(old)
            return {'ok': False, 'message': ('The setting could not be saved and was restored.' if restored else
                    'The setting could not be saved or fully restored. Close and reopen this window.')}
        return {'ok': True, 'message': 'Setting saved. Reload each tab for the change to take effect.'}

    def reminder_create(self, text: str, due: float) -> dict:
        try:
            return {'ok': True, 'message': self.reminders.create(text, due)}
        except reminders.ReminderError as error:
            return {'ok': False, 'message': str(error)}

    def reminder_remove(self, item_id: str) -> dict:
        try:
            return {'ok': True, 'message': self.reminders.remove(item_id)}
        except reminders.ReminderError as error:
            return {'ok': False, 'message': str(error)}

    def collection_create(self, name: str) -> dict:
        return self._library_change(self.library.create, name)

    def collection_delete(self, group_id: str) -> dict:
        return self._library_change(self.library.delete_collection, group_id)

    def collection_add_page(self, group_id: str) -> dict:
        self.sync_from_backend()
        tab = self.active_tab()
        if not tab or not policy.incoming_url(tab.url):
            return {"ok": False, "message": "Open a web page to add it to a collection."}
        return self._library_change(self.library.add_page, group_id, tab.title or tab.url, tab.url)

    def collection_remove_page(self, group_id: str, page_id: str) -> dict:
        return self._library_change(self.library.remove_page, group_id, page_id)

    def collection_open_page(self, group_id: str, page_id: str) -> dict:
        page = self.library.page(group_id, page_id)
        if not page:
            return {"ok": False, "message": "That saved page no longer exists."}
        return self._as_dict(self.open_tab(page['url']))

    def save_position(self, name: str) -> dict:
        self.sync_from_backend()
        tab = self.active_tab()
        if not tab or not policy.incoming_url(tab.url):
            return {"ok": False, "message": "Open a web page before saving a position."}
        position = self.backend.page_tool(tab.handle, 'position')
        if not isinstance(position, dict) or position.get('url') != tab.url:
            return {"ok": False, "message": "The page position is unavailable or the page changed."}
        return self._library_change(self.library.add_anchor, name, tab.url, position.get('x'), position.get('y'))

    def remove_position(self, anchor_id: str) -> dict:
        return self._library_change(self.library.remove_anchor, anchor_id)

    def open_position_page(self, anchor_id: str) -> dict:
        anchor = self.library.anchor(anchor_id)
        if not anchor:
            return {"ok": False, "message": "That saved position no longer exists."}
        return self._as_dict(self.open_tab(anchor['url']))

    def jump_position(self, anchor_id: str) -> dict:
        anchor = self.library.anchor(anchor_id)
        self.sync_from_backend()
        tab = self.active_tab()
        if not anchor:
            return {"ok": False, "message": "That saved position no longer exists."}
        if not tab or tab.url != anchor['url']:
            return {"ok": False, "message": "Open the saved page first, then choose Jump to position."}
        ok = self.backend.page_tool(tab.handle, 'scroll_position', anchor['url'], anchor['x'], anchor['y']) is True
        return {"ok": ok, "message": "Scrolled to saved position. Page layout may have changed." if ok else "The page changed or could not be scrolled."}

    def page_outline(self) -> dict:
        self.sync_from_backend()
        tab = self.active_tab()
        if not tab or not policy.incoming_url(tab.url):
            return {"ok": False, "message": "Open a web page to view its outline.", "headings": []}
        result = self.backend.page_tool(tab.handle, 'outline')
        if not isinstance(result, dict) or result.get('url') != tab.url or not isinstance(result.get('headings'), list):
            return {"ok": False, "message": "The page outline is unavailable or the page changed.", "headings": []}
        headings = []
        for item in result['headings'][:150]:
            if (isinstance(item, dict) and type(item.get('index')) is int and 0 <= item['index'] < 150
                    and type(item.get('level')) is int and 1 <= item['level'] <= 6
                    and isinstance(item.get('title'), str) and item['title'].strip()):
                headings.append({'index': item['index'], 'level': item['level'], 'title': item['title'][:200]})
        return {"ok": True, "message": "Page outline loaded." if headings else "No headings found on this page.",
                "url": tab.url, "headings": headings}

    def jump_heading(self, url: str, index: int) -> dict:
        self.sync_from_backend()
        tab = self.active_tab()
        if not tab or not isinstance(url, str) or tab.url != url or type(index) is not int or not 0 <= index < 150:
            return {"ok": False, "message": "The page changed; refresh its outline."}
        ok = self.backend.page_tool(tab.handle, 'scroll_heading', url, index) is True
        return {"ok": ok, "message": "Moved to heading." if ok else "The heading is unavailable; refresh the outline."}

    def vpn_profiles(self) -> dict:
        from .windows_vpn import WindowsVpn
        result = WindowsVpn().profiles()
        return {"ok": result.ok, "message": result.message, "profiles": [
            {"name": p.name, "server": p.server, "type": p.vpn_type,
             "status": p.status, "shared": p.shared} for p in result.profiles]}

    def vpn_directory(self) -> dict:
        from .vpn_directory import fetch_directory
        return fetch_directory()

    def default_browser_settings(self) -> dict:
        from .default_browser import open_settings
        return open_settings()

    def vpn_settings(self) -> dict:
        from .windows_vpn import WindowsVpn
        result = WindowsVpn().open_settings()
        return {"ok": result.ok, "message": result.message}

    def vpn_request(self, name: str, shared: bool, connect: bool) -> dict:
        from .windows_vpn import WindowsVpn
        result = WindowsVpn().request(name, shared, connect)
        return {"ok": result.ok, "message": result.message}

    def state(self) -> dict:
        """Everything the chrome bar draws, as plain data."""
        self.sync_from_backend()
        active = self.active_tab()
        current_url = active.url if active and policy.incoming_url(active.url) else None
        if self.history and current_url and current_url != self._last_history_url:
            self.history.record(current_url)
        self._last_history_url = current_url
        return {
            "nativeFrame": __import__('sys').platform == 'win32',
            "history": self.history.list() if self.history else [],
            "downloads": self.downloads.list(),
            "library": self.library.list(),
            "reminders": self.reminders.list(),
            "scriptControlAvailable": self.backend.script_control_available(),
            "websiteScripts": self.script_policy.enabled,
            "scriptPolicyError": self.script_policy.error,
            "accountProviders": [{'id': p['id'], 'name': p['name']} for p in accounts.PROVIDERS],
            "recentAccounts": self.accounts.list(),
            "mailbox": self.mail_lab.state(),
            "environment": self.environment_label,
            "badge": policy.BADGE_GLYPH,
            "ghost": self.session.ghost,
            "webview": self.capabilities.webview_name,
            "renderer": self.capabilities.renderer,
            "profileFolder": self.profile_folder,
            "canHaveEnvironments": self.capabilities.profile_folders,
            "canHaveGhost": self.capabilities.private_sessions,
            "environmentReason": self.capabilities.environment_reason(),
            "ghostReason": self.capabilities.private_reason(),
            "environments": self.environments(),
            "newTabs": self.standing_choice,
            "searchEngine": self.search_engine,
            "theme": self.settings.theme,
            "searchEngines": policy.offered_names(),
            "onlineSuggestions": self.settings.online_suggestions and not self.session.ghost,
            "translationLanguages": list(translation.LANGUAGES),
            "siteHost": site_mode.host(active.url) if active else None,
            "siteMode": self.site_mode_for_url(active.url) if active else "desktop",
            "panelOpen": self.panel_open,
            "maximized": self.maximized,
            "quickAccess": list(self.settings.quick_access),
            "notices": list(self.notices),
            "active": self.active_tab().tab_id if self.active_tab() else None,
            "splitAvailable": self.backend.supports_split(),
            "splitTab": self.split_tab_id,
            "groups": [dict(id=g.id, name=g.name, color=g.color, note=g.note, collapsed=g.collapsed,
                            count=sum(tab.group_id == g.id for tab in self.tabs)) for g in self.groups],
            "tabs": [
                {
                    "id": tab.tab_id,
                    "label": tab.label,
                    "url": tab.url,
                    "environment": tab.environment,
                    "groupId": tab.group_id,
                    "active": index == self.active,
                    "startPage": start_page_module.is_start_page(tab.url),
                }
                for index, tab in enumerate(self.tabs)
            ],
        }

    def _capture_active_preview(self) -> None:
        tab = self.active_tab()
        if not tab or tab.handle is None:
            return
        preview = self.backend.capture_preview(tab.handle)
        if preview and preview.startswith("data:image/jpeg;base64,") and len(preview) <= 700_000:
            self._tab_previews.pop(tab.tab_id, None)
            self._tab_previews[tab.tab_id] = preview
            while len(self._tab_previews) > 24:
                self._tab_previews.pop(next(iter(self._tab_previews)))

    def tab_overview(self) -> dict:
        """Return in-memory thumbnails for tabs that have been visible in this session."""
        self._capture_active_preview()
        live = {tab.tab_id for tab in self.tabs}
        return {str(tab_id): image for tab_id, image in self._tab_previews.items() if tab_id in live}

    # --- tab groups (profile-local; never persisted in a private session) ---------------
    def _group(self, group_id: str) -> Optional[tab_groups.Group]:
        return next((group for group in self.groups if group.id == group_id), None)

    def _retire_empty_group(self, group_id: Optional[str]) -> None:
        if group_id and not any(tab.group_id == group_id for tab in self.tabs):
            self.groups = [group for group in self.groups if group.id != group_id]

    def create_group(self, name: str) -> dict:
        if self.session.ghost:
            return self._as_dict(Outcome(False, "Private tabs cannot be added to saved groups."))
        name = str(name or "")
        problem = tab_groups.name_problem(name, self.groups)
        if problem:
            return self._as_dict(Outcome(False, problem))
        group = tab_groups.new_group(name, len(self.groups))
        self.groups.append(group)
        self.persist()
        return self._as_dict(Outcome(True, f"Created {group.name}."))

    def edit_group(self, group_id: str, name: str, note: str, color: int) -> dict:
        group = self._group(group_id)
        if self.session.ghost or not group:
            return self._as_dict(Outcome(False, "That group is not available."))
        name, note = str(name or ""), str(note or "").strip()
        problem = tab_groups.name_problem(name, self.groups, exclude=group.id)
        if problem:
            return self._as_dict(Outcome(False, problem))
        if len(note) > tab_groups.MAX_NOTE_LENGTH:
            return self._as_dict(Outcome(False, f"Notes must be {tab_groups.MAX_NOTE_LENGTH} characters or fewer."))
        if type(color) is not int or not 0 <= color < tab_groups.COLOR_COUNT:
            return self._as_dict(Outcome(False, "Choose one of the six group colours."))
        group.name, group.note, group.color = name.strip(), note, color
        self.persist()
        return self._as_dict(Outcome(True, f"Updated {group.name}."))

    def assign_group(self, tab_id: int, group_id: Optional[str]) -> dict:
        if self.session.ghost:
            return self._as_dict(Outcome(False, "Private tabs cannot be added to saved groups."))
        tab = next((tab for tab in self.tabs if tab.tab_id == tab_id), None)
        group = self._group(group_id) if group_id else None
        if not tab or (group_id and not group):
            return self._as_dict(Outcome(False, "That tab or group is no longer available."))
        previous = tab.group_id
        tab.group_id = group.id if group else None
        if previous != tab.group_id:
            self._retire_empty_group(previous)
        self.persist()
        return self._as_dict(Outcome(True, f"Added to {group.name}." if group else "Removed from its group."))

    def group_action(self, group_id: str, action: str) -> dict:
        group = self._group(group_id)
        if self.session.ghost or not group:
            return self._as_dict(Outcome(False, "That group is not available."))
        if action == "delete":
            for tab in self.tabs:
                if tab.group_id == group.id:
                    tab.group_id = None
            self.groups.remove(group)
            message = f"Deleted {group.name}; its tabs remain open."
        elif action == "close":
            ids = [tab.tab_id for tab in self.tabs if tab.group_id == group.id]
            for tab_id in ids:
                self.close_tab(tab_id, reopen=False)
            if group in self.groups:
                self.groups.remove(group)
            if not self.tabs:
                self._create_tab(self.start_url, self.environment_label, activate=True)
                self.arrange()
            message = f"Closed {len(ids)} tabs in {group.name}."
        elif action in ("up", "down"):
            index = self.groups.index(group)
            target = max(0, min(len(self.groups) - 1, index + (-1 if action == "up" else 1)))
            self.groups.insert(target, self.groups.pop(index))
            message = f"Moved {group.name}."
        elif action == "collapse":
            group.collapsed = not group.collapsed
            message = f"{'Collapsed' if group.collapsed else 'Expanded'} {group.name}."
        else:
            return self._as_dict(Outcome(False, "Unknown group action."))
        self.persist()
        return self._as_dict(Outcome(True, message))

    # Aliases the chrome page calls, named the way a button reads.
    def new_tab(self, url: Optional[str] = None) -> dict:
        return self._as_dict(self.open_tab(url=url))

    def select_tab(self, tab_id: int) -> dict:
        return self._as_dict(self.activate(int(tab_id)))

    def close_selected_tab(self, tab_id: int) -> dict:
        return self._as_dict(self.close_tab(int(tab_id)))

    def go(self, tab_id: int, url: str) -> dict:
        return self._as_dict(self.navigate(int(tab_id), url))

    def ghost_window(self, url: Optional[str] = None) -> dict:
        return self._as_dict(self.open_ghost(url))

    def environment_window(self, name: str) -> dict:
        return self._as_dict(self.open_environment(name))

    def standing_environment(self, name: Optional[str]) -> dict:
        return self._as_dict(self.choose_new_tab_environment(name))

    def search_engine_choice(self, name: Optional[str]) -> dict:
        return self._as_dict(self.choose_search_engine(name))

    def delete_selected_environment(self, name: str) -> dict:
        plan, outcome = self.delete_environment(name)
        payload = self._as_dict(outcome)
        payload["plan"] = {
            "refusal": plan.refusal,
            "tabsToClose": plan.tabs_to_close,
            "warning": plan.warning,
            "action": plan.action,
        }
        return payload

    def site_mode_for_url(self, url: str) -> str:
        return site_mode.resolve(url, self.settings.site_modes)

    def choose_site_mode(self, mode: str) -> dict:
        refusal = self._settings_refusal()
        if refusal:
            return self._as_dict(Outcome(False, refusal))
        if mode not in ("desktop", "mobile"):
            return self._as_dict(Outcome(False, "Choose desktop or mobile site."))
        if self.capabilities.renderer != "edgechromium":
            return self._as_dict(Outcome(False, "Per-site request mode is available only with WebView2."))
        self.sync_from_backend()
        tab = self.active_tab()
        host = site_mode.host(tab.url) if tab else None
        if not host:
            return self._as_dict(Outcome(False, "Open a website to choose its request mode."))
        self.settings.site_modes[host] = mode
        saved = self._save_settings(f"Requesting the {mode} site for {host}.")
        if saved.ok:
            for item in self.tabs:
                if site_mode.host(item.url) == host:
                    self.backend.navigation(item.handle, "reload")
        return self._as_dict(saved)

    def download_state(self) -> list[dict]:
        return self.downloads.list()

    def preview_download(self, item_id: str) -> dict:
        item = self.downloads.get(item_id)
        if not item or item['state'] != 'completed':
            return {'ok': False, 'message': 'Only completed downloads can be previewed.'}
        return file_preview.preview(item['path'])

    def preview_archive_entry(self, item_id: str, index: int, name: str) -> dict:
        item = self.downloads.get(item_id)
        if not item or item['state'] != 'completed':
            return {'ok': False, 'message': 'Only completed downloads can be previewed.'}
        return file_preview.archive_entry(item['path'], index, name)

    def download_action(self, item_id: str, action: str) -> dict:
        item = self.downloads.get(item_id)
        if not item:
            return self._as_dict(Outcome(False, "That download is no longer in the list."))
        if action == "remove":
            ok = self.downloads.remove(item_id)
            return self._as_dict(Outcome(ok, "Download removed from the list; its file was not deleted." if ok
                                         else "An active download cannot be removed, or the list could not be saved."))
        if action in ("pause", "resume", "cancel"):
            valid = ((action == "pause" and item['state'] == 'in_progress')
                     or (action == "resume" and item['state'] == 'paused')
                     or (action == "cancel" and item['state'] in ('in_progress', 'paused')))
            ok = valid and self.backend.control_download(item_id, action)
            return self._as_dict(Outcome(ok, f"{action.capitalize()} requested." if ok
                                         else f"That download cannot {action} right now."))
        if action in ("open", "folder"):
            if action == "open" and item['state'] != 'completed':
                return self._as_dict(Outcome(False, "The file has not finished downloading."))
            ok = self.backend.open_download(item['path'], show_folder=action == "folder")
            return self._as_dict(Outcome(ok, "Opened." if ok else "The file or folder could not be opened."))
        return self._as_dict(Outcome(False, "Unknown download action."))

    def ask_question(self, endpoint: str, key: str, model: str, question: str, include_page: bool) -> dict:
        problem = ask.validate(endpoint, key, model, question)
        if problem:
            return {"ok": False, "message": problem}
        if type(include_page) is not bool:
            return {"ok": False, "message": "Choose whether to include the current page."}
        if not self._ask_lock.acquire(blocking=False):
            return {"ok": False, "message": "Wait for the current request to finish."}
        try:
            identity = (endpoint.strip(), model.strip(), key.strip())
            if identity != self._ask_identity:
                self._ask_history = []
                self._ask_identity = identity
            context = ""
            if include_page:
                self.sync_from_backend()
                tab = self.active_tab()
                if not tab or not policy.incoming_url(tab.url):
                    return {"ok": False, "message": "Open a web page before including page text."}
                text = self.backend.page_text(tab.handle)
                if text is None:
                    return {"ok": False, "message": "The current page text could not be read."}
                context = text[:ask.MAX_PAGE]
            try:
                answer = ask.request_reply(endpoint, key, model, question, list(self._ask_history), context)
            except ask.AskError as error:
                return {"ok": False, "message": str(error)}
            self._ask_history.extend([{"role": "user", "content": question.strip()},
                                      {"role": "assistant", "content": answer}])
            self._ask_history = self._ask_history[-ask.MAX_HISTORY:]
            return {"ok": True, "message": "Reply received.", "answer": answer}
        finally:
            self._ask_lock.release()

    def reset_ask(self) -> dict:
        if not self._ask_lock.acquire(blocking=False):
            return {"ok": False, "message": "Wait for the current request to finish."}
        try:
            self._ask_history = []
            self._ask_identity = None
            return {"ok": True, "message": "Conversation cleared from memory."}
        finally:
            self._ask_lock.release()

    def latest_news(self) -> dict:
        # Fetch only after the user requests news; no browser history or page content is sent.
        self._news_cache = news.fetch_all(self.settings.news_preferences)
        return {"items": self._news_cache, "ok": bool(self._news_cache),
                "message": "News loaded." if self._news_cache else "News could not be loaded. Check your connection and try again."}

    def cached_news(self) -> dict:
        return {"items": news.rank(self._news_cache, self.settings.news_preferences)}

    def like_news_category(self, category: str) -> dict:
        if self.session.ghost:
            return self._as_dict(Outcome(False, "Private windows do not save news preferences."))
        if category not in news.CATEGORIES:
            return self._as_dict(Outcome(False, "That news category is unavailable."))
        self.settings.news_preferences[category] = min(10000, self.settings.news_preferences.get(category, 0) + 1)
        return self._as_dict(self._save_settings(f"More {category} stories will be ranked higher."))

    def choose_theme(self, theme: str) -> dict:
        refusal = self._settings_refusal()
        if refusal:
            return self._as_dict(Outcome(False, refusal))
        if theme not in ('system', 'light', 'dark'):
            return self._as_dict(Outcome(False, 'Choose system, light or dark appearance.'))
        previous = self.settings.theme
        self.settings.theme = theme
        saved = self._save_settings('Appearance updated.')
        if saved.ok:
            self._refresh_start_pages()
        else:
            self.settings.theme = previous
        return self._as_dict(saved)

    def set_online_suggestions(self, enabled: bool) -> dict:
        refusal = self._settings_refusal()
        if refusal:
            return self._as_dict(Outcome(False, refusal))
        if type(enabled) is not bool:
            return self._as_dict(Outcome(False, "Choose whether online suggestions are enabled."))
        self.settings.online_suggestions = enabled
        return self._as_dict(self._save_settings(
            "Online suggestions enabled: typed searches may be sent to your search provider."
            if enabled else "Online suggestions turned off."))

    def online_suggestions(self, query: str) -> dict:
        provider = self.search_engine
        if self.session.ghost or not self.settings.online_suggestions or not isinstance(query, str):
            return {"query": "", "provider": provider, "items": []}
        items = suggestions.fetch(provider, query)
        if not self.settings.online_suggestions or self.search_engine != provider:
            items = []
        return {"query": query, "provider": provider, "items": items}

    def clear_history(self) -> dict:
        if self.history is None:
            return self._as_dict(Outcome(False, "Private windows do not keep browsing history."))
        if not self.history.clear():
            return self._as_dict(Outcome(False, "Phormi could not clear the history file."))
        return self._as_dict(Outcome(True, "Browsing history cleared."))

    def find_in_page(self, text: str) -> dict:
        tab = self.active_tab()
        if not tab or not text:
            return self._as_dict(Outcome(False, "Enter text to find."))
        found = self.backend.find_text(tab.handle, str(text))
        if found is None:
            return self._as_dict(Outcome(False, "Find in page is unavailable in this webview."))
        return self._as_dict(Outcome(found, "Match found." if found else "No match found."))

    def translate_page(self, language: str, confirmed: bool) -> dict:
        if confirmed is not True:
            return self._as_dict(Outcome(False, "Translation was not confirmed; no address was shared."))
        self.sync_from_backend()
        tab = self.active_tab()
        target = translation.translate_url(tab.url, language) if tab else None
        if not target:
            return self._as_dict(Outcome(False, "Choose a language and open a public web page first."))
        return self._as_dict(self.open_tab(target, opener=tab.environment, opener_id=tab.tab_id))

    def toggle_reader(self) -> dict:
        self.sync_from_backend()
        tab = self.active_tab()
        if not tab or not policy.incoming_url(tab.url):
            return self._as_dict(Outcome(False, "Open a web page to use reader view."))
        result = self.backend.toggle_reader(tab.handle)
        messages = {
            "opened": (True, "Reader view opened. The page remains loaded behind it."),
            "closed": (True, "Reader view closed."),
            "empty": (False, "This page did not provide readable text."),
        }
        ok, message = messages.get(result, (False, "Reader view is unavailable for this page."))
        return self._as_dict(Outcome(ok, message))

    def print_page(self) -> dict:
        self.sync_from_backend()
        tab = self.active_tab()
        if not tab or not policy.incoming_url(tab.url):
            return {"ok": False, "message": "Open a web page to print."}
        ok = self.backend.page_tool(tab.handle, 'print', tab.url) is True
        return {"ok": ok, "message": "Print requested; choose a printer or PDF in the print dialog." if ok else "The page changed or printing is unavailable."}

    def copy_page_link(self) -> dict:
        self.sync_from_backend()
        tab = self.active_tab()
        if not tab or not policy.incoming_url(tab.url):
            return {"ok": False, "message": "Open a web page before copying its link."}
        ok = self.backend.copy_text(tab.url)
        return {"ok": ok, "message": "Page address copied to the Windows clipboard." if ok else "The clipboard is unavailable."}

    def keyboard_shortcut(self, action: str) -> None:
        """Dispatch fixed native keyboard actions; websites never receive this privileged API."""
        if action == 'address':
            self.backend.focus_chrome('address')
        elif action == 'find':
            self.backend.focus_chrome('find')
        elif action == 'new':
            self.new_tab()
        elif action == 'ghost':
            self.ghost_window()
        elif action == 'close':
            tab = self.active_tab()
            if tab:
                self.close_tab(tab.tab_id)
        elif action in ('reload', 'back', 'forward'):
            self.page_navigation(action)
        elif action in ('next', 'previous') and self.tabs:
            delta = 1 if action == 'next' else -1
            self.activate(self.tabs[(self.active + delta) % len(self.tabs)].tab_id)

    def page_navigation(self, action: str) -> dict:
        """Navigate the active page's own history, not the privileged toolbar."""
        tab = self.active_tab()
        if not tab or tab.handle is None or action not in ("back", "forward", "reload"):
            return self._as_dict(Outcome(False, "There is no page to navigate."))
        if not self.backend.navigation(tab.handle, action):
            return self._as_dict(Outcome(False, "That navigation is unavailable or the page is still loading."))
        return self._as_dict(Outcome(True, ""))

    def home_page(self) -> dict:
        return self._as_dict(self.home())

    def save_current_page(self) -> dict:
        return self._as_dict(self.save_quick_access())

    def window_minimize(self) -> dict:
        return self._as_dict(self.minimize_window())

    def window_maximize(self) -> dict:
        return self._as_dict(self.maximize_window())

    def quit_browser(self) -> dict:
        # The GUI loop must end before private storage is erased. __main__ calls shutdown
        # after webview.start returns; deleting it from this bridge callback is too early.
        self.on_window_closing()
        self.backend.quit()
        return self._as_dict(Outcome(True, "Closing."))

    @staticmethod
    def _as_dict(outcome: Outcome) -> dict:
        return {"ok": outcome.ok, "message": outcome.message, "spawned": outcome.spawned}
