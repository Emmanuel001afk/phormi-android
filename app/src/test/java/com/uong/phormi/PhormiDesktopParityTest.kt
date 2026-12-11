package com.uong.phormi

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URLEncoder

/**
 * The desktop build's copy of these rules, held to the same table these objects produce.
 *
 * The JSON tables under `tools/policy_vectors` are generated *from this code* and consumed by
 * `desktop/tests/test_policy_parity.py`, which asks the Python port the same questions. That is
 * the whole mechanism: the file is not documentation, it is a contract with a second
 * implementation on the other end, and this suite is what stops it going stale. Change a rule
 * here without regenerating the vectors and this suite fails; regenerate them without changing
 * the Python port and the desktop suite fails.
 *
 * Regenerating is a Kotlin compile plus a run — the generator is the policy objects themselves,
 * printed as JSON — and it has to be run with `-Dstdout.encoding=UTF-8`, because a JVM whose
 * stdout is not UTF-8 turns the non-ASCII cases ("café", an emoji) into `?` and the corrupted
 * input still produces a plausible-looking expected value.
 */
class PhormiDesktopParityTest {

    // --- reading the vectors -----------------------------------------------------------

    private fun vectorFile(name: String): File {
        val relative = "tools/policy_vectors/$name.json"
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        throw AssertionError(
            "Cannot find $relative from ${File(".").absolutePath}. The desktop parity vectors " +
                "live in the repository root, so this test has to run from the project or the app module."
        )
    }

    private fun vectors(name: String): JSONObject =
        JSONObject(vectorFile(name).readText(Charsets.UTF_8))

    private fun cases(document: JSONObject, section: String): List<JSONObject> {
        val array: JSONArray = document.optJSONArray(section)
            ?: throw AssertionError("the $section table is missing from the vectors")
        return (0 until array.length()).map { array.getJSONObject(it) }
    }

    private fun stringOrNull(source: JSONObject, key: String): String? =
        if (source.isNull(key)) null else source.getString(key)

    private fun stringList(source: JSONObject, key: String): List<String?> {
        val array = source.getJSONArray(key)
        return (0 until array.length()).map { if (array.isNull(it)) null else array.getString(it) }
    }

    // --- the table itself is the size the generator produced ---------------------------

    @Test
    fun `the vector tables are all present and none has been trimmed`() {
        val environment = vectors("environment")
        val ghost = vectors("ghost")
        val search = vectors("search")
        val navigation = vectors("navigation")

        assertEquals(
            "the environment table lost or gained a section",
            setOf("countLabel", "deletePlan", "environments", "isManaged", "nameProblem", "newTabEnvironment", "normalize"),
            environment.keys().asSequence().toSet()
        )
        assertEquals(
            "the ghost table lost or gained a section",
            setOf("availability", "incomingUrl", "nextActiveIndex", "privateDataDirectory", "staleProfiles", "tabLabel"),
            ghost.keys().asSequence().toSet()
        )
        assertEquals(
            setOf("browseUrl", "encode", "offeredNames", "searchDestination"),
            search.keys().asSequence().toSet()
        )
        assertEquals(setOf("looksLikeHostName", "resolve"), navigation.keys().asSequence().toSet())

        // Floors rather than exact counts: the point is that a table cannot be reduced to the
        // handful of cases that happen to pass.
        assertTrue(cases(environment, "newTabEnvironment").size >= 400)
        assertTrue(cases(environment, "nameProblem").size >= 60)
        assertTrue(cases(environment, "deletePlan").size >= 20)
        assertTrue(cases(ghost, "privateDataDirectory").size >= 50)
        assertTrue(cases(ghost, "availability").size >= 20)
        assertTrue(cases(search, "browseUrl").size >= 200)
        assertTrue(cases(search, "searchDestination").size >= 90)
        assertTrue(cases(navigation, "resolve").size >= 40)
        assertEquals(cases(navigation, "resolve").size, cases(navigation, "looksLikeHostName").size)
        assertEquals(12, search.getJSONArray("offeredNames").length())
    }

    @Test
    fun `the non-ascii cases survived the generator's encoding`() {
        val queries = cases(vectors("search"), "encode").map { it.getString("query") }
        assertTrue("the accented query was corrupted to '?'", queries.contains("café"))
        assertTrue("the emoji query was corrupted to '?'", queries.contains("🎉 party"))
    }

    // --- PhormiEnvironmentPolicy and PhormiTabOverview ---------------------------------

    @Test
    fun `environment names normalize the way the desktop expects`() {
        for (case in cases(vectors("environment"), "normalize")) {
            val name = stringOrNull(case, "name")
            assertEquals(
                "normalize($name)",
                case.getString("expected"),
                PhormiEnvironmentPolicy.normalize(name)
            )
        }
        for (case in cases(vectors("environment"), "isManaged")) {
            assertEquals(
                "isManaged(${stringOrNull(case, "name")})",
                case.getBoolean("expected"),
                PhormiEnvironmentPolicy.isManaged(stringOrNull(case, "name"))
            )
        }
        for (case in cases(vectors("environment"), "countLabel")) {
            assertEquals(
                "countLabel(${case.getInt("count")})",
                case.getString("expected"),
                PhormiTabOverview.countLabel(case.getInt("count"))
            )
        }
    }

    @Test
    fun `the environment list and the new-tab rule match`() {
        for (case in cases(vectors("environment"), "environments")) {
            val raw = stringList(case, "raw")
            val expected = case.getJSONArray("expected")
            val actual = PhormiEnvironmentPolicy.environments(raw, case.getBoolean("supported"))
            assertEquals(
                "environments($raw, ${case.getBoolean("supported")})",
                (0 until expected.length()).map { expected.getString(it) },
                actual
            )
        }
        for (case in cases(vectors("environment"), "newTabEnvironment")) {
            assertEquals(
                "newTabEnvironment(${stringOrNull(case, "requested")}, " +
                    "${stringOrNull(case, "standing")}, ${stringOrNull(case, "opener")}, " +
                    "${case.getBoolean("ghost")})",
                case.getString("expected"),
                PhormiEnvironmentPolicy.newTabEnvironment(
                    requested = stringOrNull(case, "requested"),
                    standing = stringOrNull(case, "standing"),
                    opener = stringOrNull(case, "opener"),
                    ghost = case.getBoolean("ghost")
                )
            )
        }
    }

    @Test
    fun `a name that cannot be an environment is refused in the same words`() {
        for (case in cases(vectors("environment"), "nameProblem")) {
            val existing = case.getJSONArray("existing")
            val expected = stringOrNull(case, "expected")
            val actual = PhormiEnvironmentPolicy.nameProblem(
                stringOrNull(case, "proposed"),
                (0 until existing.length()).map { existing.getString(it) }
            )
            assertEquals("nameProblem(${stringOrNull(case, "proposed")})", expected, actual)
        }
    }

    @Test
    fun `a delete is priced the same way on both platforms`() {
        for (case in cases(vectors("environment"), "deletePlan")) {
            val name = stringOrNull(case, "name")
            val count = case.getInt("openTabCount")
            val plan = PhormiEnvironmentPolicy.deletePlan(name, count)
            assertEquals("deletePlan($name, $count).refusal", stringOrNull(case, "refusal"), plan.refusal)
            assertEquals("deletePlan($name, $count).tabsToClose", case.getInt("tabsToClose"), plan.tabsToClose)
            assertEquals("deletePlan($name, $count).warning", case.getString("warning"), plan.warning)
            assertEquals("deletePlan($name, $count).action", stringOrNull(case, "action"), plan.action)
            assertEquals("refusal($name, $count)", stringOrNull(case, "refusalOnly"),
                PhormiEnvironmentPolicy.refusal(name, count))
        }
    }

    // --- PhormiGhostPolicy -------------------------------------------------------------

    @Test
    fun `availability is the same composition of the platform answer and the storage answer`() {
        for (case in cases(vectors("ghost"), "availability")) {
            val sdk = case.getInt("sdkInt")
            val ready = case.getBoolean("storageReady")
            val multi = case.getBoolean("multiProfile")
            assertEquals("canOffer($sdk)", case.getBoolean("canOffer"), PhormiGhostPolicy.canOffer(sdk))
            assertEquals("canRun($sdk, $ready)", case.getBoolean("canRun"), PhormiGhostPolicy.canRun(sdk, ready))
            assertEquals("isolation($multi)", case.getString("isolation"), PhormiGhostPolicy.isolation(multi))
            assertEquals(
                "unavailableReason($sdk, $ready)",
                case.getBoolean("blocked"),
                PhormiGhostPolicy.unavailableReason(sdk, ready) != null
            )
        }
    }

    @Test
    fun `the private directory is only ever the one this app named`() {
        for (case in cases(vectors("ghost"), "privateDataDirectory")) {
            val dataDir = stringOrNull(case, "dataDir")
            val suffix = stringOrNull(case, "suffix")
            assertEquals(
                "privateDataDirectory($dataDir, $suffix)",
                stringOrNull(case, "expected"),
                PhormiGhostPolicy.privateDataDirectory(dataDir, suffix)
            )
        }
        val erasable = cases(vectors("ghost"), "privateDataDirectory")
            .mapNotNull { stringOrNull(it, "expected") }
        assertTrue("the table must still contain the cases that are allowed", erasable.isNotEmpty())
        for (path in erasable) {
            assertTrue(
                "$path is not inside the app's own webview directory",
                path.endsWith("/${PhormiGhostPolicy.DATA_DIRECTORY_NAME}/${PhormiGhostPolicy.DATA_SUFFIX}")
            )
        }
    }

    @Test
    fun `stale profiles, the next active tab, incoming targets and tab labels all match`() {
        for (case in cases(vectors("ghost"), "staleProfiles")) {
            val existing = case.getJSONArray("existing")
            val expected = case.getJSONArray("expected")
            assertEquals(
                "staleProfiles(${stringList(case, "existing")}, ${stringOrNull(case, "restored")})",
                (0 until expected.length()).map { expected.getString(it) },
                PhormiGhostPolicy.staleProfiles(
                    (0 until existing.length()).map { existing.getString(it) },
                    stringOrNull(case, "restored")
                )
            )
        }
        for (case in cases(vectors("ghost"), "nextActiveIndex")) {
            assertEquals(
                "nextActiveIndex(${case.getInt("closedIndex")}, ${case.getInt("remaining")})",
                case.getInt("expected"),
                PhormiGhostPolicy.nextActiveIndex(case.getInt("closedIndex"), case.getInt("remaining"))
            )
        }
        for (case in cases(vectors("ghost"), "incomingUrl")) {
            assertEquals(
                "incomingUrl(${stringOrNull(case, "raw")})",
                stringOrNull(case, "expected"),
                PhormiGhostPolicy.incomingUrl(stringOrNull(case, "raw"))
            )
        }
        for (case in cases(vectors("ghost"), "tabLabel")) {
            val title = case.getString("title")
            val address = case.getString("address")
            val id = case.getInt("id")
            assertEquals(
                "tabLabel($title, $address, $id)",
                case.getString("expected"),
                PhormiGhostPolicy.tabLabel(title, address, id)
            )
        }
    }

    // --- PhormiSearchProviders and the encoder -----------------------------------------

    @Test
    fun `the engine table is the one the desktop offers`() {
        val offered = vectors("search").getJSONArray("offeredNames")
        assertEquals(
            (0 until offered.length()).map { offered.getString(it) },
            PhormiSearchProviders.offeredNames
        )
        for (case in cases(vectors("search"), "browseUrl")) {
            val provider = stringOrNull(case, "provider").orEmpty()
            val query = case.getString("query")
            assertEquals(
                "browseUrl($provider, $query)",
                stringOrNull(case, "expected"),
                PhormiSearchProviders.browseUrl(provider, query)
            )
        }
    }

    @Test
    fun `a typed search goes where the user chose, with a fallback that is also the table's`() {
        for (case in cases(vectors("search"), "searchDestination")) {
            assertEquals(
                "searchDestination(${stringOrNull(case, "provider")}, ${case.getString("query")})",
                case.getString("expected"),
                PhormiGhostPolicy.searchDestination(stringOrNull(case, "provider"), case.getString("query"))
            )
        }
        val unknown = cases(vectors("search"), "searchDestination")
            .first { stringOrNull(it, "provider") == "Unknown Engine" && it.getString("query") == "hello world" }
        assertEquals(
            "an engine nobody knows must fall back, not go nowhere",
            "https://www.google.com/search?q=hello+world",
            PhormiGhostPolicy.searchDestination("Unknown Engine", "hello world")
        )
        assertEquals(stringOrNull(unknown, "expected"), PhormiGhostPolicy.searchDestination("Unknown Engine", "hello world"))
    }

    @Test
    fun `the desktop encoder is java's encoder`() {
        for (case in cases(vectors("search"), "encode")) {
            val query = case.getString("query")
            assertEquals(
                "URLEncoder.encode($query)",
                case.getString("expected"),
                URLEncoder.encode(query, "UTF-8")
            )
        }
    }

    // --- PhormiNavigation --------------------------------------------------------------

    @Test
    fun `the omnibox heuristic is the one the desktop ported`() {
        for (case in cases(vectors("navigation"), "looksLikeHostName")) {
            assertEquals(
                "looksLikeHostName(${case.getString("raw")})",
                case.getBoolean("expected"),
                PhormiNavigation.looksLikeHostName(case.getString("raw"))
            )
        }
        for (case in cases(vectors("navigation"), "resolve")) {
            val raw = case.getString("raw")
            val target = PhormiNavigation.resolve(raw)
            assertEquals("resolve($raw).kind", stringOrNull(case, "kind"), target?.kind?.name)
            assertEquals("resolve($raw).value", stringOrNull(case, "value"), target?.value)
        }
    }

    @Test
    fun `nothing but http and https can ever reach the webview`() {
        for (case in cases(vectors("navigation"), "resolve")) {
            if (stringOrNull(case, "kind") != "ADDRESS") continue
            val value = stringOrNull(case, "value")
            assertNotNull(value)
            val scheme = value!!.substringBefore("://").lowercase()
            assertTrue(
                "${case.getString("raw")} resolved to a $scheme: navigation",
                scheme == "http" || scheme == "https"
            )
        }
    }
}
