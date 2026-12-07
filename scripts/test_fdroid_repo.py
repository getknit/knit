"""Unit tests for scripts/fdroid-repo.py's choice of APKs. Run: python3 -m unittest scripts/test_fdroid_repo.py"""

from __future__ import annotations

import importlib.util
import sys
import unittest
from pathlib import Path

_SPEC = importlib.util.spec_from_file_location("fdroid_repo", Path(__file__).with_name("fdroid-repo.py"))
fr = importlib.util.module_from_spec(_SPEC)
assert _SPEC.loader is not None
sys.modules[_SPEC.name] = fr  # @dataclass looks its module up while the class is built
_SPEC.loader.exec_module(fr)


def rel(version: str, *, draft: bool = False, slim: bool = True, prerelease: bool | None = None) -> dict:
    names = [f"knit-{version}.apk", f"knit-{version}.apk.sha256"]
    if slim and "-" not in version:
        names += [f"knit-{version}-slim.apk", f"knit-{version}-slim.apk.sha256"]
    return {
        "tag_name": f"v{version}",
        "draft": draft,
        "prerelease": ("-" in version) if prerelease is None else prerelease,
        "assets": [{"name": n, "size": 1000, "browser_download_url":
                    f"https://github.com/getknit/knit/releases/download/v{version}/{n}"} for n in names],
    }


class SelectTest(unittest.TestCase):
    def pick(self, *api: dict, keep: int = 3):
        return fr.select(fr.parse_releases(list(api)), keep)

    def test_full_holds_three_stables_and_the_pre_releases_above_them(self):
        current, sets = self.pick(rel("2.14.0-alpha.1"), rel("2.14.0-alpha.0"), rel("2.13.0"), rel("2.13.0-alpha.1"),
                                  rel("2.12.1"), rel("2.12.0"), rel("2.11.1"))
        self.assertEqual(current.version, "2.13.0")
        self.assertEqual([p.apk for p in sets["full"]], [
            "knit-2.14.0-alpha.1.apk", "knit-2.14.0-alpha.0.apk", "knit-2.13.0.apk", "knit-2.12.1.apk",
            "knit-2.12.0.apk"])
        self.assertEqual([p.apk for p in sets["slim"]], [
            "knit-2.13.0-slim.apk", "knit-2.12.1-slim.apk", "knit-2.12.0-slim.apk"])

    def test_a_pre_release_below_the_current_stable_is_left_out(self):
        # 2.13.0-alpha.1 sorts below 2.13.0: offering it would be a downgrade nobody can install.
        _, sets = self.pick(rel("2.13.0"), rel("2.13.0-alpha.1"), rel("2.12.1"))
        self.assertNotIn("knit-2.13.0-alpha.1.apk", [p.apk for p in sets["full"]])

    def test_a_hotfix_stays_current_beside_the_next_lines_alphas(self):
        # 2.13.1 ships while 2.14.0-alpha.1 is out: the hotfix is current, the alpha stays Beta above it.
        current, sets = self.pick(rel("2.14.0-alpha.1"), rel("2.13.1"), rel("2.13.0"))
        self.assertEqual(current.version, "2.13.1")
        self.assertEqual([p.release.prerelease for p in sets["full"]], [True, False, False])

    def test_pre_releases_are_capped(self):
        _, sets = self.pick(*(rel(f"2.14.0-alpha.{n}") for n in range(6)), rel("2.13.0"), keep=3)
        self.assertEqual([p.release.version for p in sets["full"] if p.release.prerelease],
                         ["2.14.0-alpha.5", "2.14.0-alpha.4", "2.14.0-alpha.3"])

    def test_drafts_never_reach_a_repo(self):
        current, sets = self.pick(rel("2.14.0", draft=True), rel("2.13.0"))
        self.assertEqual(current.version, "2.13.0")
        self.assertNotIn("knit-2.14.0.apk", [p.apk for p in sets["full"]])

    def test_releases_without_a_slim_apk_drop_out_of_slim_only(self):
        _, sets = self.pick(rel("2.13.0"), rel("2.10.0", slim=False))
        self.assertEqual([p.apk for p in sets["full"]], ["knit-2.13.0.apk", "knit-2.10.0.apk"])
        self.assertEqual([p.apk for p in sets["slim"]], ["knit-2.13.0-slim.apk"])

    def test_the_current_stable_must_have_its_slim_apk(self):
        with self.assertRaises(SystemExit):
            self.pick(rel("2.13.0", slim=False), rel("2.12.1"))

    def test_a_prerelease_flag_that_disagrees_with_the_version_is_refused(self):
        with self.assertRaises(SystemExit):
            self.pick(rel("2.13.0", prerelease=True))

    def test_tags_that_are_not_versions_are_ignored(self):
        current, _ = self.pick({"tag_name": "nightly", "draft": False, "prerelease": True, "assets": []},
                               rel("2.13.0"))
        self.assertEqual(current.version, "2.13.0")


class HostileApiTest(unittest.TestCase):
    """A hostile or tampered API answer is refused before anything is fetched (security-reviewer, 2026-12-07)."""

    def with_asset(self, **change) -> dict:
        r = rel("2.13.0")
        r["assets"][1].update(change)  # knit-2.13.0.apk.sha256
        return r

    def test_an_asset_url_off_github_releases_is_refused(self):
        for url in ("file:///proc/self/environ", "http://github.com/getknit/knit/releases/download/v2.13.0/x",
                    "https://evil.example/getknit/knit/releases/download/v2.13.0/knit-2.13.0.apk.sha256",
                    "https://github.com/someone/knit/releases/download/v2.13.0/knit-2.13.0.apk.sha256"):
            with self.subTest(url), self.assertRaises(SystemExit) as e:
                fr.parse_releases([self.with_asset(browser_download_url=url)])
            self.assertNotIn("environ", str(e.exception))

    def test_an_implausible_size_is_refused(self):
        for size in (0, -1, "1000", 401 * 1024 * 1024):
            with self.subTest(size), self.assertRaises(SystemExit):
                fr.parse_releases([self.with_asset(size=size)])

    def test_assets_that_are_not_apks_are_ignored(self):
        r = rel("2.13.0")
        r["assets"].append({"name": "mapping-2.13.0.txt.gz", "size": 1, "browser_download_url": "file:///etc/passwd"})
        [release] = fr.parse_releases([r])
        self.assertNotIn("mapping-2.13.0.txt.gz", release.assets)

    def test_a_tag_in_non_ascii_digits_is_not_a_version(self):
        lookalike = rel("2.13.0")
        lookalike["tag_name"] = "v\u0662.\u0661\u0663.\u0660"
        self.assertEqual(fr.parse_releases([lookalike]), [])

    def test_two_releases_with_one_versioncode_are_refused(self):
        twin = rel("2.13.0")
        twin["tag_name"] = "v2.13.00"
        twin["assets"] = []
        with self.assertRaises(SystemExit):
            fr.parse_releases([rel("2.13.0"), twin])


class CheckTagTest(unittest.TestCase):
    releases = fr.parse_releases([rel("2.14.0-alpha.1"), rel("2.14.0-alpha.0"), rel("2.13.0"), rel("2.12.1")])

    def test_the_newest_stable_and_the_newest_pre_release_may_run(self):
        fr.check_tag("v2.13.0", self.releases)
        fr.check_tag("v2.14.0-alpha.1", self.releases)

    def test_an_older_tag_is_refused(self):
        for tag in ("v2.12.1", "v2.14.0-alpha.0", "v2.15.0"):
            with self.subTest(tag), self.assertRaises(SystemExit):
                fr.check_tag(tag, self.releases)


if __name__ == "__main__":
    unittest.main()
