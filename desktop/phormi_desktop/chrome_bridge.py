"""The complete, deliberately narrow API exposed to Phormi's trusted toolbar.

pywebview recursively inspects public attributes of its js_api object. Exposing Browser directly
would recursively walk native WinForms objects (and expose internals) once windows exist. The
private reference here is ignored by pywebview, so only explicit methods are exported.
"""
from __future__ import annotations

from typing import TYPE_CHECKING, Optional

if TYPE_CHECKING:
    from .browser import Browser


class ChromeBridge:
    def __init__(self, browser: Browser) -> None:
        self._browser = browser

    def clear_site_data(self, confirmed: bool): return self._browser.clear_site_data(confirmed)
    def set_website_scripts(self, enabled: bool): return self._browser.set_website_scripts(enabled)
    def reminder_create(self, text: str, due: float): return self._browser.reminder_create(text, due)
    def reminder_remove(self, item_id: str): return self._browser.reminder_remove(item_id)
    def mailbox_create(self, provider_id: str): return self._browser.mailbox_create(provider_id)
    def mailbox_refresh(self): return self._browser.mailbox_refresh()
    def mailbox_delete(self): return self._browser.mailbox_delete()
    def mailbox_forget(self): return self._browser.mailbox_forget()
    def copy_mailbox_address(self): return self._browser.copy_mailbox_address()
    def open_account(self, provider_id: str, switch: bool, external: bool): return self._browser.open_account(provider_id, switch, external)
    def forget_account(self, provider_id: str): return self._browser.forget_account(provider_id)
    def capsule_export(self, note: str): return self._browser.capsule_export(note)
    def capsule_import(self, raw: str): return self._browser.capsule_import(raw)
    def collection_create(self, name: str): return self._browser.collection_create(name)
    def collection_delete(self, group_id: str): return self._browser.collection_delete(group_id)
    def collection_add_page(self, group_id: str): return self._browser.collection_add_page(group_id)
    def collection_remove_page(self, group_id: str, page_id: str): return self._browser.collection_remove_page(group_id, page_id)
    def collection_open_page(self, group_id: str, page_id: str): return self._browser.collection_open_page(group_id, page_id)
    def save_position(self, name: str): return self._browser.save_position(name)
    def remove_position(self, anchor_id: str): return self._browser.remove_position(anchor_id)
    def open_position_page(self, anchor_id: str): return self._browser.open_position_page(anchor_id)
    def jump_position(self, anchor_id: str): return self._browser.jump_position(anchor_id)
    def page_outline(self): return self._browser.page_outline()
    def jump_heading(self, url: str, index: int): return self._browser.jump_heading(url, index)
    def vpn_profiles(self): return self._browser.vpn_profiles()
    def vpn_directory(self): return self._browser.vpn_directory()
    def vpn_settings(self): return self._browser.vpn_settings()
    def default_browser_settings(self): return self._browser.default_browser_settings()
    def vpn_request(self, name: str, shared: bool, connect: bool): return self._browser.vpn_request(name, shared, connect)
    def state(self): return self._browser.state()
    def tab_overview(self): return self._browser.tab_overview()
    def create_group(self, name: str): return self._browser.create_group(name)
    def edit_group(self, group_id: str, name: str, note: str, color: int): return self._browser.edit_group(group_id, name, note, color)
    def assign_group(self, tab_id: int, group_id: Optional[str]): return self._browser.assign_group(tab_id, group_id)
    def group_action(self, group_id: str, action: str): return self._browser.group_action(group_id, action)
    def panel(self, opened: bool): return self._browser.panel(opened)
    def delete_plan(self, name: str): return self._browser.delete_plan(name)
    def new_tab(self, url: Optional[str] = None): return self._browser.new_tab(url)
    def select_tab(self, tab_id: int): return self._browser.select_tab(tab_id)
    def split_with_tab(self, tab_id: int): return self._browser.split_with_tab(tab_id)
    def end_split(self): return self._browser.end_split()
    def close_selected_tab(self, tab_id: int): return self._browser.close_selected_tab(tab_id)
    def go(self, tab_id: int, url: str): return self._browser.go(tab_id, url)
    def ghost_window(self, url: Optional[str] = None): return self._browser.ghost_window(url)
    def environment_window(self, name: str): return self._browser.environment_window(name)
    def standing_environment(self, name: Optional[str]): return self._browser.standing_environment(name)
    def search_engine_choice(self, name: Optional[str]): return self._browser.search_engine_choice(name)
    def choose_site_mode(self, mode: str): return self._browser.choose_site_mode(mode)
    def preview_download(self, item_id: str): return self._browser.preview_download(item_id)
    def preview_archive_entry(self, item_id: str, index: int, name: str): return self._browser.preview_archive_entry(item_id, index, name)
    def download_state(self): return self._browser.download_state()
    def download_action(self, item_id: str, action: str): return self._browser.download_action(item_id, action)
    def ask_question(self, endpoint: str, key: str, model: str, question: str, include_page: bool):
        return self._browser.ask_question(endpoint, key, model, question, include_page)
    def reset_ask(self): return self._browser.reset_ask()
    def latest_news(self): return self._browser.latest_news()
    def cached_news(self): return self._browser.cached_news()
    def like_news_category(self, category: str): return self._browser.like_news_category(category)
    def choose_theme(self, theme: str): return self._browser.choose_theme(theme)
    def set_online_suggestions(self, enabled: bool): return self._browser.set_online_suggestions(enabled)
    def online_suggestions(self, query: str): return self._browser.online_suggestions(query)
    def delete_selected_environment(self, name: str): return self._browser.delete_selected_environment(name)
    def remove_saved_page(self, url: str): return self._browser.remove_saved_page(url)
    def clear_history(self): return self._browser.clear_history()
    def find_in_page(self, text: str): return self._browser.find_in_page(text)
    def toggle_reader(self): return self._browser.toggle_reader()
    def translate_page(self, language: str, confirmed: bool): return self._browser.translate_page(language, confirmed)
    def print_page(self): return self._browser.print_page()
    def copy_page_link(self): return self._browser.copy_page_link()
    def page_navigation(self, action: str): return self._browser.page_navigation(action)
    def home_page(self): return self._browser.home_page()
    def save_current_page(self): return self._browser.save_current_page()
    def window_minimize(self): return self._browser.window_minimize()
    def window_maximize(self): return self._browser.window_maximize()
    def quit_browser(self): return self._browser.quit_browser()
