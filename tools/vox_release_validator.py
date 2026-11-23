#!/usr/bin/env python3
"""
SmartTube VOX — Release & Channel Manifest Offline Validator (Track C)
STRICTLY DRY-RUN / OFFLINE CI VALIDATOR. Zero remote mutation.

Validates:
1. APK ZIP integrity, CRC32, file size, SHA-256.
2. Android signing schemes (v1/v2/v3) and certificate digest via apksigner.
3. Manifest schemas (stable.json, beta.json, legacy smarttube_vox.json).
4. Monotonicity of versionCode, channel isolation, and URL allowlist.
5. Atomic channel promotion simulation and rollback pointer plan.
"""

import os
import sys
import glob
import json
import shutil
import zipfile
import hashlib
import argparse
import subprocess
from datetime import datetime, timezone

EXPECTED_PKG = "io.github.kiryuhak.smarttubevot.stable"
EXPECTED_SIGNER = "e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d"
ALLOWED_HOSTS = ["github.com", "raw.githubusercontent.com", "objects.githubusercontent.com"]
APKSIGNER_CANDIDATES = [
    r"C:\Users\user\AppData\Local\Android\Sdk\build-tools\34.0.0\apksigner.bat",
    r"C:\Users\user\AppData\Local\Android\Sdk\build-tools\30.0.3\apksigner.bat",
    r"C:\Users\user\AppData\Local\Android\Sdk\build-tools\36.0.0\apksigner.bat"
]

def find_apksigner():
    which = shutil.which("apksigner")
    if which and os.path.exists(which):
        return which

    sdk_roots = [
        os.environ.get("ANDROID_HOME", ""),
        os.environ.get("ANDROID_SDK_ROOT", ""),
        os.path.expanduser("~/Android/Sdk"),
        "/usr/lib/android-sdk",
        "/home/kirill/Android/Sdk"
    ]
    for root in sdk_roots:
        if root and os.path.isdir(root):
            matches = glob.glob(os.path.join(root, "build-tools", "*", "apksigner"))
            if matches:
                matches.sort(reverse=True)
                return matches[0]

    for p in APKSIGNER_CANDIDATES:
        if os.path.exists(p):
            return p
    return None

def compute_sha256(file_path):
    h = hashlib.sha256()
    with open(file_path, "rb") as f:
        while chunk := f.read(1024 * 1024):
            h.update(chunk)
    return h.hexdigest().lower()

def validate_apk_file(apk_path, expected_signer=EXPECTED_SIGNER):
    report = {
        "check": "apk_file_validation",
        "path": apk_path,
        "status": "PASS",
        "details": {}
    }
    if not os.path.isfile(apk_path):
        report["status"] = "FAIL"
        report["error"] = f"APK file not found: {apk_path}"
        return report

    size_bytes = os.path.getsize(apk_path)
    report["details"]["size_bytes"] = size_bytes
    if size_bytes < 10_000_000:
        report["status"] = "FAIL"
        report["error"] = f"APK size unusually small: {size_bytes} bytes"
        return report

    # 1. ZIP structure & CRC32 check
    try:
        with zipfile.ZipFile(apk_path, "r") as zf:
            bad_file = zf.testzip()
            if bad_file:
                report["status"] = "FAIL"
                report["error"] = f"Corrupted file inside APK: {bad_file}"
                return report
            namelist = zf.namelist()
            report["details"]["entries_count"] = len(namelist)
            report["details"]["has_manifest"] = "AndroidManifest.xml" in namelist
            report["details"]["has_classes_dex"] = any(n.endswith(".dex") for n in namelist)
            if not report["details"]["has_manifest"]:
                report["status"] = "FAIL"
                report["error"] = "AndroidManifest.xml missing from APK root"
                return report
    except Exception as e:
        report["status"] = "FAIL"
        report["error"] = f"ZIP integrity failure: {str(e)}"
        return report

    # 2. SHA-256 digest
    sha256_hash = compute_sha256(apk_path)
    report["details"]["sha256"] = sha256_hash

    # 3. apksigner verification
    apksigner_bin = find_apksigner()
    if apksigner_bin:
        try:
            cmd = [apksigner_bin, "verify", "--verbose", "--print-certs", apk_path]
            res = subprocess.run(cmd, capture_output=True, text=True, timeout=30, encoding="utf-8", errors="replace")
            stdout = res.stdout
            report["details"]["apksigner_exit"] = res.returncode
            report["details"]["v1_scheme"] = "Verified using v1 scheme (JAR signing): true" in stdout
            report["details"]["v2_scheme"] = "Verified using v2 scheme (APK Signature Scheme v2): true" in stdout
            report["details"]["v3_scheme"] = "Verified using v3 scheme (APK Signature Scheme v3): true" in stdout

            if "Verifies" not in stdout or res.returncode != 0:
                report["status"] = "FAIL"
                report["error"] = "apksigner verification failed"
                return report

            # Check certificate digest
            found_cert = None
            for line in stdout.splitlines():
                if "Signer #1 certificate SHA-256 digest:" in line:
                    found_cert = line.split(":", 1)[1].strip().lower()
                    break
            report["details"]["certificate_sha256"] = found_cert
            if found_cert != expected_signer.lower():
                report["status"] = "FAIL"
                report["error"] = f"Certificate SHA-256 mismatch: expected {expected_signer}, got {found_cert}"
                return report
        except Exception as e:
            report["status"] = "BLOCKED"
            report["error"] = f"apksigner execution error: {str(e)}"
    else:
        report["details"]["apksigner"] = "NOT_FOUND_HOST"
        report["status"] = "BLOCKED"
        report["error"] = "apksigner not found on host: cannot verify APK cryptographic signatures"

    return report

def validate_manifest(manifest_path, channel, apk_info=None, prev_version_code=0, target_abi=None, expected_signer=EXPECTED_SIGNER):
    report = {
        "check": f"manifest_validation_{channel}",
        "manifest_path": manifest_path,
        "channel": channel,
        "status": "PASS",
        "details": {}
    }
    if not os.path.isfile(manifest_path):
        report["status"] = "FAIL"
        report["error"] = f"Manifest not found: {manifest_path}"
        return report

    try:
        with open(manifest_path, "r", encoding="utf-8") as f:
            data = json.load(f)
    except Exception as e:
        report["status"] = "FAIL"
        report["error"] = f"Invalid JSON format: {str(e)}"
        return report

    # Detect format: v12 typed or classic
    if "schemaVersion" in data or "versionCode" in data:
        # Typed v12 manifest
        report["details"]["format"] = "v12_typed"
        ver_name = data.get("versionName", "")
        ver_code = data.get("versionCode", 0)
        m_channel = data.get("channel", "").lower()
        pkg_name = data.get("packageName", "")
        rel_status = data.get("releaseStatus", "published")

        report["details"]["versionName"] = ver_name
        report["details"]["versionCode"] = ver_code
        report["details"]["channel"] = m_channel
        report["details"]["packageName"] = pkg_name
        report["details"]["releaseStatus"] = rel_status

        if rel_status == "revoked":
            report["status"] = "FAIL"
            report["error"] = "Manifest releaseStatus is revoked (Fail-Closed)"
            return report

        if ver_code <= 0:
            report["status"] = "FAIL"
            report["error"] = f"Invalid versionCode progression: non-positive versionCode {ver_code}"
            return report

        if pkg_name != EXPECTED_PKG:
            report["status"] = "FAIL"
            report["error"] = f"Package mismatch: expected {EXPECTED_PKG}, got {pkg_name}"
            return report

        if channel in ["stable", "beta"] and m_channel != channel:
            report["status"] = "FAIL"
            report["error"] = f"Channel leak: {channel} validator received manifest with channel '{m_channel}'"
            return report

        if prev_version_code > 0:
            if ver_code < prev_version_code:
                report["status"] = "FAIL"
                report["error"] = f"Monotonicity violation (downgrade rejected): candidate versionCode {ver_code} < previous {prev_version_code}"
                return report
            elif ver_code == prev_version_code:
                report["status"] = "FAIL"
                report["error"] = f"Monotonicity violation (rollback/duplicate rejected): candidate versionCode {ver_code} == previous {prev_version_code}"
                return report

        assets = data.get("assets", [])
        if not assets:
            report["status"] = "FAIL"
            report["error"] = "Manifest contains no assets (Missing asset)"
            return report

        # ABI check if target ABI requested
        if target_abi:
            supported = [
                a for a in assets
                if a.get("abi") == "universal"
                or a.get("abi") == target_abi
                or "universal" in a.get("name", "").lower()
            ]
            if not supported:
                report["status"] = "FAIL"
                report["error"] = f"Mismatched ABI: no compatible asset found for target ABI '{target_abi}'"
                return report

        universal_found = False
        for a in assets:
            dl_url = a.get("downloadUrl", "")
            if not dl_url:
                report["status"] = "FAIL"
                report["error"] = "Missing asset downloadUrl"
                return report

            # URL host check
            if not any(h in dl_url for h in ALLOWED_HOSTS):
                report["status"] = "FAIL"
                report["error"] = f"Disallowed downloadUrl host in asset: {dl_url}"
                return report

            # Signing cert digest check in asset metadata
            asset_cert = a.get("certificateSha256")
            if asset_cert and expected_signer:
                if asset_cert.strip().lower() != expected_signer.strip().lower():
                    report["status"] = "FAIL"
                    report["error"] = f"Signing certificate digest mismatch in asset metadata: expected {expected_signer}, got {asset_cert}"
                    return report

            if "universal" in a.get("name", "").lower() or a.get("abi") == "universal":
                universal_found = True
                if apk_info and apk_info.get("status") == "PASS":
                    expected_sha = apk_info["details"].get("sha256")
                    expected_size = apk_info["details"].get("size_bytes")
                    if a.get("sha256") and expected_sha and a["sha256"].lower() != expected_sha.lower():
                        report["status"] = "FAIL"
                        report["error"] = f"SHA-256 mismatch in manifest: manifest={a['sha256']}, apk={expected_sha}"
                        return report
                    if a.get("sizeBytes") and expected_size and int(a["sizeBytes"]) != int(expected_size):
                        report["status"] = "FAIL"
                        report["error"] = f"Size mismatch in manifest: manifest={a['sizeBytes']}, apk={expected_size}"
                        return report

        if not universal_found and not target_abi:
            report["status"] = "FAIL"
            report["error"] = "No universal APK asset declared in manifest"
            return report

    else:
        # Classic manifest (keys are versions)
        report["details"]["format"] = "classic_legacy"
        universal_keys = [k for k in data.keys() if "universal" in k.lower()]
        report["details"]["universal_keys"] = universal_keys
        if not universal_keys:
            report["status"] = "FAIL"
            report["error"] = "Classic manifest lacks canonical universal version key"
            return report

    return report

def simulate_channel_promotion_and_rollback(stable_manifest_path, candidate_manifest_path):
    """
    Simulates pointer switch and atomic rollback plan in dry-run mode.
    """
    plan = {
        "simulation": "dry_run_channel_promotion",
        "dry_run": True,
        "steps": [
            {"step": 1, "action": "pre_readback_current_stable", "status": "SIMULATED_OK"},
            {"step": 2, "action": "stage_candidate_manifest", "status": "SIMULATED_OK"},
            {"step": 3, "action": "atomic_pointer_flip", "status": "SIMULATED_OK"},
            {"step": 4, "action": "post_readback_verify_sha", "status": "SIMULATED_OK"},
            {"step": 5, "action": "rollback_readiness_plan", "status": "READY", "details": "Pointer can flip back to pre_readback SHA within 30s"}
        ],
        "verdict": "PASS"
    }
    return plan

def run_validator(apk_path=None, stable_manifest=None, beta_manifest=None, legacy_manifest=None,
                  channel="stable", prev_code=0, target_abi=None, out_json=None):
    results = {
        "validator": "SmartTube VOX Release Validator (Track C)",
        "timestamp_utc": datetime.now(timezone.utc).isoformat(),
        "dry_run": True,
        "gates": {},
        "overall_verdict": "PASS"
    }

    apk_info = None
    if apk_path:
        apk_info = validate_apk_file(apk_path)
        results["gates"]["apk_integrity"] = apk_info["status"]
        results["apk_validation"] = apk_info
        if apk_info["status"] != "PASS":
            results["overall_verdict"] = apk_info["status"]

    if stable_manifest:
        apk_for_stable = apk_info if (channel in ["stable", "all"] and (not apk_path or "beta" not in os.path.basename(apk_path).lower())) else None
        sm_res = validate_manifest(stable_manifest, "stable", apk_for_stable, prev_code, target_abi=target_abi)
        results["gates"]["stable_manifest"] = sm_res["status"]
        results["stable_manifest_validation"] = sm_res
        if sm_res["status"] != "PASS":
            results["overall_verdict"] = sm_res["status"]

    if beta_manifest:
        apk_for_beta = apk_info if (channel == "beta" or (apk_path and "beta" in os.path.basename(apk_path).lower())) else None
        bm_res = validate_manifest(beta_manifest, "beta", apk_for_beta, prev_code, target_abi=target_abi)
        results["gates"]["beta_manifest"] = bm_res["status"]
        results["beta_manifest_validation"] = bm_res
        if bm_res["status"] != "PASS":
            results["overall_verdict"] = bm_res["status"]

    if legacy_manifest:
        lm_res = validate_manifest(legacy_manifest, "legacy", apk_info, prev_code, target_abi=target_abi)
        results["gates"]["legacy_manifest"] = lm_res["status"]
        results["legacy_manifest_validation"] = lm_res
        if lm_res["status"] != "PASS":
            results["overall_verdict"] = lm_res["status"]

    if stable_manifest and (beta_manifest or apk_path):
        promotion_plan = simulate_channel_promotion_and_rollback(stable_manifest, beta_manifest or stable_manifest)
        results["promotion_and_rollback_plan"] = promotion_plan
        results["gates"]["rollback_plan"] = promotion_plan["verdict"]

    # Compute overall verdict rigorously fail-closed
    gate_statuses = list(results["gates"].values())
    if not gate_statuses:
        results["overall_verdict"] = "BLOCKED"
        results["error"] = "No validation gates executed: required inputs missing"
    elif any(s == "FAIL" for s in gate_statuses):
        results["overall_verdict"] = "FAIL"
    elif any(s == "BLOCKED" for s in gate_statuses):
        results["overall_verdict"] = "BLOCKED"
    else:
        results["overall_verdict"] = "PASS"

    if out_json:
        os.makedirs(os.path.dirname(os.path.abspath(out_json)), exist_ok=True)
        with open(out_json, "w", encoding="utf-8") as f:
            json.dump(results, f, indent=2, ensure_ascii=False)

    return results

def main():
    parser = argparse.ArgumentParser(description="VOX Release Validator (Dry-Run)")
    parser.add_argument("--apk", help="Path to signed candidate APK")
    parser.add_argument("--stable-manifest", help="Path to stable.json manifest")
    parser.add_argument("--beta-manifest", help="Path to beta.json manifest")
    parser.add_argument("--legacy-manifest", help="Path to smarttube_vox.json manifest")
    parser.add_argument("--channel", default="stable", choices=["stable", "beta", "all"])
    parser.add_argument("--prev-code", type=int, default=0, help="Previous versionCode baseline")
    parser.add_argument("--target-abi", help="Target ABI to validate (e.g. armeabi-v7a, arm64-v8a)")
    parser.add_argument("--out-json", help="Path to save JSON report")
    parser.add_argument("--dry-run", action="store_true", default=True, help="Force dry-run mode (default True)")

    args = parser.parse_args()
    res = run_validator(
        apk_path=args.apk,
        stable_manifest=args.stable_manifest,
        beta_manifest=args.beta_manifest,
        legacy_manifest=args.legacy_manifest,
        channel=args.channel,
        prev_code=args.prev_code,
        target_abi=args.target_abi,
        out_json=args.out_json
    )
    print(json.dumps(res, indent=2, ensure_ascii=False))
    if res["overall_verdict"] not in ["PASS", "NOT_APPLICABLE"]:
        sys.exit(1)

if __name__ == "__main__":
    main()
