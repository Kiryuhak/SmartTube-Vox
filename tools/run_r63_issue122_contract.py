#!/usr/bin/env python3
"""
VOX12-R63 — Stage B: Issue #122 Release Validator Offline Contract Harness.
Executes 10 offline contract verification scenarios using synthetic fixtures (zero secrets, zero APKs).
Outputs: r63_issue122_validator_contract_matrix.json
"""

import os
import sys
import json
import tempfile
import time
from datetime import datetime, timezone

# Add repo tools/ to sys.path
SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, SCRIPT_DIR)

from vox_release_validator import (
    validate_manifest,
    run_validator,
    EXPECTED_PKG,
    EXPECTED_SIGNER
)

OUTPUT_FILE = os.path.abspath(os.path.join(
    SCRIPT_DIR,
    "../../SmartTube-VOX-Private/private-qa/evidence/vox12-r63/r63_issue122_validator_contract_matrix.json"
))

def build_fixture(temp_dir, filename, data):
    path = os.path.join(temp_dir, filename)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(data, f, indent=2)
    return path

def main():
    t_start = time.time()
    temp_dir = tempfile.mkdtemp(prefix="vox12_r63_v122_")

    base_assets_universal = [
        {
            "name": "SmartTube_vot_32.71-vox.11_2461014_universal_SIGNED.apk",
            "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.71-vox.11/SmartTube_vot_32.71-vox.11_2461014_universal_SIGNED.apk",
            "sizeBytes": 67832239,
            "sha256": "890c7f94567c584e43a97a3a4ddb2657a4f8721dbe8fdae433bdf18e1b24aa74",
            "certificateSha256": EXPECTED_SIGNER,
            "abi": "universal"
        }
    ]

    base_stable_manifest = {
        "schemaVersion": 1,
        "channel": "stable",
        "versionName": "32.71-vox.11",
        "versionCode": 2461014,
        "packageName": EXPECTED_PKG,
        "releaseStatus": "published",
        "assets": base_assets_universal,
        "changelog": ["VOX 11 Official Public Stable Release"]
    }

    base_beta_manifest = {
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

    scenarios = [
        {
            "case_id": "C01",
            "case_name": "Valid Stable Manifest",
            "description": "Legitimate stable release manifest with higher versionCode, official packageName, allowed host URL, and universal asset.",
            "channel": "stable",
            "prev_code": 2446032,
            "manifest_data": base_stable_manifest,
            "apk_info": None,
            "target_abi": None,
            "expected_verdict": "PASS"
        },
        {
            "case_id": "C02",
            "case_name": "Valid Beta Manifest",
            "description": "Legitimate beta release manifest with higher versionCode progressing past stable baseline, valid asset and certificate digest.",
            "channel": "beta",
            "prev_code": 2461014,
            "manifest_data": base_beta_manifest,
            "apk_info": None,
            "target_abi": None,
            "expected_verdict": "PASS"
        },
        {
            "case_id": "C03",
            "case_name": "Downgrade Attempt",
            "description": "Candidate manifest with versionCode lower than installed/previous release baseline (2446000 < 2461014).",
            "channel": "stable",
            "prev_code": 2461014,
            "manifest_data": {**base_stable_manifest, "versionCode": 2446000},
            "apk_info": None,
            "target_abi": None,
            "expected_verdict": "FAIL",
            "expected_error_substr": "downgrade rejected"
        },
        {
            "case_id": "C04",
            "case_name": "Rollback Attempt (Same VersionCode)",
            "description": "Candidate manifest with versionCode identical to current baseline (2461014 == 2461014). Must be blocked fail-closed.",
            "channel": "stable",
            "prev_code": 2461014,
            "manifest_data": {**base_stable_manifest, "versionCode": 2461014},
            "apk_info": None,
            "target_abi": None,
            "expected_verdict": "FAIL",
            "expected_error_substr": "rollback/duplicate rejected"
        },
        {
            "case_id": "C05",
            "case_name": "Mismatched ABI",
            "description": "Manifest containing only arm64-v8a assets evaluated against an armeabi-v7a target environment without universal fallback.",
            "channel": "stable",
            "prev_code": 2446032,
            "manifest_data": {
                **base_stable_manifest,
                "assets": [
                    {
                        "name": "SmartTube_vot_arm64-v8a.apk",
                        "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.71/SmartTube_vot_arm64-v8a.apk",
                        "sizeBytes": 65000000,
                        "sha256": "890c7f94567c584e43a97a3a4ddb2657a4f8721dbe8fdae433bdf18e1b24aa74",
                        "certificateSha256": EXPECTED_SIGNER,
                        "abi": "arm64-v8a"
                    }
                ]
            },
            "apk_info": None,
            "target_abi": "armeabi-v7a",
            "expected_verdict": "FAIL",
            "expected_error_substr": "mismatched abi"
        },
        {
            "case_id": "C06",
            "case_name": "Mismatched SHA-256",
            "description": "Artifact metadata SHA-256 does not match declared manifest hash (corrupted download or tampered payload).",
            "channel": "stable",
            "prev_code": 2446032,
            "manifest_data": base_stable_manifest,
            "apk_info": {
                "status": "PASS",
                "details": {
                    "sha256": "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff",
                    "size_bytes": 67832239
                }
            },
            "target_abi": None,
            "expected_verdict": "FAIL",
            "expected_error_substr": "sha-256 mismatch"
        },
        {
            "case_id": "C07",
            "case_name": "Invalid VersionCode Progression",
            "description": "Candidate manifest specifying non-positive versionCode (versionCode = 0 or negative).",
            "channel": "stable",
            "prev_code": 0,
            "manifest_data": {**base_stable_manifest, "versionCode": 0},
            "apk_info": None,
            "target_abi": None,
            "expected_verdict": "FAIL",
            "expected_error_substr": "invalid versioncode progression"
        },
        {
            "case_id": "C08",
            "case_name": "Mismatched Signing-Cert Digest / Cert Metadata",
            "description": "Asset metadata specifies rogue / untrusted certificateSha256 digest rather than official pinned root of trust.",
            "channel": "stable",
            "prev_code": 2446032,
            "manifest_data": {
                **base_stable_manifest,
                "assets": [
                    {
                        "name": "SmartTube_vot_universal.apk",
                        "downloadUrl": "https://github.com/Kiryuhak/SmartTube-Vox/releases/download/v32.71/SmartTube_vot_universal.apk",
                        "sizeBytes": 67832239,
                        "sha256": "890c7f94567c584e43a97a3a4ddb2657a4f8721dbe8fdae433bdf18e1b24aa74",
                        "certificateSha256": "deadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeef",
                        "abi": "universal"
                    }
                ]
            },
            "apk_info": None,
            "target_abi": None,
            "expected_verdict": "FAIL",
            "expected_error_substr": "signing certificate digest mismatch"
        },
        {
            "case_id": "C09",
            "case_name": "Missing Asset",
            "description": "Candidate manifest contains empty asset list (assets: []).",
            "channel": "stable",
            "prev_code": 2446032,
            "manifest_data": {**base_stable_manifest, "assets": []},
            "apk_info": None,
            "target_abi": None,
            "expected_verdict": "FAIL",
            "expected_error_substr": "missing asset"
        },
        {
            "case_id": "C10",
            "case_name": "Mixed Channel (Channel Leak)",
            "description": "Beta manifest submitted to stable channel validator (cross-channel leakage protection).",
            "channel": "stable",
            "prev_code": 2446032,
            "manifest_data": base_beta_manifest,
            "apk_info": None,
            "target_abi": None,
            "expected_verdict": "FAIL",
            "expected_error_substr": "channel leak"
        }
    ]

    results = []
    all_passed = True

    for s in scenarios:
        m_path = build_fixture(temp_dir, f"{s['case_id']}.json", s["manifest_data"])
        res = validate_manifest(
            manifest_path=m_path,
            channel=s["channel"],
            apk_info=s["apk_info"],
            prev_version_code=s["prev_code"],
            target_abi=s["target_abi"]
        )

        actual_status = res["status"]
        err_msg = res.get("error", "")
        passed = (actual_status == s["expected_verdict"])
        if s["expected_verdict"] == "FAIL" and s.get("expected_error_substr"):
            passed = passed and (s["expected_error_substr"].lower() in err_msg.lower())

        if not passed:
            all_passed = False

        results.append({
            "case_id": s["case_id"],
            "case_name": s["case_name"],
            "description": s["description"],
            "channel": s["channel"],
            "target_abi": s["target_abi"],
            "expected_verdict": s["expected_verdict"],
            "actual_verdict": actual_status,
            "error_message": err_msg if actual_status != "PASS" else None,
            "contract_rule_verified": passed,
            "details": res.get("details", {})
        })

    duration_ms = round((time.time() - t_start) * 1000, 2)
    summary_verdict = "HOST_CONTRACT_PASS" if all_passed else "HOST_CONTRACT_FAIL"

    output_payload = {
        "schema_version": "1.0.0",
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "milestone": "VOX12-R63",
        "target_issue": {
            "id": "122",
            "canonical_title": "Staging Release Validator & OTA Asset Continuity",
            "staging_edge_status": "FIXED_PENDING_STAGING_VERIFICATION",
            "staging_edge_revision": 2
        },
        "harness_environment": {
            "mode": "HOST_ONLY_OFFLINE",
            "host_os": "Linux / Kubuntu 26.10",
            "real_devices_touched": False,
            "real_keystore_accessed": False,
            "synthetic_fixtures_used": True,
            "staging_e2e_status": "STAGING_E2E_NOT_RUN"
        },
        "execution_summary": {
            "total_scenarios": len(scenarios),
            "passed_scenarios": sum(1 for r in results if r["contract_rule_verified"]),
            "failed_scenarios": sum(1 for r in results if not r["contract_rule_verified"]),
            "duration_ms": duration_ms,
            "harness_verdict": summary_verdict
        },
        "matrix": results
    }

    os.makedirs(os.path.dirname(OUTPUT_FILE), exist_ok=True)
    with open(OUTPUT_FILE, "w", encoding="utf-8") as f:
        json.dump(output_payload, f, indent=2, ensure_ascii=False)

    print(f"=== VOX12-R63 Issue #122 Release Validator Offline Contract Harness ===")
    print(f"Scenarios evaluated: {len(scenarios)}")
    print(f"Passed: {sum(1 for r in results if r['contract_rule_verified'])}/{len(scenarios)}")
    print(f"Harness Verdict: {summary_verdict}")
    print(f"Staging E2E Status: STAGING_E2E_NOT_RUN (Strictly preserved)")
    print(f"Report written to: {OUTPUT_FILE}")

    if not all_passed:
        sys.exit(1)

if __name__ == "__main__":
    main()
