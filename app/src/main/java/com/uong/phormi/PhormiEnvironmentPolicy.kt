package com.uong.phormi


/**
 * Pure decision rules for named browsing environments.
 *
 * An environment is a named WebView profile with its own cookies, storage and site
 * logins, so one website can hold two different accounts at the same time. The
 * feature worked, but every answer about it was computed in the screen that needed
 * it, and the screens disagreed. These rules replace that:
 *
 * - **Which environments exist.** The environments screen and the in-browser chooser
 *   each built their own list. One trimmed profile names and pinned Default first;
 *   the other did neither, so a profile stored as `" Work "` sorted differently in
 *   the two places and Default landed in the middle of one list. [environments] is
 *   now the only list.
 * - **Which one you are in.** Nothing in the browser chrome said so, which is the
 *   dangerous half of a feature whose whole purpose is separate identities. [badge]
 *   is the single rule for that indicator, so the chrome and the tests read the same
 *   answer.
 * - **What may be deleted, and when.** Deleting an environment destroys its cookies
 *   and logins, so it is refused while tabs are still open in it ([refusal]), a name
 *   that cannot work is rejected before the WebView is asked ([nameProblem]), and the
 *   30-day cleanup only touches environments that are dated, idle and unprotected
 *   ([expired], [adoptMissing]).
 * - **A refusal that the user can act on is not a dead end.** "Close 2 tabs in Work
 *   first" was the whole answer, from a screen that cannot close a tab: the browser owns
 *   the WebViews and the session file. With new tabs quietly landing in the selected
 *   environment, the count refilled by itself and an environment could not be deleted at
 *   all. [deletePlan] turns the same rule into the action that satisfies it, and
 *   [platformFailure] keeps the platform's own refusal worded as the platform's.
 * - **Which environment a new tab opens in is the user's answer, not the last thing they
 *   tapped.** New tabs used to fall back to a sticky selection this screen set on a row
 *   tap - and set by itself when an environment was created - so one tap changed the
 *   identity of every tab the browser opened afterwards, from the + button, the start
 *   page, the menu and every link opened from a page. [newTabEnvironment] is the single
 *   rule now: an explicit request, then a standing choice the user made on purpose, then
 *   the environment of the tab this one was born from, then Default.
 *
 * Every function takes its facts as arguments and returns values, so the whole
 * feature is testable on a plain JVM without Robolectric or mocks.
 */
object PhormiEnvironmentPolicy {
    const val DEFAULT = "Default"
    const val GHOST = "Ghost"

    /** A named environment that has not been used for this long may be retired. */
    const val EXPIRY_DAYS = 30L

    /** Same glyph as the menu entry, so the badge reads as the feature it belongs to. */
    const val BADGE_GLYPH = "◎"

    /** Long enough for a real name, short enough to survive a phone-width pill. */
    const val MAX_NAME_LENGTH = 40

    /** Profile names become directory names below the WebView data dir. */
    private val FORBIDDEN_NAME_CHARS = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

    private const val MINUTE_MILLIS = 60_000L
    private const val HOUR_MILLIS = 60 * MINUTE_MILLIS
    private const val DAY_MILLIS = 24 * HOUR_MILLIS

    fun normalize(name: String?): String = name?.trim()?.takeIf { it.isNotBlank() } ?: DEFAULT

    fun isDefault(name: String?): Boolean = normalize(name) == DEFAULT

    fun isGhost(name: String?): Boolean = normalize(name).equals(GHOST, ignoreCase = true)

    /** Only a user-created named environment can be deleted or retired. */
    fun isManaged(name: String?): Boolean = !isDefault(name) && !isGhost(name)

    /**
     * The environments this browser offers, in one canonical order: Default first,
     * then every named environment alphabetically.
     *
     * `supported` is the MULTI_PROFILE feature check. Without it there is exactly one
     * environment, and pretending otherwise is how a chooser ends up offering a
     * selection that cannot be honoured.
     *
     * Ghost is excluded: it is not a choice, it is what a Ghost tab uses.
     */
    fun environments(raw: Collection<String?>, supported: Boolean): List<String> {
        if (!supported) return listOf(DEFAULT)
        val named = raw.map(::normalize).filter { it.isNotBlank() && !it.equals(GHOST, ignoreCase = true) }
        return (listOf(DEFAULT) + named)
            .distinct()
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { if (it == DEFAULT) "" else it })
    }

    /** One row of the environments screen: what it holds, and what may be done to it. */
    data class Row(
        val name: String,
        /** Tabs that would be reopened into this environment. */
        val tabCount: Int,
        /** True when this screen's address launcher opens in this environment. */
        val launcherTarget: Boolean,
        /** True when every new tab the browser opens uses this environment. */
        val newTabTarget: Boolean,
        val deletable: Boolean,
        /** Why Delete is unavailable; null when it is available. */
        val refusal: String?,
        /** One line under the name: open tabs, when it was last used, what it is chosen for. */
        val summary: String
    )

    /**
     * @param openTabs tabs per environment, keys already normalized
     * @param lastUsedMillis last-used stamp per environment; absent means never used
     * @param launcher the environment this screen's address launcher opens in
     * @param newTabs the environment the browser's new tabs open in, when the user set one
     */
    fun rows(
        names: List<String>,
        openTabs: Map<String, Int>,
        lastUsedMillis: Map<String, Long>,
        launcher: String?,
        newTabs: String?,
        now: Long
    ): List<Row> {
        val launched = normalize(launcher)
        val standing = normalize(newTabs)
        return names.map { name ->
            val count = openTabs.filter { normalize(it.key) == name }.values.sum()
            val why = refusal(name, count)
            Row(
                name = name,
                tabCount = count,
                launcherTarget = name == launched,
                newTabTarget = name == standing && isManaged(name),
                deletable = why == null,
                refusal = why,
                // What the environment is chosen for is part of the summary because both
                // choices outlive this screen, and nothing else on the row says so. The
                // standing one is named first: it is the choice that changes what the
                // browser does when this screen is not open.
                summary = summary(count, lastUsedMillis[name], now) +
                    (if (name == standing && isManaged(name)) " · new tabs open here" else "") +
                    (if (name == launched) " · the launcher opens here" else "")
            )
        }
    }

    /**
     * Why an environment may not be deleted, or null when it may.
     *
     * The open-tab check is the point of this function. WebView refuses to delete a
     * profile a live WebView is using, but only while that WebView exists: with the
     * browser backgrounded, a persisted tab still belongs to the environment and
     * would be restored into it. Counting persisted tabs catches that case instead of
     * reporting a platform failure the user cannot act on.
     */
    fun refusal(name: String?, openTabCount: Int): String? = when {
        isDefault(name) -> "The default environment always exists and cannot be deleted."
        isGhost(name) -> "Ghost is reserved for tabs that are forgotten when they close."
        openTabCount > 0 ->
            "Close ${PhormiTabOverview.countLabel(openTabCount)} in $name first, then delete it."
        else -> null
    }

    /** What deleting an environment takes, and what to say about it. */
    data class DeletePlan(
        /** Why it cannot be deleted at all; null when it can. */
        val refusal: String?,
        /** Tabs the browser has to close first; 0 when there are none to close. */
        val tabsToClose: Int,
        /** What the confirmation has to say the delete costs. */
        val warning: String,
        /** The action the confirmation offers, or null when there is nothing to offer. */
        val action: String?
    )

    /**
     * Whether a delete may happen, and what it takes.
     *
     * Built on [refusal] so the rule stays in one place. The difference is what happens
     * next: an environment that is Default or Ghost cannot be deleted and the answer is a
     * sentence, but an environment that merely has tabs open in it can be, and the answer
     * is the action that closes them. Asking the user to close tabs one at a time from a
     * screen that cannot see them - while the browser kept opening new ones in the same
     * environment - made deleting impossible in practice.
     */
    fun deletePlan(name: String?, openTabCount: Int): DeletePlan {
        val normalized = normalize(name)
        val blocked = if (isManaged(normalized)) null else refusal(normalized, 0)
        val count = if (blocked == null) openTabCount.coerceAtLeast(0) else 0
        // The tabs are named in the warning because they are part of what the delete does,
        // not a side effect of it: the user has to know the pages they had open go too.
        val tabsGo = if (count > 0) " Its ${PhormiTabOverview.countLabel(count)} close with it." else ""
        return DeletePlan(
            refusal = blocked,
            tabsToClose = count,
            warning = "This removes the cookies, saved logins and site data inside $normalized. " +
                "Websites in it will sign you out, and it cannot be undone." + tabsGo,
            action = when {
                blocked != null -> null
                count > 0 -> "Close ${PhormiTabOverview.countLabel(count)} and delete"
                else -> "Delete"
            }
        )
    }

    /**
     * What to say when the WebView itself would not let go of a profile.
     *
     * Kept apart from the rules above on purpose: this is the platform refusing, not this
     * browser, and the two need different answers. Blaming the WebView for a refusal that
     * came from the open-tab rule sent the user to close tabs that were already closed.
     */
    fun platformFailure(name: String?, supported: Boolean): String {
        val normalized = normalize(name)
        return if (!supported) {
            "This WebView cannot hold separate environments, so there is no $normalized profile to delete."
        } else {
            "Android's WebView still holds the $normalized profile. It is released when the " +
                "browser next starts, and $normalized can be deleted then."
        }
    }

    fun summary(tabCount: Int, lastUsedMillis: Long?, now: Long): String =
        PhormiTabOverview.countLabel(tabCount) + " · " + lastUsedLabel(lastUsedMillis, now)

    /** Relative last-used text, because a raw timestamp answers no question a user has. */
    fun lastUsedLabel(lastUsedMillis: Long?, now: Long): String {
        val stamp = lastUsedMillis ?: 0L
        if (stamp <= 0L) return "never used"
        val age = now - stamp
        // A stamp in the future means the clock moved; treat it as just used rather
        // than reporting a negative age.
        if (age < MINUTE_MILLIS) return "used just now"
        if (age < HOUR_MILLIS) return "used ${plural(age / MINUTE_MILLIS, "minute")} ago"
        if (age < DAY_MILLIS) return "used ${plural(age / HOUR_MILLIS, "hour")} ago"
        return "used ${plural(age / DAY_MILLIS, "day")} ago"
    }

    private fun plural(count: Long, word: String): String = "$count $word${if (count == 1L) "" else "s"}"

    /**
     * Which environment a new tab opens in.
     *
     * In order of how specific the intent is:
     *
     * 1. a Ghost tab, which is not a choice anyone can make for it;
     * 2. an explicit request - the environment a restored tab had, the one this screen's
     *    launcher named, the one a duplicated or split tab is continuing;
     * 3. a standing choice the user made on this screen for every new tab;
     * 4. the environment of the tab this one was born from, so a link opened from a page
     *    stays signed in as the page that offered it;
     * 5. Default.
     *
     * What is *not* here is the launcher target: choosing where this screen opens an
     * address used to decide where every new tab in the browser went, which is how a tab
     * came to be in an environment nobody had chosen for it.
     */
    fun newTabEnvironment(
        requested: String?,
        standing: String?,
        opener: String?,
        ghost: Boolean = false
    ): String = when {
        ghost -> GHOST
        !requested.isNullOrBlank() -> normalize(requested)
        !standing.isNullOrBlank() && isManaged(standing) -> normalize(standing)
        !opener.isNullOrBlank() -> normalize(opener)
        else -> DEFAULT
    }

    /** What the address bar shows about the identity the active tab is really using. */
    data class Badge(val text: String, val description: String, val visible: Boolean)

    private val HIDDEN_BADGE = Badge("", "", false)

    /**
     * The badge names a non-default environment and stays hidden for Default.
     *
     * Default is where nearly every tab lives, so a permanent "Default" pill would be
     * chrome noise the user learns to ignore - and the moment it changes to a real
     * name is exactly the moment it matters. Hidden also means "this WebView cannot
     * separate identities at all", which is true: nothing but Default can exist then.
     */
    fun badge(activeProfile: String?, supported: Boolean): Badge {
        val name = normalize(activeProfile)
        if (!supported || name == DEFAULT) return HIDDEN_BADGE
        return Badge(
            text = "$BADGE_GLYPH $name",
            description = "Browsing environment: $name. Tap to move this tab to another environment.",
            visible = true
        )
    }

    /**
     * Why a proposed environment name cannot be used, or null when it can.
     *
     * Checked before the WebView is asked, so a name that would collide, exceed the
     * pill, or land in a profile directory is rejected with a reason instead of
     * failing silently somewhere deeper.
     */
    fun nameProblem(proposed: String?, existing: Collection<String>): String? {
        val name = proposed?.trim().orEmpty()
        if (name.isEmpty()) return "Enter a name for the environment."
        if (name.length > MAX_NAME_LENGTH) return "Use $MAX_NAME_LENGTH characters or fewer."
        if (name.any { it in FORBIDDEN_NAME_CHARS || it.code < ' '.code }) {
            return "Avoid ${FORBIDDEN_NAME_CHARS.joinToString(" ")} in an environment name."
        }
        if (isDefault(name)) return "Choose a different name: every tab starts in the default environment."
        if (isGhost(name)) return "Ghost is reserved for tabs that are forgotten when they close."
        val clash = existing.firstOrNull { it.equals(name, ignoreCase = true) }
        // WebView profile names are case-sensitive, so "work" beside "Work" would be
        // two environments that no user can tell apart in a list.
        if (clash != null) return "An environment named $clash already exists."
        return null
    }

    /**
     * Named environments idle long enough to retire.
     *
     * Deliberately narrow: an environment must have a recorded last-used stamp older
     * than the cutoff, and must not be open in a tab. One that is never used is
     * protected here and dated by [adoptMissing] instead, so it cannot be deleted
     * merely for being new.
     */
    fun expired(
        names: List<String>,
        lastUsedMillis: Map<String, Long>,
        protectedNames: Collection<String>,
        now: Long,
        expiryDays: Long = EXPIRY_DAYS
    ): List<String> {
        val cutoff = now - expiryDays * DAY_MILLIS
        val safe = protectedNames.map(::normalize).toSet() + DEFAULT + GHOST
        return names.filter { name ->
            !safe.contains(name) && (lastUsedMillis[name] ?: 0L) in 1 until cutoff
        }
    }

    /**
     * Gives every managed environment a last-used stamp.
     *
     * The environments screen promises that inactive ones are removed after 30 days.
     * A profile with no stamp could never satisfy that promise, and profiles created
     * before creation stamped them - or by a path that forgot to - have none. Dating
     * them from the first time they are seen makes the promise true going forward
     * without deleting anything on the spot.
     */
    fun adoptMissing(names: List<String>, lastUsedMillis: Map<String, Long>, now: Long): Map<String, Long> {
        val updated = lastUsedMillis.toMutableMap()
        names.filter { isManaged(it) && (updated[it] ?: 0L) <= 0L }.forEach { updated[it] = now }
        return updated
    }

}
