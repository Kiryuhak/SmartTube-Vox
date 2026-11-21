#!/usr/bin/env python3
"""
Executes independent Codex CLI audit in read-only sandbox mode for VOX12-R6.
Saves raw stdout, stderr, and final verdict markdown.
"""

import os
import sys
import subprocess
import json

EVIDENCE_DIR = r"C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r6"
STDOUT_PATH = os.path.join(EVIDENCE_DIR, "codex_raw_stdout.txt")
STDERR_PATH = os.path.join(EVIDENCE_DIR, "codex_raw_stderr.txt")
VERDICT_PATH = os.path.join(EVIDENCE_DIR, "codex_audit_verdict.md")

AUDIT_PROMPT = """
You are acting as the independent senior architectural and QA auditor for SmartTube VOX Release R6 (VOX12-R6 specification).
Your mission is to perform a strict, rigorous, independent audit of the completed work across Tracks G0, B, C, and D.

Context and evidence locations on disk:
- Track G0 (R5 Acceptance Audit):
  * C:\\Dev\\SmartTube-VOX-Private\\private-qa\\evidence\\vox12-r6\\r5_evidence_verdict.json
  * C:\\Dev\\SmartTube-VOX-Private\\private-qa\\evidence\\vox12-r6\\r5_git_remote_status.txt
- Track B (VOX12 Stable/Beta Channel Resolver & Contract):
  * C:\\Dev\\SmartTube-VOX-Private\\private-qa\\evidence\\vox12-r6\\stable_beta_contract.md
  * C:\\Dev\\SmartTube-VOX-Private\\private-qa\\evidence\\vox12-r6\\ota_channel_matrix.json
  * C:\\Dev\\SmartTube-VOX-Private\\private-qa\\evidence\\vox12-r6\\feature_worktree_manifest.json
  * Implementation in C:\\Dev\\SmartTube (branch feature/vox12-channel-resolver):
    - common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxOtaModels.kt
    - common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxOtaReleaseParser.kt
    - common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxVersionComparator.kt
    - common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxUpdateChannelManager.kt
    - common/src/main/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/VoxOtaUpdateManager.kt
    - common/src/test/java/com/liskovsoft/smartyoutubetv2/common/vox/ota/Vox12ChannelResolverTest.kt
- Track C (Release Validator - Dry Run):
  * C:\\Dev\\SmartTube-VOX-Private\\private-qa\\evidence\\vox12-r6\\release_validator_report.json
  * C:\\Dev\\SmartTube\\tools\\vox_release_validator.py
  * C:\\Dev\\SmartTube\\tools\\test_vox_release_validator.py
- Track D (VOX Source Patch & Build Engine Pilot):
  * C:\\Dev\\SmartTube-VOX-Private\\private-qa\\evidence\\vox12-r6\\vox11-change-map.json
  * C:\\Dev\\SmartTube-VOX-Private\\private-qa\\evidence\\vox12-r6\\patchpack_pilot_result.json
  * C:\\Dev\\SmartTube\\tools\\vox_patchpack_pilot.py
  * C:\\Dev\\SmartTube\\tools\\test_vox_patchpack_pilot.py

Please provide a detailed, objective audit covering:
1. Track G0: Evaluate the R5 factual acceptance findings (S1 9.2->11 and S2 9.1->11 in-app OTA, adb kill-server triage on 5037, git bundle push failure root cause).
2. Track B: Evaluate the Stable/Beta architecture, contract, fail-closed validation, prevention of beta leaks to stable, no automatic downgrades, and unit test coverage.
3. Track C: Evaluate the Release Validator design, dry-run safety (zero writes/publishes), apksigner validation, certificate check, and gate verdict.
4. Track D: Evaluate the VOX11 change map (1,326 files), patchpack pilot results on P06/P07, idempotence, rollback to exact upstream baseline 1d4d9b27a6fd24c2cdb3f03fb6dd2278961111f3, and conflict defense (CONFLICT_REVIEW_REQUIRED).
5. Safety Invariants: Confirm zero-touch compliance on physical devices (TCL 192.168.2.114, Samsung), main AVD, and no unauthorized deployment.
6. Final Audit Verdict: Provide explicit verdict (PASS / WARN / FAIL) and clear architectural recommendations for subsequent releases.
"""

def main():
    os.makedirs(EVIDENCE_DIR, exist_ok=True)
    
    cmd = [
        "codex.exe", "exec",
        "--sandbox", "read-only",
        "--ephemeral",
        "--skip-git-repo-check",
        "-C", r"C:\Dev\SmartTube",
        AUDIT_PROMPT
    ]
    
    print("Launching Codex CLI audit...")
    p = subprocess.Popen(
        cmd,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        encoding="utf-8",
        errors="replace"
    )
    
    stdout, stderr = p.communicate()
    rc = p.returncode
    print(f"Codex CLI finished with return code {rc}")
    
    with open(STDOUT_PATH, "w", encoding="utf-8") as f:
        f.write(stdout)
    print(f"Raw stdout saved to {STDOUT_PATH} ({len(stdout)} bytes)")
    
    with open(STDERR_PATH, "w", encoding="utf-8") as f:
        f.write(stderr)
    print(f"Raw stderr saved to {STDERR_PATH} ({len(stderr)} bytes)")
    
    with open(VERDICT_PATH, "w", encoding="utf-8") as f:
        f.write(stdout)
    print(f"Verdict saved to {VERDICT_PATH} ({len(stdout)} bytes)")

if __name__ == "__main__":
    main()
