package com.uong.phormi

import java.util.Locale

/**
 * Pure desktop-mode policy shared by navigation, tab restore, the menu and tests.
 *
 * There is a global default plus explicit per-host overrides in both directions:
 * a host can opt in while the global default is mobile, or opt out while the
 * global default is desktop. Host matching ignores a leading `www.` and case.
 */
object PhormiDesktopMode {
    const val KEY_GLOBAL = "desktop_mode_all"
    const val KEY_DESKTOP_HOSTS = "desktop_sites"
    const val KEY_MOBILE_HOSTS = "desktop_sites_off"
    const val KEY_POLICY_DIRTY = "desktop_policy_dirty"

    fun normalizeHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return null
        return host.lowercase(Locale.US).removePrefix("www.").takeIf { it.isNotBlank() }
    }

    fun resolve(
        url: String?,
        globalDesktop: Boolean,
        desktopHosts: Set<String>,
        mobileHosts: Set<String>
    ): Boolean {
        val host = normalizeHost(url) ?: return globalDesktop
        val normalizedDesktop = desktopHosts.map { it.lowercase(Locale.US).removePrefix("www.") }.toSet()
        val normalizedMobile = mobileHosts.map { it.lowercase(Locale.US).removePrefix("www.") }.toSet()
        if (host in normalizedMobile) return false
        if (host in normalizedDesktop) return true
        return globalDesktop
    }

    /** One website that keeps its own layout instead of following the global default. */
    data class SiteException(val host: String, val desktop: Boolean)

    /** How a stored host is compared: case-folded, `www.` dropped, no stray spaces. */
    private fun normalizeStoredHost(host: String): String =
        host.trim().lowercase(Locale.US).removePrefix("www.")

    /**
     * The stored per-site choices as display rows, sorted by host.
     *
     * Normalized exactly the way [resolve] reads them, and a host that somehow ended up in
     * both sets is listed once, as mobile - the list has to show what the browser will
     * actually do, not merely what the preferences happen to contain.
     */
    fun siteExceptions(desktopHosts: Set<String>, mobileHosts: Set<String>): List<SiteException> {
        val off = mobileHosts.map { normalizeStoredHost(it) }.filter { it.isNotBlank() }.toSet()
        val on = desktopHosts.map { normalizeStoredHost(it) }
            .filter { it.isNotBlank() && it !in off }.toSet()
        return (on.map { SiteException(it, true) } + off.map { SiteException(it, false) })
            .sortedBy { it.host }
    }

    /**
     * Drop a host's exception so it follows the global default again, returning the two
     * sets as they should be stored. Direction does not matter: an exception is an
     * exception whichever way it leans.
     */
    fun removeHost(
        host: String,
        desktopHosts: Set<String>,
        mobileHosts: Set<String>
    ): Pair<Set<String>, Set<String>> {
        val normalized = normalizeStoredHost(host)
        return desktopHosts.filterNot { normalizeStoredHost(it) == normalized }.toSet() to
            mobileHosts.filterNot { normalizeStoredHost(it) == normalized }.toSet()
    }

    fun toggleHost(
        host: String,
        enabled: Boolean,
        desktopHosts: Set<String>,
        mobileHosts: Set<String>
    ): Pair<Set<String>, Set<String>> {
        val normalized = normalizeStoredHost(host)
        val on = desktopHosts.toMutableSet()
        val off = mobileHosts.toMutableSet()
        if (enabled) {
            on += normalized
            off -= normalized
        } else {
            off += normalized
            on -= normalized
        }
        return on to off
    }

    /** Keep the mobile Chrome major version and the desktop platform tokens. */
    fun userAgent(defaultMobileUserAgent: String, enabled: Boolean): String {
        if (!enabled) return defaultMobileUserAgent
        val major = Regex("Chrome/(\\d+)").find(defaultMobileUserAgent)?.groupValues?.getOrNull(1) ?: "120"
        return PhormiBrowserChrome.sanitizeDesktopUserAgent(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
        )
    }

    /**
     * Whether "Desktop site" can act on this page at all: a real website, not a blank tab,
     * not a local page, and not Phormi Search's own renderer (which is mobile-first by
     * design). The menu row and the toggle share this, so the row can never offer a switch
     * that the toggle is about to refuse.
     */
    fun canToggle(url: String?, localHost: String? = null): Boolean {
        if (url.isNullOrBlank()) return false
        if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) return false
        val host = normalizeHost(url) ?: return false
        return localHost == null || host != localHost
    }

    fun menuLabel(enabled: Boolean): String =
        if (enabled) "▣  Desktop site · On" else "▣  Desktop site · Off"

    /**
     * The layout width a desktop page is given: the same 980px fallback Chrome uses.
     *
     * Chrome's "Request desktop site" switches the author's viewport meta off entirely
     * (`prefs.viewport_meta_enabled = !is_request_android_desktop_site`), so the page falls
     * back to the `min-width: 980px` in Chromium's own viewportAndroid.css and overview
     * scaling fits that to the screen. Chromium did this because of exactly the complaint a
     * phone-wide viewport causes: "from the user point of view it's just very frustrating
     * when you click Request Desktop Site and the page reloads to exactly the same thing".
     * A responsive site asking for `width=device-width` keeps its phone layout whatever the
     * user agent says, so the desktop user agent and client hints buy nothing on their own.
     *
     * WebView exposes no switch for the viewport meta, so the same result is reached from a
     * document-start script: the author tag is replaced, and a MutationObserver keeps it
     * replaced for pages that write their own viewport after load.
     */
    const val DESKTOP_LAYOUT_WIDTH = 980

    /**
     * Force the desktop layout width, and never let a page forbid zooming out of it.
     *
     * Readability is the browser's job, not the viewport's: overview scaling fits the 980px
     * layout to the screen, the user's text zoom still applies on top of it, and zoom stays
     * available (Chrome's "force enable zoom") even on pages that ask for a locked viewport.
     * Runs at document start where WebView supports it, and again after load where it does
     * not, so both paths end in the same layout.
     *
     * @param localHost a host Phormi renders itself, which stays mobile-first whatever the
     *   global default says. The script is installed once per WebView and outlives any
     *   single navigation, so it checks the page it is looking at instead of assuming.
     */
    fun desktopViewportScript(localHost: String? = null): String {
        val skipLocal = if (localHost.isNullOrBlank()) "" else
            "if ((location.hostname || '').toLowerCase() === '${localHost.lowercase(Locale.US)}') return;"
        return """
        (function(){
          $skipLocal
          var content = 'width=$DESKTOP_LAYOUT_WIDTH, user-scalable=yes, maximum-scale=5';
          function isViewport(node) {
            return !!node && node.nodeName === 'META' &&
              (node.getAttribute('name') || '').toLowerCase() === 'viewport';
          }
          function force(node) {
            if (isViewport(node) && node.getAttribute('content') !== content) {
              node.setAttribute('content', content);
            }
          }
          function apply() {
            var meta = document.querySelector ? document.querySelector('meta[name="viewport"]') : null;
            if (!meta) {
              var host = document.head || document.documentElement;
              if (!host) return;
              meta = document.createElement('meta');
              meta.setAttribute('name', 'viewport');
              host.appendChild(meta);
            }
            force(meta);
          }
          apply();
          try {
            var Observer = window.MutationObserver;
            if (Observer) {
              new Observer(function(records) {
                for (var i = 0; i < records.length; i++) {
                  force(records[i].target);
                  var added = records[i].addedNodes;
                  for (var j = 0; added && j < added.length; j++) force(added[j]);
                }
              }).observe(document, {
                childList: true, subtree: true, attributes: true,
                attributeFilter: ['content', 'name']
              });
            }
          } catch (e) {}
        })();
        """.trimIndent()
    }

    /**
     * The `platformVersion` client hint for a desktop session: the device's own kernel
     * version, shaped the way Chrome on Linux reports it.
     *
     * An empty string is a tell. A site that reads `navigator.userAgentData` would see
     * platform "Linux" with no version next to a desktop user agent, a combination no real
     * desktop Chrome produces, and device-detection libraries treat that as a spoofed
     * mobile browser and hand back the phone experience. The kernel version is the honest
     * value here: it is a Linux kernel, and it is the one this device is running.
     */
    fun platformVersion(osVersion: String?): String {
        val parts = osVersion.orEmpty().split(Regex("[^0-9]+")).filter { it.isNotEmpty() }.take(3)
        return when (parts.size) {
            0 -> ""
            1 -> parts[0] + ".0.0"
            2 -> parts[0] + "." + parts[1] + ".0"
            else -> parts[0] + "." + parts[1] + "." + parts[2]
        }
    }

    /**
     * A rotation fires onConfigurationChanged(orientation|screenSize); the WebView
     * keeps the old window width until the new layout pass. Reloading layouts is a
     * one-line reflow, not a page reload, so state, form values and video playback
     * survive turning the phone.
     */
    fun reflowScript(): String = """
        (function(){
          try { window.dispatchEvent(new Event('resize')); } catch (e) {}
          try {
            var vv = window.visualViewport;
            if (vv) vv.dispatchEvent(new Event('resize'));
            if (document.body) document.body.offsetWidth;
          } catch (e) {}
        })();
    """.trimIndent()
}
