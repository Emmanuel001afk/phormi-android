"""The chrome bar, drawn as a page in the same webview the websites are drawn in.

This is the part that makes the desktop build the same *kind* of app as the phone one. Phormi for
Android draws its tab strip, address field and environments screen as ordinary views around an
Android ``WebView``; the desktop build draws them as HTML around the operating system's webview.
Neither carries a browser engine: both ask the platform for one and then build a browser out of
what arrived.

The page talks to Python through pywebview's bridge — every ``window.pywebview.api.*`` call below
lands on a method of :class:`phormi_desktop.browser.Browser`, and every answer is the same
``{ok, message}`` shape the browser returns, so a refusal is shown exactly as it was worded.
Nothing here decides anything: the page renders :meth:`Browser.state` and reports what the user
did.

Two rules the markup follows deliberately:

* A button that cannot work is not drawn as a button. The Ghost and environment rows are replaced
  by the reason, in the platform's own words, rather than greyed out — a disabled control tells
  the user nothing about *why*, and "why" is the whole lesson of the Android Ghost pass.
* A destructive action shows its cost first. Deleting an environment prints the plan's
  ``warning`` and ``action`` before it asks for the click, because the sentence "Close 3 tabs and
  delete" is the difference between a decision and a surprise.

The whole bar is one self-contained string handed to ``webview.create_window(html=...)``: no
files on disk, no assets to fetch, nothing to go missing from a packaged ``.exe``. pywebview
still serves that string to the webview over its own localhost server — that is how the library
gives a window markup — but nothing of Phormi's is written anywhere for it.
"""

from __future__ import annotations

import json

#: Neutral Windows-style desktop palette shared by the toolbar and start page.
PALETTE = {
    "background": "#F3F3F3", "surface": "#FFFFFF", "surface_soft": "#F5F5F5",
    "text": "#1B1B1B", "secondary": "#616161", "accent": "#0067C0",
    "accent_soft": "#E6F2FC", "on_accent": "#FFFFFF", "coral": "#E8E8E8",
    "on_coral": "#1B1B1B", "border": "#D1D1D1", "disabled": "#A0A0A0",
    "danger": "#C42B1C", "warning": "#8A5700", "success": "#107C10",
}

DARK_PALETTE = {
    "background": "#202020", "surface": "#2B2B2B", "surface_soft": "#333333",
    "text": "#F4F4F4", "secondary": "#C1C1C1", "accent": "#60B5F9",
    "accent_soft": "#27465C", "on_accent": "#101010", "coral": "#4A4A4A",
    "on_coral": "#FFFFFF", "border": "#565656", "disabled": "#858585",
    "danger": "#FF998F", "warning": "#FFD07A", "success": "#8DDA8D",
}


def dark_theme_css() -> str:
    variables = '; '.join('--' + key.replace('_', '-') + ': ' + value for key, value in DARK_PALETTE.items())
    return ('body.theme-dark {' + variables + '; color-scheme: dark;}\n'
            '@media (prefers-color-scheme: dark) { body.theme-system {' + variables + '; color-scheme: dark;} }')


#: The name of the global the page reads its first paint from.
BOOTSTRAP_GLOBAL = "__PHORMI_BOOTSTRAP__"


def css_variables() -> dict[str, str]:
    """The palette as CSS custom properties."""
    return {f"--{key.replace('_', '-')}": value for key, value in PALETTE.items()}


def _palette_block() -> str:
    return ":root {\n" + "\n".join(f"  {name}: {value};" for name, value in css_variables().items()) + "\n}"


_CSS_BODY = """
* { box-sizing: border-box; }
html, body {
  margin: 0; padding: 0; background: var(--surface); color: var(--text);
  font: 14px/1.35 "Segoe UI", system-ui, -apple-system, "DejaVu Sans", sans-serif;
  overflow: hidden; user-select: none; -webkit-user-select: none;
}
#bar {
  display: flex; align-items: center; gap: 6px; height: 56px; padding: 0 8px; overflow-x: auto;
  background: var(--surface); border-bottom: 1px solid var(--border);
}
/* A private window has to be recognisable without being read: the same badge the phone uses. */
body.ghost #bar { background: var(--text); border-bottom-color: var(--text); }
body.ghost #bar > * { color: var(--on-accent); }
body.ghost button.ctl { background: #24346F; border-color: #3A4A8C; color: #FFFFFF; }
body.ghost #address { background: #24346F; border-color: #3A4A8C; color: var(--on-accent); }
#badge {
  display: flex; align-items: center; gap: 6px; padding: 6px 10px; border-radius: 10px;
  background: var(--surface-soft); border: 1px solid var(--border); font-weight: 700;
  white-space: nowrap;
}
body.ghost #badge { background: var(--coral); border-color: var(--coral); color: var(--on-coral); }
#tabs {
  display: flex; align-items: center; gap: 4px; overflow-x: auto; flex: 0 1 auto;
  max-width: 38%;
}
#tabs::-webkit-scrollbar { height: 4px; }
.tab {
  display: flex; align-items: center; gap: 6px; max-width: 190px; padding: 7px 6px 7px 10px;
  border: 1px solid var(--border); border-radius: 9px; background: var(--background);
  white-space: nowrap; cursor: pointer;
}
.tab span { overflow: hidden; text-overflow: ellipsis; }
.tab.active { background: var(--accent-soft); border-color: var(--accent); }
.tab.grouped { box-shadow: inset 0 0 0 2px var(--group-color); }
.group-heading { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.group-dot { width: 12px; height: 12px; border-radius: 50%; flex: none; }
.group-note { white-space: pre-wrap; }
.group-members { padding: 4px 0 0 20px; }
.group-members .row { margin-bottom: 4px; }
.tab-overview { display: grid; grid-template-columns: repeat(auto-fit, minmax(160px, 1fr)); gap: 8px; margin-bottom: 12px; }
.overview-card { border: 1px solid var(--border); border-radius: 10px; background: var(--background); padding: 6px; min-width: 0; }
.overview-card.active { border-color: var(--accent); background: var(--accent-soft); }
.overview-preview { width: 100%; aspect-ratio: 16 / 9; object-fit: cover; object-position: top;
  background: var(--surface); border: 1px solid var(--border); border-radius: 6px; }
.overview-placeholder { display: grid; place-items: center; color: var(--secondary); font-size: 12px; text-align: center; }
.overview-title { display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; margin: 5px 0; }
.overview-actions { display: flex; gap: 4px; flex-wrap: wrap; }
.overview-actions .ctl { padding: 0 8px; }
.overview-card select { width: 100%; margin-top: 4px; }
.tab button {
  border: 0; background: transparent; color: var(--secondary); font-size: 15px; line-height: 1;
  cursor: pointer; padding: 2px 4px; border-radius: 6px;
}
.tab button:hover { background: var(--coral); color: var(--on-coral); }
button.ctl {
  min-height: 36px; padding: 0 12px; border-radius: 9px; border: 1px solid var(--border);
  background: var(--background); color: var(--text); font-weight: 700; font-size: 13px;
  cursor: pointer; white-space: nowrap;
}
button.ctl:hover { background: var(--accent-soft); border-color: var(--accent); }
button.ctl.primary { background: var(--accent); border-color: var(--accent); color: var(--on-accent); }
button.ctl.primary:hover { background: #2A49C4; }
#address {
  flex: 1 1 auto; min-width: 120px; min-height: 36px; padding: 0 12px; border-radius: 9px;
  border: 1px solid var(--border); background: var(--background); color: var(--text); font-size: 14px;
  user-select: text; -webkit-user-select: text;
}
#address:focus { outline: 2px solid var(--accent); outline-offset: -1px; background: var(--surface); }
#message {
  padding: 6px 10px; font-size: 13px; color: var(--secondary); border-bottom: 1px solid var(--border);
  background: var(--surface-soft); min-height: 30px; overflow: hidden; text-overflow: ellipsis;
  white-space: nowrap;
}
#message:empty { display: none; }
#message.bad, #message.good { position: fixed; z-index: 20; top: 2px; right: 110px;
  max-width: 48%; border: 1px solid var(--border); border-radius: 7px; pointer-events: none; }
#message.bad { color: var(--danger); background: #FBE9E7; }
#message.good { color: var(--success); background: #E8F5EE; }
.ask-fields { display: grid; gap: 6px; margin: 8px 0; }
.ask-fields input, .ask-fields textarea { width: 100%; padding: 8px; border: 1px solid var(--border);
  border-radius: 8px; background: var(--background); color: var(--text); font: inherit; user-select: text; }
.ask-answer, .mail-message { white-space: pre-wrap; overflow-wrap: anywhere; user-select: text; }
.file-text { max-height: 360px; overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere;
  user-select: text; padding: 12px; border: 1px solid var(--border); background: var(--background); }
.file-media { max-width: 100%; max-height: 360px; display: block; margin-top: 12px; }
#suggestions { display: none; max-height: 380px; overflow-y: auto; padding: 8px; background: var(--surface); }
body.suggesting #suggestions { display: block; }
.suggestion { width: 100%; text-align: left; border: 0; border-radius: 7px; padding: 8px 10px;
  display: block; background: transparent; color: var(--text); cursor: pointer; }
.suggestion:hover, .suggestion.selected { background: var(--accent-soft); }
.suggestion small { display: block; color: var(--secondary); overflow-wrap: anywhere; }
#panel { display: none; height: 420px; overflow-y: auto; padding: 12px; background: var(--surface);
  border-bottom: 1px solid var(--border); }
body.panel-open #panel { display: block; }
h2 { margin: 0 0 4px; font-size: 15px; }
p.lede { margin: 0 0 12px; color: var(--secondary); font-size: 13px; }
.row {
  display: flex; align-items: flex-start; gap: 10px; padding: 10px 12px; margin-bottom: 8px;
  border: 1px solid var(--border); border-radius: 10px; background: var(--background);
}
.row.current { border-color: var(--accent); background: var(--accent-soft); }
.row .grow { flex: 1 1 auto; min-width: 0; }
.row strong { display: block; font-size: 14px; }
.row small { display: block; color: var(--secondary); font-size: 12px; margin-top: 2px;
  overflow-wrap: anywhere; }
.row .why { display: block; color: var(--warning); font-size: 12px; margin-top: 4px;
  overflow-wrap: anywhere; }
.row .acts { display: flex; flex-wrap: wrap; gap: 6px; justify-content: flex-end; }
select.ctl { min-height: 36px; padding: 0 8px; border-radius: 9px; border: 1px solid var(--border);
  background: var(--surface); color: var(--text); font-weight: 700; font-size: 13px; cursor: pointer; }
.facts { margin-top: 12px; padding: 10px 12px; border: 1px dashed var(--border); border-radius: 10px;
  color: var(--secondary); font-size: 12px; overflow-wrap: anywhere; }
.facts b { color: var(--text); }
.facts span { display: block; margin-top: 3px; }
.notice { color: var(--warning); font-size: 12px; margin-bottom: 8px; overflow-wrap: anywhere; }
body.theme-dark .tab { background: var(--surface-soft); }
@media (prefers-color-scheme: dark) { body.theme-system .tab { background: var(--surface-soft); } }
#window-controls { display: flex; align-items: center; gap: 2px; }
button.win {
  width: 34px; height: 30px; padding: 0; border: 0; border-radius: 7px; background: transparent;
  color: var(--secondary); font-size: 14px; line-height: 1; cursor: pointer;
}
button.win:hover { background: var(--surface-soft); color: var(--text); }
button.win#quit:hover { background: var(--danger); color: #FFFFFF; }
body.ghost button.win:hover { background: #24346F; color: var(--on-accent); }

/* Windows desktop chrome: the actual resize/title controls belong to the WinForms frame. */
#bar { display: block; height: 92px; padding: 0; overflow: hidden; background: var(--background); }
#tab-row, #navigation-row { display: flex; align-items: center; gap: 4px; padding: 4px 10px; }
#tab-row { height: 42px; border-bottom: 1px solid var(--border); }
#navigation-row { height: 50px; background: var(--surface); overflow-x: auto; }
#tabs { max-width: none; flex: 1 1 auto; align-self: stretch; align-items: end; }
.tab { min-width: 110px; max-width: 220px; border-radius: 5px 5px 0 0; background: #E9E9E9; }
.tab.active { background: var(--surface); border-color: var(--border); border-bottom-color: var(--surface); }
.tab.split { border-bottom: 2px solid var(--accent); }
#badge { padding: 4px 8px; border-radius: 4px; font-weight: 400; background: transparent; }
#reminders-due[hidden] { display: none; }
button.ctl, select.ctl { min-height: 32px; border-radius: 4px; font-weight: 400; }
#navigation-row button.ctl { padding: 0 9px; }
#address { min-height: 34px; border-radius: 4px; background: #F7F7F7; }
body.theme-dark #address { background: #383838; }
@media (prefers-color-scheme: dark) { body.theme-system #address { background: #383838; } }
body.native-frame #window-controls { display: none; }
#panel { box-shadow: 0 4px 10px #0002; height: min(420px, calc(100vh - 92px)); padding: 0; overflow: hidden; }
body.panel-open #panel { display: flex; }
.panel-nav { width: 164px; flex: none; display: flex; flex-direction: column; gap: 3px;
  padding: 12px 8px; overflow-y: auto; background: var(--background); border-right: 1px solid var(--border); }
.panel-nav-title { font-size: 12px; font-weight: 600; color: var(--secondary); padding: 0 8px 8px; }
.panel-nav button.ctl { text-align: left; border-color: transparent; background: transparent; }
.panel-nav button.ctl.active { background: var(--accent-soft); border-color: var(--border); color: var(--text); }
#panel-content { flex: 1; min-width: 0; overflow: auto; padding: 18px 22px 28px; }
.panel-section { max-width: 960px; }
.panel-section[hidden] { display: none; }
.panel-section h2 { margin: 18px 0 8px; font-size: 17px; font-weight: 600; }
.panel-section h2:first-child { margin-top: 0; }
.panel-section .ctl { margin: 2px; }
.panel-vpn { flex: 1; min-width: 0; overflow-y: auto; padding: 18px 22px; }
button.ctl:focus-visible, select.ctl:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
@media (max-width: 680px) {
  body.panel-open #panel { flex-direction: column; }
  .panel-nav { width: 100%; flex-direction: row; overflow-x: auto; overflow-y: hidden; padding: 6px;
    border-right: 0; border-bottom: 1px solid var(--border); }
  .panel-nav-title { display: none; }
  .panel-nav button.ctl { flex: none; }
  #panel-content { padding: 14px; }
}
@media (max-width: 850px) { #navigation-row #find, #navigation-row #ghost { display: none !important; } }
@media (max-width: 650px) { #navigation-row #go { display: none; } }

.outline-heading { display: block; max-width: 100%; overflow: hidden; text-overflow: ellipsis; margin: 3px 0; text-align: left; }
.collection-item { display: flex; align-items: center; gap: 5px; padding: 5px 0; }
.collection-item .grow { overflow-wrap: anywhere; }
body.ghost #bar { background: #252A38; }
body.ghost #tab-row { background: #252A38; }
body.ghost #navigation-row { background: #343B4D; }
body.ghost #badge { color: #FFF; background: transparent; }
body.ghost #address { background: #454D60; border-color: #68718A; color: #FFF; }
"""

_JS = r"""
'use strict';
var state = { tabs: [], environments: [], notices: [], environment: 'Default' };
var panelOpen = false;
var suggestionOpen = false;
var suggestionToken = 0;
var suggestionTimer = null;
var suggestionRows = [];
var suggestionIndex = -1;
var resizePromise = Promise.resolve();
var messageTimer = null;
var newsItems = null;
var newsLoading = false;
var newsError = '';
var askForm = {endpoint: '', model: '', key: '', question: '', includePage: false};
var askMessages = [];
var askBusy = false;
var askIdentity = '';
var tabPreviews = {};
var overviewFilter = 'all';
var panelSection = 'tabs';
var mailBusy = false;
var mailMessages = [];
var downloadPreview = null;
var downloadPreviewId = null;
var previewBusy = false;
var reminderForm = {text: '', due: ''};
var siteDataBusy = false;
var siteDataResult = null;
var outlineResult = null;
var outlineLoading = false;
var vpnView = false;
var vpnResult = null;
var vpnBusy = false;
var vpnDirectory = null;
var vpnDirectoryBusy = false;

function resizePanel(opened) {
  if (!api()) { return; }
  resizePromise = resizePromise.catch(function () {}).then(function () { return api().panel(opened); });
}

function api() { return window.pywebview && window.pywebview.api; }
function el(id) { return document.getElementById(id); }
function clear(node) { while (node.firstChild) { node.removeChild(node.firstChild); } }
function text(tag, value, className) {
  var node = document.createElement(tag);
  node.textContent = value === undefined || value === null ? '' : String(value);
  if (className) { node.className = className; }
  return node;
}

function say(message, ok) {
  var node = el('message');
  node.textContent = message || '';
  node.className = message ? (ok ? 'good' : 'bad') : '';
  if (messageTimer) { clearTimeout(messageTimer); }
  if (message) { messageTimer = setTimeout(function () { node.textContent = ''; node.className = ''; }, 5000); }
}

function button(label, onClick) {
  var node = document.createElement('button');
  node.className = 'ctl';
  node.textContent = label;
  node.addEventListener('click', onClick);
  return node;
}

function call(method) {
  var args = Array.prototype.slice.call(arguments, 1);
  if (!api()) { say('The browser bridge is not ready yet.', false); return Promise.resolve(null); }
  return api()[method].apply(api(), args).then(function (result) {
    if (result && typeof result === 'object' && 'ok' in result) { say(result.message, result.ok); }
    return refresh().then(function () { return result; });
  }).catch(function (error) {
    say('Phormi could not do that: ' + error, false);
    return null;
  });
}

var groupColors = ['#3659e3', '#ce6054', '#198666', '#a864c1', '#c18a18', '#248aa2'];
function groupById(id) {
  return (state.groups || []).find(function (group) { return group.id === id; });
}
function renderTabs() {
  var strip = el('tabs');
  clear(strip);
  (state.tabs || []).forEach(function (tab) {
    var node = document.createElement('div');
    node.className = 'tab' + (tab.active ? ' active' : '') + (state.splitTab === tab.id ? ' split' : '');
    var group = groupById(tab.groupId);
    if (group) {
      node.classList.add('grouped');
      node.style.setProperty('--group-color', groupColors[group.color] || groupColors[0]);
      node.title = group.name + ' group';
      node.setAttribute('aria-label', tab.label + ', ' + group.name + ' group');
    }
    node.appendChild(text('span', (state.splitTab === tab.id ? '◧ ' : '') + tab.label));
    var close = document.createElement('button');
    close.textContent = '\u00d7';
    close.title = 'Close ' + tab.label;
    close.addEventListener('click', function (event) {
      event.stopPropagation();
      call('close_selected_tab', tab.id);
    });
    node.appendChild(close);
    node.addEventListener('click', function () { call('select_tab', tab.id); });
    strip.appendChild(node);
  });
}

function activeTab() {
  var tabs = state.tabs || [];
  for (var i = 0; i < tabs.length; i++) { if (tabs[i].active) { return tabs[i]; } }
  return tabs.length ? tabs[0] : null;
}

function renderAddress() {
  var field = el('address');
  if (document.activeElement === field) { return; }   // never steal what is being typed
  var tab = activeTab();
  field.value = tab && tab.url && tab.url !== 'about:blank' ? tab.url : '';
  field.placeholder = 'Search with ' + (state.searchEngine || 'Google')
    + ' or type an address';
}

function environmentRow(name) {
  var isCurrent = name === state.environment;
  var row = document.createElement('div');
  row.className = 'row' + (isCurrent ? ' current' : '');
  var grow = document.createElement('div');
  grow.className = 'grow';
  grow.appendChild(text('strong', name + (isCurrent ? ' \u2014 this window' : '')));
  var standing = state.newTabs === name;
  grow.appendChild(text('small', standing
    ? 'New tabs open here.'
    : 'Keeps its own cookies and site data.'));
  if (!state.canHaveEnvironments && !isCurrent) {
    grow.appendChild(text('span', state.environmentReason, 'why'));
  }
  row.appendChild(grow);
  var actions = document.createElement('div');
  actions.className = 'acts';
  if (name !== 'Default') {
    actions.appendChild(button(standing ? 'Stop using for new tabs' : 'New tabs open here',
      function () { call('standing_environment', standing ? '' : name); }));
  }
  if (!isCurrent) {
    actions.appendChild(button('Open window', function () { call('environment_window', name); }));
  }
  if (name !== 'Default') {
    actions.appendChild(button('Delete\u2026', function () { askDelete(name); }));
  }
  row.appendChild(actions);
  return row;
}

function askDelete(name) {
  if (!api()) { return; }
  api().delete_plan(name).then(function (plan) {
    if (!plan) { return; }
    if (plan.refusal) { say(plan.refusal, false); return; }
    if (window.confirm(plan.warning + '\n\n' + plan.action + '?')) {
      call('delete_selected_environment', name);
    }
  }).catch(function (error) { say('Phormi could not price that delete: ' + error, false); });
}

function searchRow() {
  var row = document.createElement('div');
  row.className = 'row';
  var grow = document.createElement('div');
  grow.className = 'grow';
  grow.appendChild(text('strong', 'Search engine'));
  grow.appendChild(text('small', 'Where a typed query goes. One choice for every window, '
    + 'including a private one \u2014 a private window reads it and never changes it.'));
  row.appendChild(grow);
  var acts = document.createElement('div');
  acts.className = 'acts';
  var select = document.createElement('select');
  select.className = 'ctl';
  (state.searchEngines || []).forEach(function (name) {
    var option = document.createElement('option');
    option.value = name;
    option.textContent = name;
    if (name === state.searchEngine) { option.selected = true; }
    select.appendChild(option);
  });
  select.addEventListener('change', function () { call('search_engine_choice', select.value); });
  acts.appendChild(select);
  row.appendChild(acts);
  return row;
}

function renderGroups(panel) {
  panel.appendChild(text('h2', 'Tab groups'));
  if (state.ghost) {
    panel.appendChild(text('p', 'Private tabs are not added to saved groups.', 'lede'));
    return;
  }
  panel.appendChild(text('p', 'Organise tabs by task. Groups belong to this environment.', 'lede'));
  panel.appendChild(button('New group', function () {
    var name = window.prompt('Name this group (up to 40 characters)');
    if (name !== null) { call('create_group', name); }
  }));
  (state.groups || []).forEach(function (group) {
    var card = document.createElement('div');
    card.className = 'row';
    var body = document.createElement('div');
    body.className = 'grow';
    var heading = document.createElement('div');
    heading.className = 'group-heading';
    var dot = document.createElement('span');
    dot.className = 'group-dot';
    dot.style.backgroundColor = groupColors[group.color] || groupColors[0];
    heading.appendChild(dot);
    heading.appendChild(text('strong', group.name + ' · ' + group.count + (group.count === 1 ? ' tab' : ' tabs')));
    body.appendChild(heading);
    if (group.note) { body.appendChild(text('small', group.note, 'group-note')); }
    var actions = document.createElement('div');
    actions.className = 'acts';
    actions.appendChild(button(group.collapsed ? 'Expand' : 'Collapse', function () { call('group_action', group.id, 'collapse'); }));
    actions.appendChild(button('Edit', function () {
      var name = window.prompt('Group name', group.name);
      if (name === null) { return; }
      var note = window.prompt('Task note (optional)', group.note || '');
      if (note === null) { return; }
      var color = window.prompt('Colour: 1 blue, 2 coral, 3 green, 4 purple, 5 gold, 6 teal', String(group.color + 1));
      if (color === null) { return; }
      if (!/^[1-6]$/.test(color.trim())) { say('Choose a colour from 1 to 6.', false); return; }
      call('edit_group', group.id, name, note, Number(color.trim()) - 1);
    }));
    actions.appendChild(button('↑', function () { call('group_action', group.id, 'up'); }));
    actions.appendChild(button('↓', function () { call('group_action', group.id, 'down'); }));
    actions.appendChild(button('Delete group', function () {
      if (window.confirm('Delete ' + group.name + '? Its tabs will remain open.')) { call('group_action', group.id, 'delete'); }
    }));
    if (group.count) {
      actions.appendChild(button('Close group tabs', function () {
        if (window.confirm('Close ' + group.count + ' tabs in ' + group.name + '?')) { call('group_action', group.id, 'close'); }
      }));
    }
    body.appendChild(actions);
    if (!group.collapsed) {
      var members = document.createElement('div');
      members.className = 'group-members';
      (state.tabs || []).filter(function (tab) { return tab.groupId === group.id; }).forEach(function (tab) {
        var row = document.createElement('div');
        row.className = 'row';
        row.appendChild(text('span', tab.label, 'grow'));
        row.appendChild(button('Open', function () { togglePanel(false); call('select_tab', tab.id); }));
        row.appendChild(button('Remove', function () { call('assign_group', tab.id, null); }));
        members.appendChild(row);
      });
      body.appendChild(members);
    }
    card.appendChild(body);
    panel.appendChild(card);
  });
}

function groupPicker(tab) {
  var select = document.createElement('select');
  select.className = 'ctl';
  select.setAttribute('aria-label', 'Group for ' + tab.label);
  var none = document.createElement('option');
  none.value = '';
  none.textContent = 'No group';
  select.appendChild(none);
  (state.groups || []).forEach(function (group) {
    var option = document.createElement('option');
    option.value = group.id;
    option.textContent = group.name;
    option.selected = tab.groupId === group.id;
    select.appendChild(option);
  });
  select.addEventListener('change', function () { call('assign_group', tab.id, select.value || null); });
  return select;
}

function askInput(container, label, key, type) {
  var wrapper = document.createElement('label');
  wrapper.appendChild(text('small', label));
  var input = document.createElement(type === 'textarea' ? 'textarea' : 'input');
  if (type !== 'textarea') { input.type = type; }
  input.value = askForm[key];
  input.autocomplete = 'off';
  input.disabled = askBusy;
  input.addEventListener('input', function () { askForm[key] = input.value; });
  wrapper.appendChild(input);
  container.appendChild(wrapper);
}

function renderAsk(panel) {
  panel.appendChild(text('h2', 'Ask Phormi'));
  panel.appendChild(text('p', 'Chat with your own OpenAI-compatible provider. Your key and conversation stay in memory only. '
    + 'Questions are sent to that provider; page text is sent only when selected. Browser automation is not supported.', 'lede'));
  var fields = document.createElement('div');
  fields.className = 'ask-fields';
  askInput(fields, 'HTTPS chat completions endpoint', 'endpoint', 'url');
  askInput(fields, 'Model ID', 'model', 'text');
  askInput(fields, 'API key (not saved)', 'key', 'password');
  askInput(fields, 'Question', 'question', 'textarea');
  var pageLabel = document.createElement('label');
  var page = document.createElement('input');
  page.type = 'checkbox';
  page.disabled = askBusy;
  page.style.width = 'auto';
  page.checked = askForm.includePage;
  page.addEventListener('change', function () { askForm.includePage = page.checked; });
  pageLabel.appendChild(page);
  pageLabel.appendChild(text('span', ' Include current page text (up to 12,000 characters)'));
  fields.appendChild(pageLabel);
  panel.appendChild(fields);
  var send = button(askBusy ? 'Waiting for provider…' : 'Ask', function () {
    if (askBusy || !api()) { return; }
    var question = askForm.question;
    var identity = JSON.stringify([askForm.endpoint.trim(), askForm.model.trim(), askForm.key.trim()]);
    if (identity !== askIdentity) { askMessages = []; askIdentity = identity; }
    askBusy = true;
    renderPanel();
    api().ask_question(askForm.endpoint, askForm.key, askForm.model, question, askForm.includePage).then(function (result) {
      askBusy = false;
      if (result && result.ok) {
        askMessages.push({question: question, answer: result.answer});
        askForm.question = '';
      } else { say(result && result.message || 'The provider could not answer.', false); }
      renderPanel();
    }).catch(function () { askBusy = false; say('The provider could not answer.', false); renderPanel(); });
  });
  send.disabled = askBusy;
  panel.appendChild(send);
  panel.appendChild(button('Clear conversation and key', function () {
    if (askBusy || !api()) { return; }
    api().reset_ask().then(function (result) {
      if (result && result.ok) {
        askMessages = [];
        askIdentity = '';
        askForm.key = '';
        askForm.question = '';
      }
      if (result) { say(result.message, result.ok); }
      renderPanel();
    });
  }));
  askMessages.forEach(function (item) {
    var row = document.createElement('div');
    row.className = 'row';
    var body = document.createElement('div');
    body.className = 'grow';
    body.appendChild(text('strong', item.question));
    body.appendChild(text('p', item.answer, 'ask-answer'));
    row.appendChild(body);
    panel.appendChild(row);
  });
}

function loadNews() {
  if (!api() || newsLoading) { return; }
  newsLoading = true;
  newsError = '';
  renderPanel();
  api().latest_news().then(function (result) {
    newsItems = result && result.items || [];
    newsError = result && result.ok ? '' : (result && result.message || 'News could not be loaded.');
    newsLoading = false;
    renderPanel();
  }).catch(function () {
    newsLoading = false;
    newsError = 'News could not be loaded. Check your connection and try again.';
    renderPanel();
  });
}

function renderNews(panel) {
  panel.appendChild(text('h2', 'News'));
  panel.appendChild(text('p', 'Load headlines from BBC feeds. Your browsing history is not sent.', 'lede'));
  panel.appendChild(button(newsLoading ? 'Loading…' : (newsItems === null ? 'Load news' : 'Refresh news'), loadNews));
  if (newsError) { panel.appendChild(text('p', newsError, 'notice')); }
  (newsItems || []).forEach(function (story) {
    var row = document.createElement('div');
    row.className = 'row';
    var body = document.createElement('div');
    body.className = 'grow';
    body.appendChild(text('strong', story.title));
    body.appendChild(text('small', story.source + ' · ' + story.category));
    row.appendChild(body);
    var acts = document.createElement('div');
    acts.className = 'acts';
    acts.appendChild(button('Open', function () {
      var tab = activeTab();
      if (tab) { togglePanel(false); call('go', tab.id, story.url); }
    }));
    if (!state.ghost) {
      acts.appendChild(button('More like this', function () {
        api().like_news_category(story.category).then(function (result) {
          if (result) { say(result.message, result.ok); }
          return api().cached_news();
        }).then(function (result) {
          newsItems = result && result.items || [];
          renderPanel();
        }).catch(function () { say('Could not save that news preference.', false); });
      }));
    }
    row.appendChild(acts);
    panel.appendChild(row);
  });
}

function sizeLabel(bytes) {
  if (bytes < 1024) { return bytes + ' B'; }
  if (bytes < 1048576) { return (bytes / 1024).toFixed(1) + ' KB'; }
  return (bytes / 1048576).toFixed(1) + ' MB';
}
function downloadStatus(item) {
  var count = sizeLabel(item.received || 0) + (item.total ? ' / ' + sizeLabel(item.total) : '');
  return item.state.replace('_', ' ') + ' · ' + count + (item.reason ? ' · ' + item.reason : '');
}
function renderDownloadList() {
  var list = el('download-list');
  if (!list) { return; }
  clear(list);
  if (!(state.downloads || []).length) { list.appendChild(text('p', 'No downloads in this window yet.', 'lede')); }
  (state.downloads || []).forEach(function (item) {
    var row = document.createElement('div');
    row.className = 'row';
    row.dataset.downloadId = item.id;
    var grow = document.createElement('div');
    grow.className = 'grow';
    grow.appendChild(text('strong', item.name || 'Download'));
    grow.appendChild(text('small', downloadStatus(item), 'download-status'));
    grow.appendChild(text('small', item.path));
    row.appendChild(grow);
    var acts = document.createElement('div');
    acts.className = 'acts';
    if (item.state === 'in_progress') {
      acts.appendChild(button('Pause', function () { call('download_action', item.id, 'pause'); }));
      acts.appendChild(button('Cancel', function () { call('download_action', item.id, 'cancel'); }));
    } else if (item.state === 'paused') {
      acts.appendChild(button('Resume', function () { call('download_action', item.id, 'resume'); }));
      acts.appendChild(button('Cancel', function () { call('download_action', item.id, 'cancel'); }));
    } else {
      if (item.state === 'completed') {
        acts.appendChild(button('Preview', function () { loadDownloadPreview(item.id); }));
        acts.appendChild(button('Open', function () { call('download_action', item.id, 'open'); }));
      }
      acts.appendChild(button('Show folder', function () { call('download_action', item.id, 'folder'); }));
      acts.appendChild(button('Remove from list', function () { call('download_action', item.id, 'remove'); }));
    }
    row.appendChild(acts);
    list.appendChild(row);
  });
}
function loadDownloadPreview(id) {
  if (!api() || previewBusy) { return; }
  previewBusy = true; downloadPreviewId = id; renderDownloadPreview();
  api().preview_download(id).then(function (result) {
    previewBusy = false; downloadPreview = result; renderDownloadPreview();
  }).catch(function () { previewBusy = false; downloadPreview = {ok:false, message:'Could not preview this file.'}; renderDownloadPreview(); });
}
function loadArchiveEntry(index, name) {
  if (!api() || previewBusy || !downloadPreviewId) { return; }
  previewBusy = true; renderDownloadPreview();
  api().preview_archive_entry(downloadPreviewId, index, name).then(function (result) {
    previewBusy = false; downloadPreview = result; renderDownloadPreview();
  }).catch(function () { previewBusy = false; downloadPreview = {ok:false, message:'Could not read this entry.'}; renderDownloadPreview(); });
}
function renderDownloadPreview() {
  var target = el('download-preview'); if (!target) { return; } clear(target);
  if (previewBusy) { target.appendChild(text('p', 'Preparing preview…', 'lede')); return; }
  if (!downloadPreview) { return; }
  var view = downloadPreview;
  target.appendChild(text('h2', view.name || 'Preview'));
  target.appendChild(text('p', view.message || '', 'lede'));
  if (downloadPreviewId) { target.appendChild(button('Back to file', function () { loadDownloadPreview(downloadPreviewId); })); }
  target.appendChild(button('Close preview', function () { downloadPreview = null; downloadPreviewId = null; renderDownloadPreview(); }));
  if (!view.ok) { return; }
  if (view.kind === 'text') {
    target.appendChild(text('pre', view.text || '', 'file-text'));
  } else if (view.kind === 'zip') {
    (view.entries || []).forEach(function (entry) {
      var row = document.createElement('div'); row.className = 'row';
      var detail = document.createElement('div'); detail.className = 'grow';
      detail.appendChild(text('strong', entry.name)); detail.appendChild(text('small', entry.directory ? 'Folder' : sizeLabel(entry.size)));
      row.appendChild(detail);
      if (entry.previewable) { row.appendChild(button(entry.text ? 'Preview text' : 'Preview media', function () { loadArchiveEntry(entry.index, entry.name); })); }
      target.appendChild(row);
    });
  } else if ((view.kind === 'image' || view.kind === 'video' || view.kind === 'audio') &&
             typeof view.data === 'string' && view.data.indexOf('data:' + view.kind + '/') === 0) {
    var media = document.createElement(view.kind === 'image' ? 'img' : view.kind);
    media.className = 'file-media'; media.src = view.data;
    if (view.kind === 'image') { media.alt = 'Preview of ' + (view.name || 'download'); }
    else { media.controls = true; media.preload = 'metadata'; }
    target.appendChild(media);
  }
}

function pollDownloads() {
  if (!panelOpen || !api()) { return; }
  api().download_state().then(function (items) {
    if (!panelOpen || !Array.isArray(items)) { return; }
    var previous = state.downloads || [];
    var changed = items.length !== previous.length || items.some(function (item, index) {
      return !previous[index] || item.id !== previous[index].id || item.state !== previous[index].state;
    });
    state.downloads = items;
    if (changed) { renderDownloadList(); return; }
    Array.prototype.forEach.call(el('download-list').querySelectorAll('[data-download-id]'), function (row) {
      var item = items.find(function (value) { return value.id === row.dataset.downloadId; });
      if (item) { row.querySelector('.download-status').textContent = downloadStatus(item); }
    });
  }).catch(function () {});
}

function reminderDueCount() {
  var reminders = state.reminders || {};
  return (reminders.items || []).filter(function (item) { return item.due * 1000 <= Date.now(); }).length;
}
function updateReminderBadge() {
  var count = reminderDueCount();
  var badge = el('reminders-due');
  if (!badge) { return; }
  badge.hidden = count === 0;
  badge.textContent = 'Reminders (' + count + ')';
  badge.setAttribute('aria-label', count + ' reminders ready for review');
  var nav = document.querySelector('[data-section=reminders]');
  if (nav) { nav.textContent = count ? 'Reminders (' + count + ')' : 'Reminders'; }
}
function renderReminders(panel) {
  var reminders = state.reminders || {items: []};
  panel.appendChild(text('h2', 'Reminders'));
  panel.appendChild(text('p', 'Review reminders in Phormi while this window is open. There are no Windows notifications or alerts while Phormi is closed; overdue reminders appear when you reopen this environment. No task runs automatically.'
    + (state.ghost ? ' Private reminders are forgotten when this window closes.' : ' Reminders are saved in this browsing environment.'), 'lede'));
  if (reminders.message) { panel.appendChild(text('p', reminders.message, 'notice')); }
  var fields = document.createElement('div'); fields.className = 'ask-fields';
  var textLabel = document.createElement('label');
  textLabel.appendChild(text('span', 'What would you like to remember?'));
  var input = document.createElement('textarea'); input.id = 'reminder-text'; input.maxLength = 2000;
  input.value = reminderForm.text;
  input.addEventListener('input', function () { reminderForm.text = input.value; });
  textLabel.appendChild(input); fields.appendChild(textLabel);
  var dateLabel = document.createElement('label');
  dateLabel.appendChild(text('span', 'Date and time (local)'));
  var due = document.createElement('input'); due.id = 'reminder-date'; due.type = 'datetime-local'; due.step = '1';
  due.value = reminderForm.due;
  due.addEventListener('input', function () { reminderForm.due = due.value; });
  dateLabel.appendChild(due); fields.appendChild(dateLabel); panel.appendChild(fields);
  panel.appendChild(button('Save reminder', function () {
    var when = new Date(reminderForm.due).getTime() / 1000;
    if (!reminderForm.due || !Number.isFinite(when)) { say('Choose a valid local date and time.', false); return; }
    call('reminder_create', reminderForm.text, when).then(function (result) {
      if (result && result.ok) { reminderForm = {text: '', due: ''}; renderPanel(); }
    });
  }));
  if (!(reminders.items || []).length && reminders.ok !== false) { panel.appendChild(text('p', 'No reminders yet.', 'lede')); }
  (reminders.items || []).forEach(function (item) {
    var row = document.createElement('div'); row.className = 'row';
    var body = document.createElement('div'); body.className = 'grow';
    body.appendChild(text('strong', item.text));
    body.appendChild(text('small', (item.due * 1000 <= Date.now() ? 'Ready for review · ' : 'Scheduled · ')
      + new Date(item.due * 1000).toLocaleString()));
    row.appendChild(body);
    row.appendChild(button('Remove', function () { call('reminder_remove', item.id); }));
    panel.appendChild(row);
  });
}

function renderTabOverview() {
  var grid = el('tab-overview');
  if (!grid) { return; }
  clear(grid);
  (state.tabs || []).filter(function (tab) {
    return overviewFilter === 'all' || (overviewFilter === 'ungrouped' && !tab.groupId)
      || (tab.groupId && 'group:' + tab.groupId === overviewFilter);
  }).forEach(function (tab) {
    var card = document.createElement('div');
    card.className = 'overview-card' + (tab.active ? ' active' : '');
    var preview = tabPreviews[String(tab.id)];
    if (typeof preview === 'string' && preview.indexOf('data:image/jpeg;base64,') === 0) {
      var image = document.createElement('img');
      image.className = 'overview-preview';
      image.alt = 'Preview of ' + tab.label;
      image.src = preview;
      card.appendChild(image);
    } else {
      var placeholder = text('div', 'Preview appears after visiting this tab', 'overview-preview overview-placeholder');
      card.appendChild(placeholder);
    }
    card.appendChild(text('strong', tab.label, 'overview-title'));
    var acts = document.createElement('div');
    acts.className = 'overview-actions';
    acts.appendChild(button('Open', function () { togglePanel(false); call('select_tab', tab.id); }));
    if (state.splitAvailable && !tab.active) {
      acts.appendChild(button(state.splitTab === tab.id ? 'End split' : 'Split with this', function () {
        togglePanel(false);
        if (state.splitTab === tab.id) { call('end_split'); }
        else { call('split_with_tab', tab.id); }
      }));
    }
    acts.appendChild(button('Close', function () { call('close_selected_tab', tab.id); }));
    card.appendChild(acts);
    if (!state.ghost && (state.groups || []).length) { card.appendChild(groupPicker(tab)); }
    grid.appendChild(card);
  });
}

function loadTabPreviews() {
  if (!api()) { return; }
  api().tab_overview().then(function (previews) {
    if (previews && typeof previews === 'object') { tabPreviews = previews; }
    if (panelOpen) { renderTabOverview(); }
  }).catch(function () { /* A page that cannot be captured keeps its title placeholder. */ });
}

function loadVpn() {
  if (!api() || vpnBusy) { return; }
  vpnBusy = true; renderPanel();
  api().vpn_profiles().then(function (result) {
    vpnResult = result; vpnBusy = false; if (panelOpen && vpnView) { renderPanel(); }
  }).catch(function () {
    vpnResult = {ok: false, message: 'Could not read Windows VPN profiles.', profiles: []};
    vpnBusy = false; if (panelOpen && vpnView) { renderPanel(); }
  });
}
function vpnAction(profile, connect) {
  if (vpnBusy || !api()) { return; }
  vpnBusy = true; renderPanel();
  api().vpn_request(profile.name, profile.shared, connect).then(function (result) {
    vpnBusy = false; say(result.message, result.ok); loadVpn();
  }).catch(function () { vpnBusy = false; say('Windows VPN request failed.', false); renderPanel(); });
}
function loadVpnDirectory() {
  if (!api() || vpnDirectoryBusy) { return; }
  if (!confirm('Fetch public VPN server lists from VPN Gate and a community GitHub mirror? Both services may see your IP address. These servers are volunteer-operated and unverified. This does not connect you to a VPN.')) { return; }
  vpnDirectoryBusy = true; renderPanel();
  api().vpn_directory().then(function (result) {
    vpnDirectory = result; vpnDirectoryBusy = false; if (panelOpen && vpnView) { renderPanel(); }
  }).catch(function () {
    vpnDirectory = {ok:false, message:'Could not fetch the public directories.', servers:[], sources:[]};
    vpnDirectoryBusy = false; if (panelOpen && vpnView) { renderPanel(); }
  });
}
function renderVpnDirectory(panel) {
  panel.id = 'public-vpn-servers';
  panel.appendChild(text('h3', 'Public OpenVPN servers · preview'));
  panel.appendChild(text('p', 'Browse volunteer-operated VPN Gate servers. Windows OpenVPN connection is not implemented yet; directory results cannot connect or protect traffic.', 'lede'));
  var fetchButton = button(vpnDirectoryBusy ? 'Fetching directory…' : 'Fetch public servers', loadVpnDirectory);
  fetchButton.disabled = vpnDirectoryBusy; panel.appendChild(fetchButton);
  if (!vpnDirectory) { return; }
  panel.appendChild(text('p', vpnDirectory.message, 'facts'));
  var sourceSummary = (vpnDirectory.sources || []).map(function (source) {
    return source.source + ': ' + (source.ok ? source.count + ' results' : 'unavailable');
  }).join(' · ');
  panel.appendChild(text('p', sourceSummary, 'facts'));
  var servers = vpnDirectory.servers || [];
  if (!servers.length) { return; }
  panel.appendChild(text('p', 'Server identity, location, ping, speed and logging policy are self-reported and not verified. Public VPN operators may observe your traffic. No kill switch is provided.', 'facts'));
  var search = document.createElement('input'); search.type = 'search'; search.placeholder = 'Filter by country, address or operator';
  search.setAttribute('aria-label', 'Filter public VPN servers'); panel.appendChild(search);
  var count = text('p', '', 'facts'); panel.appendChild(count);
  var list = document.createElement('div'); panel.appendChild(list);
  function filter() {
    var query = search.value.trim().toLowerCase(); list.textContent = '';
    var matches = servers.filter(function (server) {
      return [server.country, server.countryCode, server.ip, server.host, server.operator].join(' ').toLowerCase().indexOf(query) !== -1;
    });
    count.textContent = matches.length + ' matching servers · showing up to 100';
    matches.slice(0, 100).forEach(function (server) {
      var row = document.createElement('div'); row.className = 'row';
      var info = document.createElement('div'); info.className = 'grow';
      info.appendChild(text('strong', server.country + ' (' + server.countryCode + ') · ' + server.ip));
      info.appendChild(text('small', 'Reported ping ' + server.ping + ' ms · speed ' + server.speed + ' bps · sessions ' + server.sessions));
      info.appendChild(text('small', 'Operator: ' + (server.operator || 'not declared') + ' · Log policy: ' + (server.logPolicy || 'not declared') + ' · ' + server.sources.join(' + ')));
      info.appendChild(text('small', 'Profile format preflight: ' + (server.profilePreflight ? 'passed' : 'unsupported') + ' · not a security or connection guarantee'));
      row.appendChild(info);
      var unavailable = button('Connect unavailable', function () {});
      unavailable.disabled = true;
      unavailable.title = 'Phormi cannot connect to public OpenVPN servers on Windows yet';
      unavailable.setAttribute('aria-label', 'Connect unavailable: Windows OpenVPN is not implemented');
      row.appendChild(unavailable); list.appendChild(row);
    });
  }
  search.addEventListener('input', filter); filter();
}
function renderVpn(panel) {
  panel.appendChild(button('← Browser tools', function () { vpnView = false; renderPanel(); }));
  panel.appendChild(text('h2', 'VPN'));
  var directory = document.createElement('section');
  renderVpnDirectory(directory); panel.appendChild(directory);
  var windows = document.createElement('section'); windows.id = 'windows-vpn-profiles';
  panel.appendChild(windows);
  windows.appendChild(text('h3', 'Windows VPN profiles'));
  windows.appendChild(text('p', 'Windows manages these profiles, sign-in and network routing. Configure a compatible VPN in Windows settings; Android OpenVPN profiles are not imported.', 'lede'));
  var tools = document.createElement('div'); tools.className = 'acts';
  tools.appendChild(button('Windows VPN settings', function () {
    api().vpn_settings().then(function (result) { say(result.message, result.ok); })
      .catch(function () { say('Could not open Windows VPN settings.', false); });
  }));
  tools.appendChild(button(vpnBusy ? 'Checking…' : 'Refresh status', loadVpn));
  windows.appendChild(tools);
  windows.appendChild(text('p', vpnBusy ? 'Checking Windows VPN profiles…' :
    (vpnResult ? vpnResult.message : 'Select Refresh status to check Windows profiles.'), 'lede'));
  ((vpnResult && vpnResult.profiles) || []).forEach(function (profile) {
    var row = document.createElement('div'); row.className = 'row';
    var info = document.createElement('div'); info.className = 'grow';
    info.appendChild(text('strong', profile.name));
    info.appendChild(text('small', (profile.server || 'No server') + ' · ' + profile.type +
      ' · ' + (profile.shared ? 'All users' : 'Current user') + ' · ' + profile.status));
    row.appendChild(info);
    var acts = document.createElement('div'); acts.className = 'acts';
    var connected = profile.status.toLowerCase() === 'connected';
    var control = button(connected ? 'Disconnect' : 'Connect', function () { vpnAction(profile, !connected); });
    control.disabled = vpnBusy || (!connected && profile.status.toLowerCase() !== 'disconnected');
    acts.appendChild(control); row.appendChild(acts); windows.appendChild(row);
  });
  windows.appendChild(text('p', 'Opening a dialog is not a connection confirmation. Refresh to check the status reported by Windows. VPN routing and leak protection depend on your Windows configuration and provider.', 'facts'));
  var explanation = document.createElement('details');
  explanation.appendChild(text('summary', 'Why is this different from Android?'));
  explanation.appendChild(text('p', 'Android Phormi uses its own embedded OpenVPN engine and offers its own server/profile experience. This Windows version does not contain that engine or import those OpenVPN profiles. It lists compatible profiles that you configure in Windows and uses Windows dialogs to connect. The public directory is only a preview; no OpenVPN connection or kill switch is supplied by Phormi on Windows.', 'lede'));
  panel.appendChild(explanation);
}

function loadOutline() {
  if (!api() || outlineLoading) { return; }
  outlineLoading = true; renderPanel();
  api().page_outline().then(function (result) {
    outlineResult = result; outlineLoading = false; renderPanel();
  }).catch(function () {
    outlineResult = {ok:false, message:'Could not read this page outline.', headings:[]};
    outlineLoading = false; renderPanel();
  });
}
function renderPageLibrary(panel) {
  var library = state.library || {collections: [], anchors: []};
  panel.appendChild(text('h2', 'Page outline'));
  panel.appendChild(text('p', 'Read this page’s headings and jump to one. The outline stays on this computer.', 'lede'));
  panel.appendChild(button(outlineLoading ? 'Reading…' : 'Load page outline', loadOutline));
  if (outlineResult) {
    panel.appendChild(text('p', outlineResult.message || '', 'lede'));
    (outlineResult.headings || []).forEach(function (heading) {
      var b = button('H' + heading.level + '  ' + heading.title, function () {
        togglePanel(false); call('jump_heading', outlineResult.url, heading.index);
      });
      b.classList.add('outline-heading'); panel.appendChild(b);
    });
  }
  panel.appendChild(text('h2', 'Saved positions'));
  panel.appendChild(text('p', 'Save a scroll position and return to it later. Positions are approximate if the page changes.' +
    (state.ghost ? ' Private positions last only until this window closes.' : ''), 'lede'));
  panel.appendChild(button('Save current position', function () {
    var name = window.prompt('Name this page position');
    if (name !== null) { call('save_position', name); }
  }));
  (library.anchors || []).forEach(function (anchor) {
    var row = document.createElement('div'); row.className = 'row';
    var details = document.createElement('div'); details.className = 'grow';
    details.appendChild(text('strong', anchor.name)); details.appendChild(text('small', anchor.url)); row.appendChild(details);
    var actions = document.createElement('div'); actions.className = 'acts';
    actions.appendChild(button('Open page', function () { togglePanel(false); call('open_position_page', anchor.id); }));
    actions.appendChild(button('Jump here', function () { togglePanel(false); call('jump_position', anchor.id); }));
    actions.appendChild(button('Remove', function () { call('remove_position', anchor.id); }));
    row.appendChild(actions); panel.appendChild(row);
  });
  panel.appendChild(text('h2', 'Collections'));
  panel.appendChild(text('p', 'Organise pages into collections in this environment.' +
    (state.ghost ? ' Private collections are kept in memory only.' : ''), 'lede'));
  if (library.message) { panel.appendChild(text('p', library.message, 'notice')); }
  panel.appendChild(button('New collection', function () {
    var name = window.prompt('Collection name');
    if (name !== null) { call('collection_create', name); }
  }));
  (library.collections || []).forEach(function (group) {
    var row = document.createElement('div'); row.className = 'row';
    var details = document.createElement('div'); details.className = 'grow';
    details.appendChild(text('strong', group.name));
    (group.pages || []).forEach(function (page) {
      var item = document.createElement('div'); item.className = 'collection-item';
      item.appendChild(text('span', page.title, 'grow'));
      item.appendChild(button('Open', function () { togglePanel(false); call('collection_open_page', group.id, page.id); }));
      item.appendChild(button('Remove', function () { call('collection_remove_page', group.id, page.id); }));
      details.appendChild(item);
    });
    row.appendChild(details);
    var actions = document.createElement('div'); actions.className = 'acts';
    actions.appendChild(button('Add current page', function () { call('collection_add_page', group.id); }));
    actions.appendChild(button('Delete collection', function () {
      if (window.confirm('Delete collection “' + group.name + '”? The websites will not be deleted.')) {
        call('collection_delete', group.id);
      }
    }));
    row.appendChild(actions); panel.appendChild(row);
  });
}

function mailboxAction(method, argument) {
  if (mailBusy || !api()) { return; }
  mailBusy = true; renderPanel();
  var operation = argument === undefined ? api()[method]() : api()[method](argument);
  operation.then(function (result) {
    mailBusy = false;
    if (result && result.ok && method === 'mailbox_refresh') { mailMessages = result.messages || []; }
    if (result && result.ok && (method === 'mailbox_delete' || method === 'mailbox_forget' || method === 'mailbox_create')) { mailMessages = []; }
    if (result) { say(result.message, result.ok); }
    return refresh();
  }).catch(function () { mailBusy = false; say('Mailbox operation failed.', false); renderPanel(); });
}
function renderMailLab(panel) {
  var mailbox = state.mailbox || {};
  panel.appendChild(text('h2', 'Disposable Email Lab'));
  panel.appendChild(text('p', 'Mail.tm or Mail.gw hosts and can read every message. Do not use disposable mail for sensitive accounts. Nothing is sent until you create a mailbox or refresh it.', 'lede'));
  panel.appendChild(text('p', 'Access is kept only in this Phormi session. Closing Phormi forgets local access but does not necessarily delete the mailbox at its provider.', 'facts'));
  if (!mailbox.active) {
    var select = document.createElement('select'); select.className = 'ctl'; select.setAttribute('aria-label', 'Mailbox provider');
    [['mailtm', 'Mail.tm'], ['mailgw', 'Mail.gw']].forEach(function (entry) {
      var option = document.createElement('option'); option.value = entry[0]; option.textContent = entry[1]; select.appendChild(option);
    });
    panel.appendChild(select);
    var create = button(mailBusy ? 'Creating…' : 'Create mailbox', function () {
      if (window.confirm('Create a mailbox at ' + select.options[select.selectedIndex].textContent + '? That service will handle and can read the mail.')) {
        mailboxAction('mailbox_create', select.value);
      }
    }); create.disabled = mailBusy; panel.appendChild(create); return;
  }
  var details = document.createElement('div'); details.className = 'row';
  var info = document.createElement('div'); info.className = 'grow';
  info.appendChild(text('strong', mailbox.address)); info.appendChild(text('small', mailbox.provider + ' · session only')); details.appendChild(info);
  var acts = document.createElement('div'); acts.className = 'acts';
  var copy = button('Copy address', function () { call('copy_mailbox_address'); }); copy.disabled = mailBusy; acts.appendChild(copy);
  details.appendChild(acts); panel.appendChild(details);
  var reload = button(mailBusy ? 'Checking…' : 'Refresh inbox', function () { mailboxAction('mailbox_refresh'); });
  reload.disabled = mailBusy; panel.appendChild(reload);
  var remove = button('Delete at provider', function () {
    if (window.confirm('Ask the provider to delete this mailbox and its messages?')) { mailboxAction('mailbox_delete'); }
  }); remove.disabled = mailBusy; panel.appendChild(remove);
  var forget = button('Forget local access', function () {
    if (window.confirm('Forget this mailbox locally? It may remain at the provider and you will not be able to access it from Phormi.')) { mailboxAction('mailbox_forget'); }
  }); forget.disabled = mailBusy; panel.appendChild(forget);
  mailMessages.forEach(function (message) {
    var row = document.createElement('div'); row.className = 'row';
    var content = document.createElement('div'); content.className = 'grow';
    content.appendChild(text('strong', message.subject || '(No subject)'));
    content.appendChild(text('small', message.from)); content.appendChild(text('p', message.text, 'mail-message'));
    row.appendChild(content); panel.appendChild(row);
  });
}

function renderAccounts(panel) {
  panel.appendChild(text('h2', 'Website accounts'));
  panel.appendChild(text('p', 'Open a provider in this browsing environment. The list shows opened providers, not whether you are signed in. Some providers block embedded sign-in; you can use your default browser instead. External sign-ins are separate and are not imported into Phormi.', 'lede'));
  if ((state.recentAccounts || []).length) {
    panel.appendChild(text('h2', 'Recently opened'));
    (state.recentAccounts || []).forEach(function (account) {
      var row = document.createElement('div'); row.className = 'row';
      var info = document.createElement('div'); info.className = 'grow';
      info.appendChild(text('strong', account.name));
      info.appendChild(text('small', 'Opened ' + new Date(account.openedAt).toLocaleString())); row.appendChild(info);
      var acts = document.createElement('div'); acts.className = 'acts';
      acts.appendChild(button('Switch account', function () { togglePanel(false); call('open_account', account.id, true, false); }));
      acts.appendChild(button('Forget', function () { call('forget_account', account.id); }));
      row.appendChild(acts); panel.appendChild(row);
    });
  }
  panel.appendChild(text('h2', 'Choose a provider'));
  (state.accountProviders || []).forEach(function (provider) {
    var row = document.createElement('div'); row.className = 'row';
    row.appendChild(text('strong', provider.name, 'grow'));
    var acts = document.createElement('div'); acts.className = 'acts';
    acts.appendChild(button('Open in Phormi', function () { togglePanel(false); call('open_account', provider.id, false, false); }));
    acts.appendChild(button('Open externally', function () { call('open_account', provider.id, false, true); }));
    row.appendChild(acts); panel.appendChild(row);
  });
}

function renderCapsules(panel) {
  panel.appendChild(text('h2', 'Phormi Capsule'));
  panel.appendChild(text('p', 'Export open tabs as a Phormi Capsule file or import a capsule from Android. It contains addresses, titles and your optional note, not cookies or passwords. Addresses and notes may still contain private information.', 'lede'));
  panel.appendChild(button('Export open tabs…', function () {
    var note = window.prompt('Optional note for this capsule', '');
    if (note === null) { return; }
    if (state.ghost && !window.confirm('This saves private tab addresses to a file you choose. Continue?')) { return; }
    call('capsule_export', note).then(function (result) {
      if (!result || !result.ok || typeof result.data !== 'string') { return; }
      var url = URL.createObjectURL(new Blob([result.data], {type: 'application/json'}));
      var link = document.createElement('a'); link.href = url; link.download = 'phormi-capsule.phormicapsule.json';
      document.body.appendChild(link); link.click(); link.remove();
      setTimeout(function () { URL.revokeObjectURL(url); }, 60000);
    });
  }));
  var picker = document.createElement('input'); picker.type = 'file'; picker.accept = '.json,application/json';
  picker.id = 'capsule-file'; picker.hidden = true;
  picker.addEventListener('change', function () {
    var file = picker.files && picker.files[0]; picker.value = '';
    if (!file) { return; }
    if (file.size > 256000) { say('The capsule file is too large.', false); return; }
    if (!window.confirm('Open the capsule’s web addresses as new tabs in this environment? Existing tabs will be kept.')) { return; }
    var reader = new FileReader();
    reader.onerror = function () { say('Could not read that capsule file.', false); };
    reader.onload = function () { call('capsule_import', reader.result); };
    reader.readAsText(file, 'utf-8');
  });
  panel.appendChild(picker);
  panel.appendChild(button('Import capsule…', function () { picker.click(); }));
}

function renderPanel() {
  var root = el('panel');
  clear(root);
  if (vpnView) {
    var vpnPanel = document.createElement('div'); vpnPanel.className = 'panel-vpn';
    root.appendChild(vpnPanel); renderVpn(vpnPanel); return;
  }
  var navigation = document.createElement('nav'); navigation.className = 'panel-nav';
  navigation.setAttribute('aria-label', 'Browser tools');
  navigation.appendChild(text('div', 'BROWSER TOOLS', 'panel-nav-title'));
  var content = document.createElement('div'); content.id = 'panel-content';
  var sections = [
    ['tabs', 'Tabs & groups'], ['downloads', 'Downloads'], ['tools', 'Page tools'],
    ['ask', 'Ask Phormi'], ['reminders', 'Reminders'], ['news', 'News'], ['environments', 'Environments'],
    ['saved', 'Saved & history'], ['accounts', 'Accounts'], ['mail', 'Disposable email'], ['security', 'Security'], ['settings', 'Settings']
  ];
  sections.forEach(function (entry) {
    var item = button(entry[1], function () { panelSection = entry[0]; renderPanel(); });
    item.dataset.section = entry[0];
    item.classList.toggle('active', panelSection === entry[0]);
    if (panelSection === entry[0]) { item.setAttribute('aria-current', 'page'); }
    navigation.appendChild(item);
  });
  root.appendChild(navigation); root.appendChild(content);
  function section(id) {
    var node = document.createElement('section'); node.id = 'section-' + id;
    node.className = 'panel-section'; node.hidden = panelSection !== id;
    content.appendChild(node); return node;
  }
  var panel = section('tabs');
  panel.appendChild(text('h2', 'Tabs'));
  if (state.splitAvailable) { panel.appendChild(text('p', 'Choose Split with this on another tab to show two pages. Select a tab in the strip to control it with the address bar; End split keeps both tabs open.', 'lede')); }
  var filter = document.createElement('select');
  filter.id = 'tab-filter';
  filter.className = 'ctl';
  filter.setAttribute('aria-label', 'Filter tabs by group');
  var filterOptions = [{id: 'all', label: 'All tabs'}, {id: 'ungrouped', label: 'Ungrouped'}];
  (state.groups || []).forEach(function (group) { filterOptions.push({id: 'group:' + group.id, label: group.name}); });
  if (!filterOptions.some(function (option) { return option.id === overviewFilter; })) { overviewFilter = 'all'; }
  filterOptions.forEach(function (choice) {
    var option = document.createElement('option');
    option.value = choice.id;
    option.textContent = choice.label;
    option.selected = choice.id === overviewFilter;
    filter.appendChild(option);
  });
  filter.addEventListener('change', function () { overviewFilter = filter.value; renderTabOverview(); });
  panel.appendChild(filter);
  var overview = document.createElement('div');
  overview.id = 'tab-overview';
  overview.className = 'tab-overview';
  panel.appendChild(overview);
  renderTabOverview();
  renderGroups(panel);
  panel = section('downloads');
  panel.appendChild(text('h2', 'Downloads'));
  panel.appendChild(text('p', state.ghost ? 'Private download records disappear when this window closes; downloaded files remain.'
    : 'Removing a download from the list does not delete its file.', 'lede'));
  var downloads = document.createElement('div');
  downloads.id = 'download-list';
  panel.appendChild(downloads);
  renderDownloadList();
  var filePreview = document.createElement('div'); filePreview.id = 'download-preview'; panel.appendChild(filePreview);
  renderDownloadPreview();
  panel = section('tools');
  renderPageLibrary(panel);
  panel.appendChild(text('h2', 'Page tools'));
  panel.appendChild(button('Print / save PDF…', function () { togglePanel(false); call('print_page'); }));
  panel.appendChild(button('Copy page link', function () { call('copy_page_link'); }));
  panel.appendChild(button('Find in page', function () {
    var term = window.prompt('Find in this page');
    if (term) { togglePanel(false); call('find_in_page', term); }
  }));
  panel.appendChild(button('Reader view', function () { togglePanel(false); call('toggle_reader'); }));
  panel.appendChild(text('p', 'Extracts text locally; the original page stays open.', 'lede'));
  if (state.siteHost && state.renderer === 'edgechromium') {
    panel.appendChild(text('p', 'Site request for ' + state.siteHost + ': ' + state.siteMode + '.', 'lede'));
    if (!state.ghost) {
      panel.appendChild(button(state.siteMode === 'mobile' ? 'Request desktop site' : 'Request mobile site', function () {
        call('choose_site_mode', state.siteMode === 'mobile' ? 'desktop' : 'mobile');
      }));
    }
    panel.appendChild(text('p', 'Mobile requests change the user-agent; they do not emulate a phone screen or touch device.', 'lede'));
  }
  var language = document.createElement('select');
  language.className = 'ctl';
  language.setAttribute('aria-label', 'Translate page into');
  (state.translationLanguages || []).forEach(function (name) {
    var option = document.createElement('option');
    option.value = name; option.textContent = name; language.appendChild(option);
  });
  panel.appendChild(language);
  panel.appendChild(button('Translate page…', function () {
    if (window.confirm('Open Google Translate? The full page address, including query parameters that may contain private information, will be sent to Google. Only publicly accessible pages can be translated.')) {
      togglePanel(false); call('translate_page', language.value, true);
    }
  }));
  panel = section('ask');
  renderAsk(panel);
  panel = section('reminders');
  renderReminders(panel);
  panel = section('news');
  renderNews(panel);
  panel = section('mail');
  renderMailLab(panel);
  panel = section('accounts');
  renderAccounts(panel);
  panel = section('environments');
  panel.appendChild(text('h2', 'Browsing environments'));
  panel.appendChild(text('p', 'Each environment keeps its own cookies, logins and site data. '
    + 'A private window keeps none of it.', 'lede'));
  (state.notices || []).forEach(function (notice) {
    panel.appendChild(text('div', notice, 'notice'));
  });
  (state.environments || []).forEach(function (name) {
    panel.appendChild(environmentRow(name));
  });

  panel = section('security');
  panel.appendChild(text('h2', 'Security & privacy'));
  panel.appendChild(text('p', 'Website JavaScript controls document scripts in this environment. Changes apply on the next navigation: reload each open tab. Scripts already running on an existing page may continue until it reloads.', 'lede'));
  panel.appendChild(text('p', 'Disabling JavaScript can break websites and the home-page search. Use the address bar instead. Phormi page tools can still inject their own scripts. This setting does not block cookies, clear site data, or lock the browser.', 'lede'));
  if (state.scriptPolicyError) { panel.appendChild(text('p', state.scriptPolicyError, 'notice')); }
  if (!state.scriptControlAvailable) {
    panel.appendChild(text('p', 'This control requires the Windows WebView2 shell.', 'notice'));
  } else {
    panel.appendChild(text('p', 'Website JavaScript is ' + (state.websiteScripts ? 'enabled.' : 'disabled for future navigations.')
      + (state.ghost ? ' This private-window choice is not saved.' : ' This choice is saved for this environment.'), 'lede'));
    var scripts = button(state.websiteScripts ? 'Disable website JavaScript' : 'Enable website JavaScript', function () {
      call('set_website_scripts', !state.websiteScripts);
    });
    scripts.disabled = !!state.scriptPolicyError;
    panel.appendChild(scripts);
    panel.appendChild(text('h2', 'Clear website data'));
    panel.appendChild(text('p', 'Clear cookies, website storage and service workers for every site in this environment. This may sign you out; open pages can recreate data. Phormi history, downloads, saved passwords and the network disk cache are not cleared.', 'lede'));
    var clearSites = button(siteDataBusy ? 'Clearing website data…' : 'Clear website data…', function () {
      if (siteDataBusy || !api()) { return; }
      if (!window.confirm('Clear cookies and website storage for all sites in this environment? You may be signed out. Open pages may recreate data. This cannot be undone.')) { return; }
      siteDataBusy = true; siteDataResult = null; renderPanel();
      api().clear_site_data(true).then(function (result) {
        siteDataBusy = false; siteDataResult = result;
        say(result && result.message || 'Could not confirm site-data clearing.', !!(result && result.ok));
        if (panelOpen && !vpnView) { renderPanel(); }
      }).catch(function () {
        siteDataBusy = false; siteDataResult = {ok:false, message:'Could not confirm site-data clearing.'};
        say(siteDataResult.message, false); if (panelOpen && !vpnView) { renderPanel(); }
      });
    });
    clearSites.disabled = siteDataBusy;
    panel.appendChild(clearSites);
    if (siteDataResult) { panel.appendChild(text('p', siteDataResult.message, 'notice')); }
  }
  panel = section('settings');
  panel.appendChild(text('h2', 'Default browser'));
  panel.appendChild(text('p', 'Install Phormi using its Windows installer, then choose it in Windows Default apps for HTTP and HTTPS. Windows controls this choice.', 'lede'));
  panel.appendChild(button('Open Windows Default apps', function () { call('default_browser_settings'); }));
  panel.appendChild(text('h2', 'Appearance'));
  var theme = document.createElement('select'); theme.className = 'ctl';
  theme.setAttribute('aria-label', 'Application theme');
  [{value:'system', label:'Use Windows theme'}, {value:'light', label:'Light'}, {value:'dark', label:'Dark'}].forEach(function(choice) {
    var option = document.createElement('option'); option.value = choice.value; option.textContent = choice.label;
    option.selected = (state.theme || 'system') === choice.value; theme.appendChild(option);
  });
  theme.disabled = !!state.ghost;
  theme.addEventListener('change', function () { call('choose_theme', theme.value); });
  panel.appendChild(theme);
  panel.appendChild(text('p', state.ghost ? 'Private windows use your saved appearance.' : 'Applies to Phormi’s interface and new-tab page, not website colours.', 'lede'));
  panel.appendChild(searchRow());
  panel.appendChild(suggestionSettingsRow());
  panel = section('saved');
  renderCapsules(panel);
  panel.appendChild(text('h2', 'Saved pages'));
  if (!(state.quickAccess || []).length) {
    panel.appendChild(text('p', 'Use the star to save the current page.', 'lede'));
  }
  (state.quickAccess || []).forEach(function (url) {
    var saved = document.createElement('div');
    saved.className = 'row';
    var label = text('span', url, 'grow');
    saved.appendChild(label);
    var actions = document.createElement('div');
    actions.className = 'acts';
    actions.appendChild(button('Open', function () {
      var tab = activeTab();
      if (tab) { togglePanel(false); call('go', tab.id, url); }
    }));
    if (!state.ghost) {
      actions.appendChild(button('Remove', function () { call('remove_saved_page', url); }));
    }
    saved.appendChild(actions);
    panel.appendChild(saved);
  });

  panel.appendChild(text('h2', 'History'));
  if (state.ghost) {
    panel.appendChild(text('p', 'Private windows do not save history.', 'lede'));
  } else if (!(state.history || []).length) {
    panel.appendChild(text('p', 'No browsing history yet.', 'lede'));
  } else {
    panel.appendChild(button('Clear history', function () {
      if (window.confirm('Clear this environment’s browsing history?')) { call('clear_history'); }
    }));
    (state.history || []).forEach(function (url) {
      var row = document.createElement('div');
      row.className = 'row';
      row.appendChild(text('span', url, 'grow'));
      row.appendChild(button('Open', function () {
        var tab = activeTab();
        if (tab) { togglePanel(false); call('go', tab.id, url); }
      }));
      panel.appendChild(row);
    });
  }

  panel = el('section-settings');
  var ghost = document.createElement('div');
  ghost.className = 'row';
  var grow = document.createElement('div');
  grow.className = 'grow';
  grow.appendChild(text('strong', (state.badge || '') + ' Ghost \u2014 private window'));
  grow.appendChild(text('small', state.ghost
    ? 'This window is private. It forgets its directory when it closes and never stores a tab list.'
    : 'Opens in its own process, so it cannot touch this environment\u2019s cookies.'));
  if (!state.canHaveGhost) {
    grow.appendChild(text('span', state.ghostReason, 'why'));
  }
  ghost.appendChild(grow);
  var actions = document.createElement('div');
  actions.className = 'acts';
  if (state.canHaveGhost && !state.ghost) {
    actions.appendChild(button('Open private window', function () { call('ghost_window'); }));
  }
  ghost.appendChild(actions);
  panel.appendChild(ghost);

  var facts = document.createElement('div');
  facts.className = 'facts';
  facts.appendChild(text('b', 'Rendering through ' + (state.webview || 'the system webview')
    + (state.renderer ? ' (' + state.renderer + ')' : '') + '.'));
  facts.appendChild(text('span', 'Profile directory: '
    + (state.profileFolder || 'the webview default')));
  facts.appendChild(text('span', 'One window is one profile: a tab that belongs to another '
    + 'environment opens that environment\u2019s own window.'));
  panel.appendChild(facts);
  updateReminderBadge();
}

function suggestionSettingsRow() {
  var row = document.createElement('div');
  row.className = 'row';
  var description = document.createElement('div');
  description.className = 'grow';
  description.appendChild(text('strong', 'Online search suggestions'));
  description.appendChild(text('small', state.ghost
    ? 'Disabled in private windows. No private typing is sent for suggestions.'
    : 'When enabled, search-like text you type is sent to the selected search provider. Off by default.'));
  row.appendChild(description);
  if (!state.ghost) {
    row.appendChild(button(state.onlineSuggestions ? 'Turn off' : 'Turn on', function () {
      if (!state.onlineSuggestions && !window.confirm('Send search-like text you type to ' + state.searchEngine + ' for suggestions?')) { return; }
      call('set_online_suggestions', !state.onlineSuggestions);
    }));
  }
  return row;
}

function hideSuggestions(skipResize) {
  suggestionToken++;
  if (suggestionTimer) { clearTimeout(suggestionTimer); suggestionTimer = null; }
  if (!suggestionOpen) { return; }
  suggestionOpen = false;
  suggestionRows = [];
  suggestionIndex = -1;
  document.body.classList.remove('suggesting');
  el('address').setAttribute('aria-expanded', 'false');
  if (!skipResize) { resizePanel(panelOpen); }
}

function chooseSuggestion(row) {
  if (!row) { return; }
  var field = el('address');
  field.value = row.value;
  hideSuggestions(false);
  field.blur();
  go();
}

function paintSuggestions(rows, disclosure) {
  var box = el('suggestions');
  clear(box);
  suggestionRows = rows;
  suggestionIndex = -1;
  if (!rows.length && !disclosure) { hideSuggestions(false); return; }
  if (disclosure) { box.appendChild(text('p', disclosure, 'lede')); }
  rows.forEach(function (row, index) {
    var node = document.createElement('button');
    node.className = 'suggestion';
    node.setAttribute('role', 'option');
    node.appendChild(text('strong', row.value));
    node.appendChild(text('small', row.detail));
    node.addEventListener('mousedown', function (event) { event.preventDefault(); });
    node.addEventListener('click', function () { chooseSuggestion(suggestionRows[index]); });
    box.appendChild(node);
  });
  if (panelOpen) { panelOpen = false; document.body.classList.remove('panel-open'); }
  var needsResize = !suggestionOpen;
  suggestionOpen = true;
  document.body.classList.add('suggesting');
  el('address').setAttribute('aria-expanded', 'true');
  if (needsResize) { resizePanel(true); }
}

function updateSuggestions() {
  var query = el('address').value.trim();
  suggestionToken++;
  var token = suggestionToken;
  if (suggestionTimer) { clearTimeout(suggestionTimer); suggestionTimer = null; }
  if (!query) { hideSuggestions(false); return; }
  var seen = {};
  var local = [];
  function addLocal(url, detail) {
    var key = String(url).toLowerCase();
    if (key.indexOf(query.toLowerCase()) < 0 || seen[key]) { return; }
    seen[key] = true;
    local.push({value: url, detail: detail});
  }
  (state.quickAccess || []).forEach(function (url) { addLocal(url, 'Saved page'); });
  (state.history || []).forEach(function (url) { addLocal(url, 'History'); });
  var allowed = state.onlineSuggestions && !state.ghost && query.length >= 2 && query.length <= 100
    && query.toLowerCase() !== 'localhost' && !/[.\/:@\\?#\x00-\x1f\x7f]/.test(query)
    && ['Google', 'Bing', 'DuckDuckGo', 'YouTube'].indexOf(state.searchEngine) >= 0;
  var disclosure = allowed ? 'Online suggestions: typing is sent to ' + state.searchEngine + '.' : '';
  paintSuggestions(local.slice(0, allowed ? 4 : 8), disclosure);
  if (!allowed || !api()) { return; }
  suggestionTimer = setTimeout(function () {
    api().online_suggestions(query).then(function (response) {
      if (token !== suggestionToken || document.activeElement !== el('address') || !state.onlineSuggestions
          || !response || response.query !== query || response.provider !== state.searchEngine) { return; }
      var rows = local.slice(0, 4);
      var phrases = {};
      (response.items || []).forEach(function (value) {
        var key = String(value).toLowerCase();
        if (rows.length < 8 && !phrases[key]) {
          phrases[key] = true;
          rows.push({value: value, detail: 'Search suggestion · ' + response.provider});
        }
      });
      paintSuggestions(rows, disclosure);
    }).catch(function () { /* Local suggestions still work when the provider cannot be reached. */ });
  }, 350);
}

function paint() {
  document.body.classList.toggle('ghost', !!state.ghost);
  document.body.classList.toggle('native-frame', !!state.nativeFrame);
  document.body.classList.toggle('theme-dark', state.theme === 'dark');
  document.body.classList.toggle('theme-system', !state.theme || state.theme === 'system');
  var badge = el('badge');
  badge.textContent = (state.badge || '') + ' ' + state.environment;
  renderTabs();
  renderAddress();
  updateReminderBadge();
  var scrollArea = el('panel-content') || el('panel');
  var panelScroll = scrollArea.scrollTop;
  renderPanel();
  (el('panel-content') || el('panel')).scrollTop = panelScroll;
  var ghostButton = el('ghost');
  ghostButton.style.display = state.canHaveGhost && !state.ghost ? '' : 'none';
  // The same button maximises and restores, so it has to say which one it is about to do.
  el('maximize').title = state.maximized ? 'Restore' : 'Maximise';
}

function refresh() {
  if (!api()) { return Promise.resolve(); }
  return api().state().then(function (next) {
    if (next && typeof next === 'object') { state = next; paint(); }
  }).catch(function (error) {
    say('Phormi lost its bridge to the webview: ' + error, false);
  });
}

function togglePanel(force) {
  hideSuggestions(true);
  panelOpen = force === undefined ? !panelOpen : !!force;
  document.body.classList.toggle('panel-open', panelOpen);
  resizePanel(panelOpen);
  if (panelOpen) { loadTabPreviews(); }
}

function go() {
  var field = el('address');
  var tab = activeTab();
  if (!tab) { call('new_tab', field.value); return; }
  call('go', tab.id, field.value);
}

function boot() {
  var bootstrap = window.__PHORMI_BOOTSTRAP__;
  if (bootstrap && bootstrap.state && bootstrap.state.tabs) {
    state = bootstrap.state;
    paint();                       // a first paint that does not wait for the bridge
  }
  el('new').addEventListener('click', function () { call('new_tab'); });
  el('ghost').addEventListener('click', function () { call('ghost_window'); });
  el('environments').addEventListener('click', function () {
    if (vpnView) { vpnView = false; if (!panelOpen) { togglePanel(true); } renderPanel(); }
    else { togglePanel(); }
  });
  el('reminders-due').addEventListener('click', function () { vpnView = false; panelSection = 'reminders'; togglePanel(true); renderPanel(); updateReminderBadge(); });
  el('vpn').addEventListener('click', function () {
    if (panelOpen && vpnView) { togglePanel(false); return; }
    vpnView = true; if (!panelOpen) { togglePanel(true); } renderPanel(); loadVpn();
  });
  el('go').addEventListener('click', go);
  el('home').addEventListener('click', function () { call('home_page'); });
  ['back', 'forward', 'reload'].forEach(function(action) {
    el(action).addEventListener('click', function () { call('page_navigation', action); });
  });
  el('keep').addEventListener('click', function () { call('save_current_page'); });
  el('find').addEventListener('click', function () {
    var term = window.prompt('Find in this page');
    if (term) { call('find_in_page', term); }
  });
  el('minimize').addEventListener('click', function () { call('window_minimize'); });
  el('maximize').addEventListener('click', function () { call('window_maximize'); });
  el('quit').addEventListener('click', function () { call('quit_browser'); });
  var field = el('address');
  field.addEventListener('input', updateSuggestions);
  field.addEventListener('keydown', function (event) {
    if (suggestionOpen && (event.key === 'ArrowDown' || event.key === 'ArrowUp') && suggestionRows.length) {
      event.preventDefault();
      suggestionIndex = (suggestionIndex + (event.key === 'ArrowDown' ? 1 : -1) + suggestionRows.length) % suggestionRows.length;
      Array.prototype.forEach.call(el('suggestions').querySelectorAll('.suggestion'), function (node, index) {
        node.classList.toggle('selected', index === suggestionIndex);
      });
      return;
    }
    if (event.key === 'Enter') {
      event.preventDefault();
      if (suggestionOpen && suggestionIndex >= 0) { chooseSuggestion(suggestionRows[suggestionIndex]); }
      else { hideSuggestions(false); field.blur(); go(); }
    }
  });
  field.addEventListener('focus', function () { field.select(); });
  field.addEventListener('blur', function () { setTimeout(function () {
    if (document.activeElement !== field) { hideSuggestions(false); }
  }, 100); });
  document.addEventListener('keydown', function (event) {
    var key = (event.key || '').toLowerCase();
    var mod = event.ctrlKey || event.metaKey;
    if (event.key === 'Escape') { togglePanel(false); field.blur(); return; }
    if (mod && key === 't') { event.preventDefault(); call('new_tab'); }
    if (mod && key === 'w') {
      event.preventDefault();
      var tab = activeTab();
      if (tab) { call('close_selected_tab', tab.id); }
    }
    if (mod && key === 'l') { event.preventDefault(); field.focus(); }
    if (mod && event.shiftKey && key === 'n') { event.preventDefault(); call('ghost_window'); }
  });
  refresh();
  // A page's own title arrives after it loads, so the strip is re-read on a slow tick — never
  // while the address field has the keyboard, which would throw away what is being typed.
  setInterval(function () {
    updateReminderBadge();
    if (panelOpen) { pollDownloads(); }
    else if (document.activeElement !== field) { refresh(); }
  }, 1500);
}

window.addEventListener('pywebviewready', boot);
if (api()) { boot(); }
"""

_MARKUP = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Phormi</title>
<style>
__PALETTE__
__CSS__
</style>
</head>
<body>
<div id="bar">
 <div id="tab-row">
  <div id="tabs"></div>
  <button id="new" class="ctl" title="New tab (Ctrl+T)">+</button>
  <div id="badge">Default</div>
 </div>
 <div id="navigation-row">
  <button id="back" class="ctl" title="Back">&#8592;</button>
  <button id="forward" class="ctl" title="Forward">&#8594;</button>
  <button id="reload" class="ctl" title="Reload">&#8635;</button>
  <button id="home" class="ctl" title="Start page">&#8962;</button>
  <input id="address" type="text" spellcheck="false" autocomplete="off" aria-controls="suggestions" aria-expanded="false" aria-autocomplete="list"
         placeholder="Type an address, then press Enter">
  <button id="go" class="ctl primary" title="Go">Go</button>
  <button id="find" class="ctl" title="Find in page">Find</button>
  <button id="keep" class="ctl" title="Keep this page on the start page">&#9734;</button>
  <button id="ghost" class="ctl" title="Private window (Ctrl+Shift+N)">Ghost</button>
  <button id="reminders-due" class="ctl" title="Reminders ready for review" hidden>Reminders</button>
  <button id="vpn" class="ctl" title="Windows VPN">VPN</button>
  <button id="environments" class="ctl" title="Tabs, settings and environments">&#8943;</button>
  <span id="window-controls">
    <button id="minimize" class="win" title="Minimise">&#8211;</button>
    <button id="maximize" class="win" title="Maximise">&#9633;</button>
    <button id="quit" class="win" title="Close Phormi">&#10005;</button>
  </span>
 </div>
</div>
<div id="message"></div>
<div id="suggestions" role="listbox"></div>
<div id="panel"></div>
<script>window.__PHORMI_BOOTSTRAP__ = __BOOTSTRAP__;</script>
<script>
__JS__
</script>
</body>
</html>
"""


def chrome_html(session_state: dict | None = None) -> str:
    """The chrome bar's page, as one self-contained document.

    Substituted by token rather than by ``str.format`` or ``%``: a stylesheet and a script are
    mostly braces and percent signs, and a templating engine that has to escape them is a
    templating engine that will one day eat one.
    """
    bootstrap = json.dumps(
        {"version": "1.0", "brand": PALETTE, "state": session_state or {}},
        ensure_ascii=False,
    )
    return (
        _MARKUP.replace("__PALETTE__", _palette_block())
        .replace("__CSS__", _CSS_BODY + "\n" + dark_theme_css())
        .replace("__BOOTSTRAP__", bootstrap)
        .replace("__JS__", _JS)
    )
