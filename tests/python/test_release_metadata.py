#!/usr/bin/env python3
"""Release manifest parity, metadata hygiene, and privacy regression guards.

Needs only Python 3 (stdlib unittest): no JDK, toolchain or network.
    python3 -m unittest discover -s tests/python -v
"""
import datetime
import json
import os
import re
import subprocess
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
REQUIRED_BUNDLE_KEYS = {
    "created_at",
    "description",
    "download_url",
    "signature_download_url",
    "version",
}


def _read_text(rel_path):
    with open(os.path.join(ROOT, rel_path), encoding="utf-8") as fh:
        return fh.read()


def _tracked_files():
    if os.path.isdir(os.path.join(ROOT, ".git")):
        out = subprocess.check_output(
            ["git", "-C", ROOT, "ls-files"], text=True, encoding="utf-8"
        )
        return [line.strip() for line in out.splitlines() if line.strip()]
    collected = []
    for dirpath, dirnames, filenames in os.walk(ROOT):
        dirnames[:] = [d for d in dirnames if d != ".git"]
        for name in filenames:
            collected.append(os.path.relpath(os.path.join(dirpath, name), ROOT))
    return collected


class ReleaseMetadataTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.bundle = json.loads(_read_text("patches-bundle.json"))
        cls.patch_list = json.loads(_read_text("patches-list.json"))
        cls.gradle_props = _read_text("gradle.properties")
        cls.updater_java = _read_text(
            "extensions/rambler-enhancements/src/main/java/dev/abotmaker/"
            "ramblerenhancements/RamblerAutoUpdater.java"
        )
        cls.runtime_test_java = _read_text(
            "extensions/rambler-enhancements/src/test/java/dev/abotmaker/"
            "ramblerenhancements/RamblerBanglaRuntimeTest.java"
        )

    def test_patches_bundle_schema_and_utc_timestamp(self):
        self.assertEqual(set(self.bundle.keys()), REQUIRED_BUNDLE_KEYS)
        ts = self.bundle["created_at"]
        self.assertRegex(ts, r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}$")
        datetime.datetime.fromisoformat(ts)
        self.assertTrue(str(self.bundle["description"]).strip())

    def test_version_parity_across_manifests_and_updater(self):
        gradle_m = re.search(r"^version\s*=\s*([^\s#]+)", self.gradle_props, re.M)
        self.assertIsNotNone(gradle_m, "version missing in gradle.properties")
        updater_m = re.search(
            r'CURRENT_VERSION\s*=\s*"([^"]+)"', self.updater_java
        )
        self.assertIsNotNone(updater_m, "CURRENT_VERSION missing in RamblerAutoUpdater.java")
        test_m = re.search(
            r'assertEquals\("([^"]+)",\s*RamblerAutoUpdater\.CURRENT_VERSION\)',
            self.runtime_test_java,
        )
        self.assertIsNotNone(test_m, "CURRENT_VERSION assertion missing in RamblerBanglaRuntimeTest.java")

        gradle_ver = gradle_m.group(1)
        bundle_ver = self.bundle["version"]
        list_ver = self.patch_list["version"]
        updater_ver = updater_m.group(1)
        test_ver = test_m.group(1)

        self.assertEqual(bundle_ver, gradle_ver)
        self.assertEqual(list_ver, gradle_ver)
        self.assertEqual(updater_ver, gradle_ver)
        self.assertEqual(test_ver, gradle_ver)

    def test_patches_bundle_download_url_matches_version(self):
        ver = self.bundle["version"]
        expected = (
            f"https://github.com/muhib-karim/Rambler-Bangla/releases/download/"
            f"v{ver}/patches-{ver}.mpp"
        )
        self.assertEqual(self.bundle["download_url"], expected)

    def test_patches_list_is_valid_non_empty_inventory(self):
        patches = self.patch_list.get("patches")
        self.assertIsInstance(patches, list)
        self.assertEqual(len(patches), 60)
        for idx, patch in enumerate(patches):
            self.assertTrue(str(patch.get("name", "")).strip(), f"patch[{idx}] empty name")
            self.assertTrue(
                str(patch.get("description", "")).strip(),
                f"patch[{idx}] ({patch.get('name')}) empty description",
            )

    def test_no_private_email_or_local_secrets_paths_in_tracked_files(self):
        forbidden = [
            re.compile("11" + "muhib"),
            re.compile("muhib" + r"\.karim@" + "gmail" + r"\.com"),
            re.compile("muhib@" + "gmail" + r"\.com"),
            re.compile("/root/" + r"\.dsh"),
            re.compile("/root/" + r"\.gemini"),
        ]
        hits = []
        for rel in _tracked_files():
            if rel == "tests/python/test_release_metadata.py":
                continue
            fp = os.path.join(ROOT, rel)
            if not os.path.isfile(fp) or os.path.getsize(fp) > 2_000_000:
                continue
            raw = open(fp, "rb").read()
            if b"\x00" in raw[:4096]:
                continue
            text = raw.decode("utf-8", "replace")
            for pat in forbidden:
                if pat.search(text):
                    hits.append(f"{rel} matched {pat.pattern}")
        self.assertEqual(hits, [], f"Forbidden sensitive matches: {hits}")

    def test_lexicon_script_has_no_hardcoded_workspace_path(self):
        script = _read_text("scripts/build_bangla_lexicon.py")
        self.assertNotIn("/root/" + "workspace", script)


if __name__ == "__main__":
    unittest.main()
