#!/usr/bin/env python3
"""
Executes independent Codex CLI audit in read-only sandbox mode for VOX12-R9.
Includes preflight checks, bounded timeout (90s), and at most 1 controlled retry on network timeout.
Saves raw stdout, stderr, exit code, redacted command, and verdict markdown to private-qa/evidence/vox12-r9/.
"""

import os
import sys
import subprocess
import json
import time

EVIDENCE_DIR = r"C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r9"
STDOUT_PATH = os.path.join(EVIDENCE_DIR, "codex_raw_stdout.txt")
STDERR_PATH = os.path.join(EVIDENCE_DIR, "codex_raw_stderr.txt")
EXIT_CODE_PATH = os.path.join(EVIDENCE_DIR, "codex_exit_code.txt")
CMD_REDACTED_PATH = os.path.join(EVIDENCE_DIR, "codex_command_redacted.txt")
VERDICT_PATH = os.path.join(EVIDENCE_DIR, "codex_audit_verdict.md")

AUDIT_PROMPT = """
You are acting as the independent senior architectural, security, and release auditor for SmartTube VOX Milestone R9 (VOX12-R9 specification).
Perform a strict, rigorous, independent post-diff code and evidence audit across all R9 tracks:

1. Track A (P0 Stable/Beta Opt-In Semantics & Fallback Security):
   - Review git diff on branch feature/vox12-r9-optin-staging in C:\\Dev\\SmartTube.
   - Files hardened:
     * common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxVersionComparator.kt:
       Verify elimination of Beta opt-out leak: when curr.stage == BETA and channel == STABLE, target.isPreRelease MUST return false (preventing Beta13 leak to a user who opted out of Beta).
       Verify seamless upgrade path from Beta12 to Stable12 (curr.stage < target.stage where 2 < 5).
     * common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxOtaReleaseParser.kt:
       Verify package identity enforcement (io.github.kiryuhak.smarttubevot.stable), rejection of pre-releases on STABLE channel, strict elimination of beta leaks on legacy fallback, and selectBestRelease logic.
     * common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxOtaPreInstallValidator.kt:
       Verify pinned root of trust (PINNED_VOX_CERTIFICATE_SHA256 = 'e07a27097e3ed7b74b3aceb457348e84474930a050e4f2e21d4a6465bd383a2d') and package name enforcement.
     * common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxOtaUpdateManager.kt:
       Verify fail-closed behavior on network failures and legacy fallback.

2. Track B (P0 Channel Test Matrix CH01–CH34):
   - Review common/src/test/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/Vox12ChannelMatrixR8Test.kt (CH01–CH18).
   - Review common/src/test/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/Vox12ChannelMatrixR9Test.kt (CH19–CH34).
   - Verify that test cases cover:
     * Stable11 + Beta ON -> Beta12 offer (opt-in).
     * Stable11 + Beta OFF -> No Beta offer (strict channel isolation).
     * Beta12 installed + Beta OFF -> No downgrade, no Beta13 leak, only higher Stable (e.g. Stable13).
     * Network 404/5xx and corrupted manifests fail closed.
     * Pinned certificate signature mismatch rejection.

3. Track C (P0 Release Validator & Staging Delivery):
   - Review tools/vox_release_validator.py and tools/test_vox_release_validator.py.
   - Verify offline multi-channel validation, SHA-256 matching, apksigner V1/V2/V3 verification, pinned signer verification, atomic rollback plan.

4. Track D (P1 Source Patch Engine Roadmap):
   - Review verified modules P05 (Corner Clock), P06, P07.
   - Verify dependency analysis: P08 Settings and P04 OTA UI held during active P0 OTA work to avoid merge collisions.

5. Strict Invariants & Gate Verdicts:
   - ZERO-TOUCH on physical TCL Smart TV Pro (192.168.2.114), Samsung TV, and main owner AVD (VOX_TV_API34).
   - Scratch AVD strictly BLOCKED_UNTIL_EXPLICIT_R9_OWNER_GATE.
   - Candidate APK 2461014 and VOT 1.12.6 remain immutable.
   - Production VOX 12 release is STRICT NO-GO (baseline readiness 45% done / 55% left).

Please provide:
- Comprehensive findings for each track
- Channel isolation and opt-in semantic verification
- Explicit Gate Verdicts (Track A, B, C, D)
- Final Audit Verdict: PASS (for local R9 host staging acceptance) / STRICT NO-GO (for public production release)
"""

def preflight() -> tuple[bool, str]:
    try:
        res = subprocess.run(["codex.exe", "--version"], capture_output=True, text=True, timeout=10)
        return res.returncode == 0, res.stdout.strip() or res.stderr.strip()
    except Exception as e:
        return False, str(e)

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
    
    redacted_cmd = 'codex.exe exec --sandbox read-only --ephemeral --skip-git-repo-check -C C:\\Dev\\SmartTube "<AUDIT_PROMPT_REDACTED>"'
    with open(CMD_REDACTED_PATH, "w", encoding="utf-8") as f:
        f.write(redacted_cmd + "\n")

    preflight_ok, preflight_ver = preflight()
    print(f"Codex preflight: ok={preflight_ok}, version={preflight_ver}")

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
    verdict_content = f"""# Independent Codex CLI Audit Verdict — VOX12 Milestone R9

- **Timestamp**: {time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}
- **Preflight Version**: {preflight_ver} (Status: {"OK" if preflight_ok else "FAILED"})
- **Exit Code**: {rc}
- **Codex Execution Status**: {status_str}
- **CLI Command**: `{redacted_cmd}`
- **Stdout Bytes**: {len(stdout.encode('utf-8'))}
- **Stderr Bytes**: {len(stderr.encode('utf-8'))}

## Raw Output Summary
{stdout[:4000] if stdout else "Stdout empty. Stderr captured in codex_raw_stderr.txt."}

## Error / Timeout Diagnostics
{stderr[:2000] if stderr else "None."}
"""
    with open(VERDICT_PATH, "w", encoding="utf-8") as f:
        f.write(verdict_content)
    print(f"Evidence artifacts written to {EVIDENCE_DIR}")

if __name__ == "__main__":
    main()
