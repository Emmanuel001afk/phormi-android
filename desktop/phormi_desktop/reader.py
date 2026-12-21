"""A local, reversible text-only reading view for an existing webpage.

This runs in the page's existing webview, never fetches the URL again and never copies
HTML or script into the view. It is a heuristic, not a full readability engine: pages
that draw their content in canvas or inside inaccessible frames may not yield text.
"""

TOGGLE_SCRIPT = r"""(function () {
  'use strict';
  var id = 'phormi-reader-view-root';
  var old = document.getElementById(id);
  if (old) { old.remove(); return 'closed'; }
  var source = document.querySelector('article, main, [role="main"]') || document.body;
  if (!source) { return 'empty'; }
  var copy = source.cloneNode(true);
  copy.querySelectorAll('script,style,noscript,nav,header,footer,aside,form,button,iframe,svg,canvas').forEach(function (n) { n.remove(); });
  var blocks = Array.from(copy.querySelectorAll('h1,h2,h3,h4,h5,h6,p,li,blockquote,pre'));
  var parts = blocks.filter(function (node) {
    return !node.parentElement.closest('li,blockquote,pre');
  }).map(function (node) { return (node.textContent || '').trim(); }).filter(Boolean);
  var content = (parts.length ? parts.join('\n\n') : (copy.textContent || '').trim()).slice(0, 200000);
  if (!content.trim()) { return 'empty'; }
  var host = document.createElement('div');
  host.id = id;
  host.style.cssText = 'all:initial;position:fixed;inset:0;z-index:2147483647;display:block;overflow:auto;background:#faf5e9;color:#192653;';
  var root = host.attachShadow({mode: 'open'});
  var style = document.createElement('style');
  style.textContent = ':host{font-family:Georgia,serif} main{max-width:760px;margin:auto;padding:28px 24px 80px;line-height:1.7} h1{font-size:2em;line-height:1.2} p{white-space:pre-wrap;overflow-wrap:anywhere;font-size:1.15em} button{font:600 15px system-ui;padding:9px 15px;border:1px solid #e4d9c3;border-radius:8px;background:#fffdf7;color:#192653;cursor:pointer;margin-right:8px}';
  root.appendChild(style);
  var main = document.createElement('main');
  main.setAttribute('aria-label', 'Reader view');
  var exit = document.createElement('button');
  exit.textContent = 'Exit reader view';
  exit.addEventListener('click', function () { host.remove(); });
  main.appendChild(exit);
  var title = document.createElement('h1');
  title.textContent = document.title || 'Reader view';
  main.appendChild(title);
  var text = document.createElement('p');
  text.textContent = content;
  main.appendChild(text);
  root.appendChild(main);
  document.documentElement.appendChild(host);
  exit.focus();
  return 'opened';
})()"""
