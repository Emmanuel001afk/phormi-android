#!/usr/bin/env python3
"""Static guardrails for the one-tap desktop-site toggle.

This is intentionally source-only. It does not replace Gradle unit tests,
Android lint, or a device/emulator pass.
"""
from __future__ import annotations

from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/java/com/uong/phormi"
TESTS = ROOT / "app/src/test/java/com/uong/phormi"
errors: list[str] = []


def read(path: Path) -> str:
    try:
        return path.read_text(encoding="utf-8")
    except OSError as exc:
        errors.append(f"cannot read {path.relative_to(ROOT)}: {exc}")
        return ""


def require(text: str, needle: str, message: str) -> None:
    """Fail when a literal string is missing."""
    if needle not in text:
        errors.append(message)


def forbid(text: str, needle: str, message: str) -> None:
    """Fail when a literal string is present."""
    if needle in text:
        errors.append(message)


def require_re(text: str, pattern: str, message: str) -> None:
    """Fail when a regular expression does not match."""
    if not re.search(pattern, text):
        errors.append(message)


def forbid_re(text: str, pattern: str, message: str) -> None:
    """Fail when a regular expression matches."""
    if re.search(pattern, text):
        errors.append(message)


main = read(SRC / "MainActivity.kt")
policy = read(SRC / "PhormiDesktopMode.kt")
menu = read(SRC / "MenuActivity.kt")
settings = read(SRC / "PhormiBrowserSettingsActivity.kt")

match = re.search(r"private fun toggleDesktopMode\(\) \{.*?\n    \}\n\n    fun handleCentralHubCommand", main, re.S)
if not match:
    errors.append("cannot locate toggleDesktopMode()")
else:
    toggle = match.group(0)
    if "AlertDialog.Builder" in toggle or ".setItems(" in toggle:
        errors.append("Desktop site must be a direct toggle, not a scope chooser dialog")
    for token in ("setDesktopModeForHost(host, next)", "target.reload()", "Desktop site $state for $host"):
        if token not in toggle:
            errors.append(f"desktop toggle missing {token}")

# The layout is the whole point of the toggle. Chromium switches the author's viewport meta
# off for a desktop request (prefs.viewport_meta_enabled = !is_request_android_desktop_site),
# so a responsive page falls back to Chromium's own 980px layout and renders its desktop
# markup; Chromium did that because of exactly the complaint a phone-wide viewport causes -
# "from the user point of view it's just very frustrating when you click Request Desktop Site
# and the page reloads to exactly the same thing". WebView exposes no such switch, so the
# width is forced from a document-start script instead. A page-wide viewport of the phone's
# own width makes the desktop user agent and client hints buy nothing, and that regression
# must not be able to ship silently.
require(
    policy, "const val DESKTOP_LAYOUT_WIDTH = 980",
    "desktop pages must be laid out at Chrome's 980px width, not a phone width",
)
require(policy, "width=$DESKTOP_LAYOUT_WIDTH", "the viewport script must use that width")
# 1280px scaled into a 412px phone was unreadable once and pushed edge controls off-screen;
# readability is carried by overview scaling plus the user's text zoom instead.
forbid_re(policy, r"DESKTOP_LAYOUT_WIDTH = 1\d{3}", "the desktop layout width crept past 980px")
forbid_re(policy, r"width=1\d{3}", "the viewport must not hard-code a four-figure width")
require(policy, "user-scalable=yes", "zoom must stay available so the desktop width is readable")
require(policy, "maximum-scale=5", "zoom must be able to reach a readable size")
forbid(policy, "user-scalable=no", "a desktop page must not be locked against zooming")
require(
    policy, "MutationObserver",
    "pages that rewrite their own viewport must be held at the desktop width",
)
require(main, "registerDesktopViewport(webView)", "the desktop layout width must be forced")
require(
    main, "WebViewCompat.addDocumentStartJavaScript(",
    "the desktop layout width must be forced from document start, not after load",
)
require(
    main, "unregisterDesktopViewport(webView)",
    "a page switched back to mobile must get its own viewport again",
)
require(main, "loadWithOverviewMode = true", "desktop pages must be scaled to fit the screen")
forbid(main, "loadWithOverviewMode = !", "overview scaling must not be toggled off")
require(main, "setInitialScale(0)", "the browser must choose the fit-to-screen scale")
require(main, "settings.textZoom =", "text zoom is what makes a wide desktop layout readable")
require_re(
    main, r"setPlatformVersion\(PhormiDesktopMode\.platformVersion\(",
    "an empty platformVersion reads as a spoofed desktop user agent",
)
require(
    policy, "fun platformVersion(osVersion: String?)",
    "the Linux platformVersion client hint must be reported honestly",
)

for token in ("KEY_GLOBAL", "KEY_POLICY_DIRTY", "Use desktop sites by default"):
    if token not in settings:
        errors.append(f"Browser settings missing global desktop control: {token}")

# A per-site choice outlives the tab it was made in, so it has to be visible and undoable;
# the policy object owns the rows so the list cannot disagree with resolve().
require(settings, "Per-site choices", "Browser settings must list the per-site layout choices")
require(settings, "PhormiDesktopMode.siteExceptions(", "the list must come from the policy object")
require(settings, "PhormiDesktopMode.removeHost(", "a per-site choice must be removable")
require(policy, "data class SiteException(", "the policy owns the per-site choice rows")
require(policy, "fun siteExceptions(", "the policy owns the per-site choice list")
require(policy, "fun removeHost(", "the policy owns per-site choice removal")
choices = settings[settings.index("private fun writeSiteChoices("):]
choices = choices[:choices.index("\n    private fun ", 10)]
require(
    choices, "PhormiDesktopMode.KEY_POLICY_DIRTY",
    "removing a per-site choice must let open tabs re-resolve",
)
if "PhormiDesktopMode.KEY_POLICY_DIRTY" not in main or "applyDesktopModeToAllTabs(reloadLiveSites = true)" not in main:
    errors.append("MainActivity must reload live tabs after a global desktop-policy change")
if "PhormiDesktopMode.menuLabel(desktopEnabled)" not in menu:
    errors.append("menu must show the current desktop-site state")
if not (TESTS / "PhormiDesktopModeTest.kt").is_file():
    errors.append("missing PhormiDesktopModeTest.kt")

for workflow in (".github/workflows/code-quality.yml", ".github/workflows/build-apk.yml"):
    if "audit_desktop.py" not in read(ROOT / workflow):
        errors.append(f"{workflow} must run audit_desktop.py")

if errors:
    print("PHORMI DESKTOP AUDIT: FAIL")
    for error in errors:
        print(" -", error)
    sys.exit(1)
print("PHORMI DESKTOP AUDIT: PASS (direct toggle, 980px desktop layout, global setting, reload contract)")
