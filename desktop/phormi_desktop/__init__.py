"""Phormi for desktop: the same browser rules as the phone, on the operating system's webview.

The package is deliberately split so that everything that decides something is importable
without a windowing system, a webview, or a display:

``policy``    the rules shared with the Android app, held to ``tools/policy_vectors``.
``platform``  which webview the OS provided, and what it may be asked to do.
``storage``   where a profile's website data lives, and what may be deleted.
``session``   one process per profile: what this window is, and how another one is started.
``browser``   tabs, navigation and the environments screen, against an injectable backend.
``backend_pywebview``  the real pywebview adapter, imported only when a window is opened.
"""

__all__ = ["policy", "platform", "storage", "session", "browser"]
