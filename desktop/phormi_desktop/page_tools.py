"""Fixed scripts for the unprivileged website view, never the toolbar view.

The returned text is untrusted and must be displayed using textContent. Actions check the
exact page URL in the same script that scrolls, preventing stale results from applying to
another document. User strings are JSON encoded; arbitrary scripts are never accepted.
"""
import json

POSITION = """(() => ({url: String(location.href), x: Math.max(0, window.scrollX), y: Math.max(0, window.scrollY)}))()"""
OUTLINE = """(() => ({url: String(location.href), headings: Array.from(document.querySelectorAll('h1,h2,h3,h4,h5,h6')).slice(0, 150).map((element, index) => ({index, level: Number(element.tagName.slice(1)), title: (element.innerText || element.textContent || '').replace(/\\s+/g, ' ').trim().slice(0, 200)})).filter(item => item.title)}))()"""


def scroll_position(url: str, x: int, y: int) -> str:
    return ("(() => {if (location.href !== " + json.dumps(url, ensure_ascii=True) +
            ") return false; window.scrollTo(" + str(int(x)) + "," + str(int(y)) + "); return true;})()")


def scroll_heading(url: str, index: int) -> str:
    return ("(() => {if (location.href !== " + json.dumps(url, ensure_ascii=True) +
            ") return false; const e = document.querySelectorAll('h1,h2,h3,h4,h5,h6')[" +
            str(int(index)) + "]; if (!e) return false; e.scrollIntoView({block:'start'}); return true;})()")


def print_page(url: str) -> str:
    return ("(() => {if (location.href !== " + json.dumps(url, ensure_ascii=True) +
            ") return false; window.print(); return true;})()")
