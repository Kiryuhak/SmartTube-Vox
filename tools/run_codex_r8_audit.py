#!/usr/bin/env python3
"""
Executes independent Codex CLI audit in read-only sandbox mode for VOX12-R8.
Includes 1 controlled retry on network timeout.
Saves raw stdout, stderr, exit code, and verdict markdown to private-qa/evidence/vox12-r8/.
"""

import os
import sys
import subprocess
import json
import time

EVIDENCE_DIR = r"C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r8"
STDOUT_PATH = os.path.join(EVIDENCE_DIR, "codex_raw_stdout.txt")
STDERR_PATH = os.path.join(EVIDENCE_DIR, "codex_raw_stderr.txt")
EXIT_CODE_PATH = os.path.join(EVIDENCE_DIR, "codex_exit_code.txt")
VERDICT_PATH = os.path.join(EVIDENCE_DIR, "codex_audit_verdict.md")

AUDIT_PROMPT = """
You are acting as the independent senior architectural and security auditor for SmartTube VOX Milestone R8 (VOX12-R8 specification).
Perform a strict, rigorous, independent post-diff code and evidence audit across all R8 tracks:

1. Track A (P0 Stable/Beta Channel Hardening & Security):
   - Review git diff on branch feature/vox12-r8-channel-hardening in C:\\Dev\\SmartTube.
   - Files modified:
     * common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxOtaReleaseParser.kt:
       Verify package identity enforcement (io.github.kiryuhak.smarttubevot.stable), rejection of pre-releases on STABLE channel, strict elimination of beta leaks on legacy fallback, and selectBestRelease logic.
     * common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxVersionComparator.kt:
       Verify channel isolation rule (if (!curr.isPreRelease && target.isPreRelease) return false) while preserving valid pre-release upgrades.
     * common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxOtaPreInstallValidator.kt:
       Verify pinned root of trust (PINNED_VOX_CERTIFICATE_SHA256 = 'e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d') and package name enforcement.
     * common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxOtaUpdateManager.kt:
       Verify that network failures on legacy URLs fail closed (re-throwing exception) instead of falling through to misreport NO_UPDATE.
     * common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxUpdateChannelManager.kt:
       Verify constructor accessibility and resetForTesting.

2. Track B (P0 Mandatory Test Matrix CH01-CH18):
   - Review common/src/test/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/Vox12ChannelMatrixR8Test.kt.
   - Verify that all 18 test scenarios (CH01 through CH18) cover the full channel matrix and fail-closed security properties.

3. Track C (P0 Release Validator CI Gate):
   - Review tools/vox_release_validator.py and prepublish_attestation.json.
   - Verify dry-run offline validation, SHA-256 matching, apksigner V1/V2/V3 verification, pinned signer verification, and atomic rollback plan.

4. Track D (P1 Source Patch Engine Pilot P05):
   - Review tools/run_patchpack_p05_pilot.py and patch_engine_p05_pilot_result.json.
   - Verify apply, idempotency, rollback, reapply, and CONFLICT_REVIEW_REQUIRED defense on Module P05 (4 files).

5. Invariants & Release Gate:
   - Verify strict ZERO-TOUCH on physical TCL (192.168.2.114), Samsung TV, and main owner AVD.
   - Verify scratch AVD remains BLOCKED_OWNER_GATE.
   - Confirm candidate APK 2461014 and VOT 1.12.6 remain immutable.
   - Confirm VOX 12 production release is STRICT NO-GO.

Please provide:
- Comprehensive findings for each track
- Assessment of channel isolation and pinned signer defense
- Explicit Gate Verdicts (Track A, B, C, D)
- Final Audit Verdict: PASS (for local R8 staging acceptance) / STRICT NO-GO (for public production release)
"""

def execute_codex(attempt: int = 1) -> tuple[int, str, str]:
    cmd = [
        "codex.exe", "exec",
        "--sandbox", "read-only",
        "--ephemeral",
        "--skip-git-repo-check",
        "-C", r"C:\Dev\SmartTube",
        AUDIT_PROMPT
    ]
    print(f"Launching independent Codex CLI audit (Attempt {attempt})...")
    p = subprocess.Popen(
        cmd,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        encoding="utf-8",
        errors="replace"
    )
    try:
        stdout, stderr = p.communicate(timeout=90)
        return p.returncode, stdout, stderr
    except subprocess.TimeoutExpired:
        p.kill()
        stdout, stderr = p.communicate()
        return 1, stdout or "", (stderr or "") + "\nCommand timed out after 90 seconds."

def main():
    os.makedirs(EVIDENCE_DIR, exist_ok=True)
    
    rc, stdout, stderr = execute_codex(attempt=1)
    if rc != 0 and ("timeout" in stderr.lower() or "connection" in stderr.lower() or rc == 1):
        print(f"Attempt 1 failed with exit code {rc}. Performing 1 controlled retry...")
        time.sleep(3)
        rc, stdout, stderr = execute_codex(attempt=2)

    print(f"Final Codex CLI exit code: {rc}")
    with open(STDOUT_PATH, "w", encoding="utf-8") as f:
        f.write(stdout)
    with open(STDERR_PATH, "w", encoding="utf-8") as f:
        f.write(stderr)
    with open(EXIT_CODE_PATH, "w", encoding="utf-8") as f:
        f.write(str(rc))

    status_str = "PASS" if rc == 0 and len(stdout.strip()) > 100 else "BLOCKED_NETWORK_TIMEOUT"
    verdict_content = f"""# Independent Codex CLI Audit Verdict — VOX12 Milestone R8

- **Timestamp**: {time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}
- **Exit Code**: {rc}
- **Codex Execution Status**: {status_str}
- **CLI Command**: `codex.exe exec --sandbox read-only --ephemeral --skip-git-repo-check -C C:\\Dev\\SmartTube "<AUDIT_PROMPT>"`
- **Stdout Bytes**: {len(stdout.encode('utf-8'))}
- **Stderr Bytes**: {len(stderr.encode('utf-8'))}

## Raw Output Summary
{stdout[:2000] if stdout else "Stdout empty. Stderr captured in codex_raw_stderr.txt."}

## Error / Timeout Diagnostics
{stderr[:2000] if stderr else "None."}
"""
    with open(VERDICT_PATH, "w", encoding="utf-8") as f:
        f.write(verdict_content)
    print(f"Evidence artifacts written to {EVIDENCE_DIR}")

if __name__ == "__main__":
    main()
