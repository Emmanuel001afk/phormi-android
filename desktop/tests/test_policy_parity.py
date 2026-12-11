"""The desktop policy, held to the table the Android app publishes.

``tools/policy_vectors/*.json`` is generated from the shipping Kotlin policies
(``PhormiEnvironmentPolicy``, ``PhormiGhostPolicy``, ``PhormiTabOverview``), so every case in it
is a decision the phone already makes. This suite asks the desktop for the same decision with
the same inputs. ``app/src/test/java/com/uong/phormi/PhormiDesktopParityTest.kt`` asks the
Kotlin originals the same questions in CI, which is what stops the file from going stale: change
one side and one of the two suites goes red.
"""

from __future__ import annotations

import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from phormi_desktop import policy  # noqa: E402

VECTORS = Path(__file__).resolve().parents[2] / "tools" / "policy_vectors"


def load(name: str) -> dict:
    with (VECTORS / name).open(encoding="utf-8") as handle:
        return json.load(handle)


class VectorFileTest(unittest.TestCase):
    """The vectors themselves: a truncated or hand-edited table must not pass quietly."""

    def test_the_tables_are_present_and_sized(self) -> None:
        environment = load("environment.json")
        ghost = load("ghost.json")
        search = load("search.json")
        navigation = load("navigation.json")
        self.assertEqual(
            {"countLabel", "deletePlan", "environments", "isManaged", "nameProblem", "newTabEnvironment", "normalize"},
            set(environment),
        )
        self.assertEqual(
            {"availability", "incomingUrl", "nextActiveIndex", "privateDataDirectory", "staleProfiles", "tabLabel"},
            set(ghost),
        )
        self.assertEqual({"browseUrl", "encode", "offeredNames", "searchDestination"}, set(search))
        self.assertEqual({"looksLikeHostName", "resolve"}, set(navigation))
        # Generous floors, not exact counts: the point is that a table cannot be emptied or
        # reduced to the cases that happen to pass.
        self.assertGreaterEqual(len(environment["newTabEnvironment"]), 400)
        self.assertGreaterEqual(len(environment["nameProblem"]), 60)
        self.assertGreaterEqual(len(ghost["privateDataDirectory"]), 50)
        self.assertGreaterEqual(sum(len(cases) for cases in environment.values()), 600)
        self.assertGreaterEqual(sum(len(cases) for cases in ghost.values()), 120)
        self.assertGreaterEqual(len(search["browseUrl"]), 200)
        self.assertGreaterEqual(len(search["searchDestination"]), 90)
        self.assertEqual(12, len(search["offeredNames"]))
        self.assertGreaterEqual(len(navigation["resolve"]), 40)
        self.assertEqual(len(navigation["resolve"]), len(navigation["looksLikeHostName"]))

    def test_non_ascii_queries_survived_the_jvm(self) -> None:
        """The generator ran on a JVM whose stdout had to be forced to UTF-8.

        A query that arrives as ``caf?`` instead of ``café`` still produces a plausible-looking
        expected value, so the corruption is invisible unless the input itself is checked. These
        two cases are the reason ``-Dstdout.encoding=UTF-8`` is part of regenerating the vectors.
        """
        search = load("search.json")
        queries = {case["query"] for case in search["encode"]}
        self.assertIn("café", queries)
        self.assertIn("🎉 party", queries)


class EnvironmentParityTest(unittest.TestCase):
    def setUp(self) -> None:
        self.vectors = load("environment.json")

    def test_normalize(self) -> None:
        for case in self.vectors["normalize"]:
            with self.subTest(name=case["name"]):
                self.assertEqual(case["expected"], policy.normalize(case["name"]))

    def test_is_managed(self) -> None:
        for case in self.vectors["isManaged"]:
            with self.subTest(name=case["name"]):
                self.assertEqual(case["expected"], policy.is_managed(case["name"]))

    def test_count_label(self) -> None:
        for case in self.vectors["countLabel"]:
            with self.subTest(count=case["count"]):
                self.assertEqual(case["expected"], policy.count_label(case["count"]))

    def test_environments(self) -> None:
        for case in self.vectors["environments"]:
            with self.subTest(raw=case["raw"], supported=case["supported"]):
                self.assertEqual(
                    case["expected"], policy.environments(case["raw"], case["supported"])
                )

    def test_new_tab_environment(self) -> None:
        for case in self.vectors["newTabEnvironment"]:
            with self.subTest(**{k: v for k, v in case.items() if k != "expected"}):
                self.assertEqual(
                    case["expected"],
                    policy.new_tab_environment(
                        case["requested"], case["standing"], case["opener"], case["ghost"]
                    ),
                )

    def test_name_problem(self) -> None:
        for case in self.vectors["nameProblem"]:
            with self.subTest(proposed=case["proposed"], existing=case["existing"]):
                self.assertEqual(
                    case["expected"], policy.name_problem(case["proposed"], case["existing"])
                )

    def test_delete_plan_and_refusal(self) -> None:
        for case in self.vectors["deletePlan"]:
            with self.subTest(name=case["name"], open_tabs=case["openTabCount"]):
                plan = policy.delete_plan(case["name"], case["openTabCount"])
                self.assertEqual(case["refusal"], plan.refusal)
                self.assertEqual(case["tabsToClose"], plan.tabs_to_close)
                self.assertEqual(case["warning"], plan.warning)
                self.assertEqual(case["action"], plan.action)
                self.assertEqual(
                    case["refusalOnly"], policy.refusal(case["name"], case["openTabCount"])
                )

    def test_a_delete_of_something_open_is_an_action_not_a_dead_end(self) -> None:
        """The rule the phone learned the hard way, restated here so it cannot be lost."""
        blocked = [case for case in self.vectors["deletePlan"] if case["refusal"] and case["action"]]
        self.assertEqual([], blocked, "a refused delete must not also offer an action")
        closable = [
            case
            for case in self.vectors["deletePlan"]
            if case["name"] == "Work" and case["openTabCount"] == 3
        ]
        self.assertEqual(1, len(closable))
        self.assertEqual("Close 3 tabs and delete", closable[0]["action"])
        self.assertEqual(3, closable[0]["tabsToClose"])


class GhostParityTest(unittest.TestCase):
    def setUp(self) -> None:
        self.vectors = load("ghost.json")

    def test_private_data_directory(self) -> None:
        for case in self.vectors["privateDataDirectory"]:
            with self.subTest(data_dir=case["dataDir"], suffix=case["suffix"]):
                self.assertEqual(
                    case["expected"], policy.private_data_directory(case["dataDir"], case["suffix"])
                )

    def test_only_this_app_suffix_is_ever_erasable(self) -> None:
        erasable = [
            case for case in self.vectors["privateDataDirectory"] if case["expected"] is not None
        ]
        self.assertTrue(erasable, "the table must contain the cases that are allowed")
        for case in erasable:
            self.assertTrue(
                case["expected"].endswith(f"/{policy.DATA_DIRECTORY_NAME}/{policy.DATA_SUFFIX}"),
                case["expected"],
            )

    def test_stale_profiles(self) -> None:
        for case in self.vectors["staleProfiles"]:
            with self.subTest(existing=case["existing"], restored=case["restored"]):
                self.assertEqual(
                    case["expected"], policy.stale_profiles(case["existing"], case["restored"])
                )

    def test_next_active_index(self) -> None:
        for case in self.vectors["nextActiveIndex"]:
            with self.subTest(closed=case["closedIndex"], remaining=case["remaining"]):
                self.assertEqual(
                    case["expected"], policy.next_active_index(case["closedIndex"], case["remaining"])
                )

    def test_incoming_url(self) -> None:
        for case in self.vectors["incomingUrl"]:
            with self.subTest(raw=case["raw"]):
                self.assertEqual(case["expected"], policy.incoming_url(case["raw"]))

    def test_tab_label(self) -> None:
        for case in self.vectors["tabLabel"]:
            with self.subTest(title=case["title"], address=case["address"], tab_id=case["id"]):
                self.assertEqual(
                    case["expected"], policy.tab_label(case["title"], case["address"], case["id"])
                )

    def test_availability_is_the_same_composition_of_two_answers(self) -> None:
        """The platform's question differs; the composition of its answer does not.

        On Android ``canOffer`` is an API level. Here it is which webview the operating system
        handed us (:mod:`phormi_desktop.platform`). Both feed the same two-part rule — the
        platform must be able to isolate storage, and the storage must actually be ready — and
        the vectors pin that rule rather than the platform's input to it.
        """
        for case in self.vectors["availability"]:
            platform_can = case["canOffer"]
            ready = case["storageReady"]
            with self.subTest(platform_can_isolate=platform_can, storage_ready=ready):
                self.assertEqual(case["canRun"], policy.can_run(platform_can, ready))
                self.assertEqual(platform_can, policy.can_offer(platform_can))
                reason = policy.blocked_reason(platform_can, ready)
                self.assertEqual(case["blocked"], reason is not None)
                if case["canRun"]:
                    self.assertIsNone(reason)
                else:
                    # Both refusals end with the same reassurance, because what the user most
                    # needs to hear is that being turned down cost them nothing.
                    self.assertTrue(reason)
                    self.assertIn("Nothing was erased and normal browsing is unchanged.", reason)

    def test_isolation_is_the_same_two_way_choice(self) -> None:
        """A finer mechanism when the webview has one, the coarser one otherwise."""
        kinds = {case["isolation"] for case in self.vectors["availability"]}
        self.assertEqual({"profile", "data-directory"}, kinds)
        self.assertEqual(policy.ISOLATION_IN_PRIVATE, policy.isolation(True))
        self.assertEqual(policy.ISOLATION_FOLDER, policy.isolation(False))
        # The Android strings and the desktop strings are different names for the same two
        # choices; the mapping is what has to hold.
        mapping = {"profile": policy.ISOLATION_IN_PRIVATE, "data-directory": policy.ISOLATION_FOLDER}
        for case in self.vectors["availability"]:
            self.assertEqual(
                case["isolation"] == "profile",
                policy.isolation(case["multiProfile"]) == mapping["profile"],
            )


class NavigationParityTest(unittest.TestCase):
    """What typed text means: the omnibox rule, case for case."""

    def setUp(self) -> None:
        self.vectors = load("navigation.json")

    def test_looks_like_host_name(self) -> None:
        for case in self.vectors["looksLikeHostName"]:
            with self.subTest(raw=case["raw"]):
                self.assertEqual(case["expected"], policy.looks_like_host_name(case["raw"]))

    def test_resolve(self) -> None:
        for case in self.vectors["resolve"]:
            with self.subTest(raw=case["raw"]):
                target = policy.resolve_navigation(case["raw"])
                self.assertEqual(case["kind"], target.kind if target else None)
                self.assertEqual(case["value"], target.value if target else None)

    def test_a_non_web_scheme_never_becomes_a_navigation(self) -> None:
        """The guarantee the rule exists for: only http and https can reach the webview.

        Asserted over the whole table rather than over a few chosen inputs, so a future case
        cannot sneak a scheme through.
        """
        for case in self.vectors["resolve"]:
            if case["kind"] != "ADDRESS":
                continue
            with self.subTest(raw=case["raw"]):
                scheme = case["value"].split("://", 1)[0].lower()
                self.assertIn(scheme, ("http", "https"))

    def test_the_strict_cases_that_a_dot_and_no_space_would_get_wrong(self) -> None:
        resolved = {case["raw"]: case for case in self.vectors["resolve"]}
        for raw, kind in (
            ("version 1.5", "SEARCH"),
            ("what.is", "ADDRESS"),
            ("192.168.0.1", "SEARCH"),
            ("-lead.com", "ADDRESS"),
            ("a..b", "SEARCH"),
            ("localhost:8080", "SEARCH"),
        ):
            with self.subTest(raw=raw):
                self.assertEqual(kind, resolved[raw]["kind"])

    def test_trimming_is_java_trimming_not_python_stripping(self) -> None:
        """A non-breaking space is whitespace to Python and not to Java, so the trim is written out."""
        resolved = {case["raw"]: case for case in self.vectors["resolve"]}
        self.assertEqual("ADDRESS", resolved["  example.com  "]["kind"])
        self.assertEqual("https://example.com", resolved["  example.com  "]["value"])
        self.assertFalse(policy.looks_like_host_name("caf\u00a0example.com"))
        self.assertTrue(policy.looks_like_host_name("  café.example  "))


if __name__ == "__main__":
    unittest.main()

class SearchParityTest(unittest.TestCase):
    """Where a typed query goes: the shared table, the shared fallback, the shared encoder."""

    def setUp(self) -> None:
        self.vectors = load("search.json")

    def test_offered_names(self) -> None:
        self.assertEqual(self.vectors["offeredNames"], policy.offered_names())

    def test_url_encode_matches_java(self) -> None:
        for case in self.vectors["encode"]:
            with self.subTest(query=case["query"]):
                self.assertEqual(case["expected"], policy.url_encode(case["query"]))

    def test_browse_url(self) -> None:
        for case in self.vectors["browseUrl"]:
            with self.subTest(provider=case["provider"], query=case["query"]):
                self.assertEqual(
                    case["expected"], policy.browse_url(case["provider"], case["query"])
                )

    def test_search_destination(self) -> None:
        for case in self.vectors["searchDestination"]:
            with self.subTest(provider=case["provider"], query=case["query"]):
                self.assertEqual(
                    case["expected"], policy.search_destination(case["provider"], case["query"])
                )

    def test_an_unknown_engine_falls_back_rather_than_going_nowhere(self) -> None:
        unknown = [
            case
            for case in self.vectors["searchDestination"]
            if case["provider"] == "Unknown Engine" and case["query"] == "hello world"
        ]
        self.assertEqual(1, len(unknown))
        self.assertEqual("https://www.google.com/search?q=hello+world", unknown[0]["expected"])
        self.assertEqual(unknown[0]["expected"], policy.search_destination("Unknown Engine", "hello world"))

    def test_a_blank_query_goes_nowhere_at_all(self) -> None:
        blanks = [case for case in self.vectors["searchDestination"] if case["expected"] == ""]
        self.assertTrue(blanks, "the table must contain the blank-query cases")
        for case in blanks:
            self.assertEqual("", case["query"].strip())

    def test_the_engine_is_matched_exactly_so_a_query_is_never_sent_somewhere_unpicked(self) -> None:
        """`` google `` is not ``Google``: the shared table does not fuzzy-match, and neither does this."""
        padded = [
            case
            for case in self.vectors["browseUrl"]
            if case["provider"] == " google " and case["query"] == "hello world"
        ]
        self.assertEqual(1, len(padded))
        self.assertIsNone(padded[0]["expected"])
        self.assertIsNone(policy.browse_url(" google ", "hello world"))
        # ...which is exactly why the destination rule trims the provider before it falls back.
        self.assertEqual(
            "https://www.google.com/search?q=hello+world",
            policy.search_destination(" google ", "hello world"),
        )
