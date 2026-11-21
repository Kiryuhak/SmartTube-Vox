#!/usr/bin/env python3
"""
Unit tests for VOX Release Validator (Track C).
"""

import os
import sys
import json
import unittest
from unittest import mock
import tempfile
import shutil

# Add parent directory to path to import validator
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from vox_release_validator import (
    validate_apk_file,
    validate_manifest,
    simulate_channel_promotion_and_rollback,
    run_validator,
    EXPECTED_PKG,
    EXPECTED_SIGNER
)

CANDIDATE_APK = r"C:\Dev\_vox_owner_private\staging-vox11-release-assets\SmartTube_vot_32.71-vox.11_2461014_universal_SIGNED.apk"
OUTPUT_REPORT_DIR = r"C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r6"

class TestVoxReleaseValidator(unittest.TestCase):

    def setUp(self):
        self.temp_dir = tempfile.mkdtemp()
        self.apk_sha256 = "890c7f94567c584e43a97a3a4ddb2657a4f8721dbe8fdae433bdf18e1b24aa74"
        self.apk_size = 67832239

        self.valid_stable_manifest = {
            "schemaVersion": 1,
            "channel": "stable",
            "versionName": "32.71-vox.11",
            "versionCode": 2461014,
            "packageName": EXPECTED_PKG,
            "releaseStatus": "published",
            "assets": [
                {
                    "name": "SmartTube_vot_32.71-vox.11_2461014_universal_SIGNED.apk",
                    "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.71-vox.11/SmartTube_vot_32.71-vox.11_2461014_universal_SIGNED.apk",
                    "sizeBytes": self.apk_size,
                    "sha256": self.apk_sha256,
                    "certificateSha256": EXPECTED_SIGNER,
                    "abi": "universal"
                }
            ],
            "changelog": ["VOX 11 Official Public Stable Release"]
        }

        self.valid_beta_manifest = {
            "schemaVersion": 1,
            "channel": "beta",
            "versionName": "32.75-vox.12-beta.1",
            "versionCode": 2462001,
            "packageName": EXPECTED_PKG,
            "releaseStatus": "published",
            "assets": [
                {
                    "name": "SmartTube_vot_32.75-vox.12-beta.1_2462001_universal_SIGNED.apk",
                    "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.75-vox.12-beta.1/SmartTube_vot_32.75-vox.12-beta.1_2462001_universal_SIGNED.apk",
                    "sizeBytes": 68000000,
                    "sha256": "aaaa1111222233334444555566667777888899990000aaaabbbbccccddddeeee",
                    "certificateSha256": EXPECTED_SIGNER,
                    "abi": "universal"
                }
            ],
            "changelog": ["VOX 12 Beta: Experimental features"]
        }

    def tearDown(self):
        shutil.rmtree(self.temp_dir, ignore_errors=True)

    def write_json(self, name, data):
        p = os.path.join(self.temp_dir, name)
        with open(p, "w", encoding="utf-8") as f:
            json.dump(data, f, indent=2)
        return p

    def test_candidate_apk_real_validation(self):
        if not os.path.exists(CANDIDATE_APK):
            self.skipTest(f"Candidate APK not found at {CANDIDATE_APK}")
        res = validate_apk_file(CANDIDATE_APK, EXPECTED_SIGNER)
        self.assertEqual(res["status"], "PASS")
        self.assertEqual(res["details"]["sha256"], self.apk_sha256)
        self.assertEqual(res["details"]["size_bytes"], self.apk_size)
        self.assertTrue(res["details"]["v1_scheme"])
        self.assertTrue(res["details"]["v2_scheme"])
        self.assertTrue(res["details"]["v3_scheme"])
        self.assertEqual(res["details"]["certificate_sha256"], EXPECTED_SIGNER)

    def test_valid_manifests_pass(self):
        sm_path = self.write_json("stable.json", self.valid_stable_manifest)
        bm_path = self.write_json("beta.json", self.valid_beta_manifest)

        fake_apk_info = {
            "status": "PASS",
            "details": {
                "sha256": self.apk_sha256,
                "size_bytes": self.apk_size
            }
        }
        res_sm = validate_manifest(sm_path, "stable", fake_apk_info, prev_version_code=2446032)
        self.assertEqual(res_sm["status"], "PASS")

        res_bm = validate_manifest(bm_path, "beta", None, prev_version_code=2461014)
        self.assertEqual(res_bm["status"], "PASS")

    def test_fail_closed_on_sha_mismatch(self):
        corrupt_manifest = dict(self.valid_stable_manifest)
        corrupt_manifest["assets"][0]["sha256"] = "ffff0000ffff0000ffff0000ffff0000ffff0000ffff0000ffff0000ffff0000"
        p = self.write_json("corrupt_sha.json", corrupt_manifest)

        fake_apk_info = {
            "status": "PASS",
            "details": {
                "sha256": self.apk_sha256,
                "size_bytes": self.apk_size
            }
        }
        res = validate_manifest(p, "stable", fake_apk_info)
        self.assertEqual(res["status"], "FAIL")
        self.assertIn("SHA-256 mismatch", res["error"])

    def test_fail_closed_on_package_mismatch(self):
        wrong_pkg = dict(self.valid_stable_manifest)
        wrong_pkg["packageName"] = "com.unauthorized.package"
        p = self.write_json("wrong_pkg.json", wrong_pkg)

        res = validate_manifest(p, "stable")
        self.assertEqual(res["status"], "FAIL")
        self.assertIn("Package mismatch", res["error"])

    def test_fail_closed_on_channel_leak(self):
        # Beta manifest submitted to stable validator
        p = self.write_json("beta_leak.json", self.valid_beta_manifest)
        res = validate_manifest(p, "stable")
        self.assertEqual(res["status"], "FAIL")
        self.assertIn("Channel leak", res["error"])

    def test_fail_closed_on_revoked_status(self):
        revoked = dict(self.valid_stable_manifest)
        revoked["releaseStatus"] = "revoked"
        p = self.write_json("revoked.json", revoked)

        res = validate_manifest(p, "stable")
        self.assertEqual(res["status"], "FAIL")
        self.assertIn("revoked", res["error"])

    def test_fail_closed_on_monotonicity_violation(self):
        p = self.write_json("stable.json", self.valid_stable_manifest)
        # previous code higher than manifest code 2461014
        res = validate_manifest(p, "stable", prev_version_code=2462000)
        self.assertEqual(res["status"], "FAIL")
        self.assertIn("Monotonicity violation", res["error"])

    def test_full_validator_dry_run_generates_report(self):
        sm_path = self.write_json("stable.json", self.valid_stable_manifest)
        bm_path = self.write_json("beta.json", self.valid_beta_manifest)

        legacy_manifest = {
            "32.71-vox.11-universal": {
                "version": "32.71-vox.11",
                "versionCode": 2461014,
                "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.71-vox.11/SmartTube_vot_32.71-vox.11_2461014_universal_SIGNED.apk"
            }
        }
        lm_path = self.write_json("smarttube_vox.json", legacy_manifest)

        report_path = os.path.join(OUTPUT_REPORT_DIR, "release_validator_report.json")
        res = run_validator(
            apk_path=CANDIDATE_APK if os.path.exists(CANDIDATE_APK) else None,
            stable_manifest=sm_path,
            beta_manifest=bm_path,
            legacy_manifest=lm_path,
            channel="stable",
            prev_code=2446032,
            out_json=report_path
        )
        self.assertEqual(res["overall_verdict"], "PASS")
        self.assertEqual(res["gates"]["stable_manifest"], "PASS")
        self.assertEqual(res["gates"]["beta_manifest"], "PASS")
        self.assertEqual(res["gates"]["legacy_manifest"], "PASS")
        self.assertEqual(res["gates"]["rollback_plan"], "PASS")
        self.assertTrue(os.path.exists(report_path))

    def test_empty_inputs_returns_blocked(self):
        res = run_validator()
        self.assertEqual(res["overall_verdict"], "BLOCKED")
        self.assertIn("error", res)

    def test_missing_apksigner_returns_blocked(self):
        with mock.patch("vox_release_validator.find_apksigner", return_value=None):
            res = validate_apk_file(CANDIDATE_APK)
            self.assertEqual(res["status"], "BLOCKED")
            self.assertIn("apksigner not found", res["error"])

    def test_corrupt_zip_apk_fails(self):
        corrupt_apk = os.path.join(self.temp_dir, "corrupt.apk")
        with open(corrupt_apk, "wb") as f:
            # write at least 12MB so it passes 10MB size check but fails ZIP check
            f.write(b"NOT_A_VALID_ZIP_ARCHIVE_DATA" * (500 * 1024))
        res = validate_apk_file(corrupt_apk, EXPECTED_SIGNER)
        self.assertEqual(res["status"], "FAIL")
        self.assertIn("ZIP integrity failure", res["error"])

    def test_size_mismatch_fails(self):
        m = dict(self.valid_stable_manifest)
        m["assets"][0]["sizeBytes"] = 12345
        p = self.write_json("size_mismatch.json", m)
        fake_apk_info = {
            "status": "PASS",
            "details": {
                "sha256": self.apk_sha256,
                "size_bytes": self.apk_size
            }
        }
        res = validate_manifest(p, "stable", fake_apk_info)
        self.assertEqual(res["status"], "FAIL")
        self.assertIn("size mismatch", res["error"].lower())

    def test_signer_mismatch_fails(self):
        if not os.path.exists(CANDIDATE_APK):
            self.skipTest(f"Candidate APK not found at {CANDIDATE_APK}")
        res = validate_apk_file(CANDIDATE_APK, expected_signer="11223344556677889900aabbccddeeff11223344556677889900aabbccddeeff")
        self.assertEqual(res["status"], "FAIL")
        self.assertIn("Certificate SHA-256 mismatch", res["error"])

    def test_untrusted_redirect_host_fails(self):
        bad_host = dict(self.valid_stable_manifest)
        bad_host["assets"][0]["downloadUrl"] = "https://phishing-domain.evil/app.apk"
        p = self.write_json("bad_host.json", bad_host)
        res = validate_manifest(p, "stable")
        self.assertEqual(res["status"], "FAIL")
        self.assertIn("disallowed downloadurl host", res["error"].lower())

    def test_empty_assets_fails(self):
        empty_assets = dict(self.valid_stable_manifest)
        empty_assets["assets"] = []
        p = self.write_json("empty_assets.json", empty_assets)
        res = validate_manifest(p, "stable")
        self.assertEqual(res["status"], "FAIL")
        self.assertIn("manifest contains no assets", res["error"].lower())

    def test_malformed_json_syntax_fails(self):
        bad_json_path = os.path.join(self.temp_dir, "bad_syntax.json")
        with open(bad_json_path, "w") as f:
            f.write("{ broken json syntax ...")
        res = validate_manifest(bad_json_path, "stable")
        self.assertEqual(res["status"], "FAIL")
        self.assertIn("invalid json", res["error"].lower())

if __name__ == "__main__":
    unittest.main()
