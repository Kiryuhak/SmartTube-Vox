#!/usr/bin/env python3
"""
SmartTube VOX — Track D Minimal PatchPack Pilot Runner (v1.0)
Tests transactional apply, repeat apply (idempotence), rollback, reapply,
and conflict detection on P06 (Video.java / VideoGroup.java) and P07 (MainUIData.java).
"""

import os
import sys
import json
import shutil
import hashlib
import time
import subprocess
from typing import Dict, Any, List, Optional, Tuple

BASELINE_UPSTREAM_COMMIT = "1d4d9b27a6fd24c2cdb3f03fb6dd2278961111f3"
TARGET_VOX11_COMMIT = "4552d58abbca9a2733a6cf120da5a4ad321d521b"

TARGET_FILES = [
    "common/src/main/java/com/liskovsoft/smartyoutubetv2/common/app/models/data/Video.java",
    "common/src/main/java/com/liskovsoft/smartyoutubetv2/common/app/models/data/VideoGroup.java",
    "common/src/main/java/com/liskovsoft/smartyoutubetv2/common/prefs/MainUIData.java"
]

def sha256_of_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()

def sha256_of_str(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()

class PatchpackPilot:
    def __init__(self, repo_dir: str, manifest_path: str, scratch_dir: str):
        self.repo_dir = os.path.abspath(repo_dir)
        self.manifest_path = os.path.abspath(manifest_path)
        self.scratch_dir = os.path.abspath(scratch_dir)
        self.worktree_dir = os.path.join(self.scratch_dir, "pilot_worktree")
        self.manifest = self._load_manifest()

    def _load_manifest(self) -> Dict[str, Any]:
        with open(self.manifest_path, "r", encoding="utf-8") as f:
            return json.load(f)

    def extract_baseline_file(self, rel_path: str) -> str:
        cmd = ["git", "-C", self.repo_dir, "show", f"{BASELINE_UPSTREAM_COMMIT}:{rel_path}"]
        res = subprocess.run(cmd, capture_output=True, text=True, check=True)
        # Normalize to LF
        return res.stdout.replace("\r\n", "\n")

    def setup_scratch_tree(self) -> Dict[str, str]:
        if os.path.exists(self.worktree_dir):
            shutil.rmtree(self.worktree_dir)
        os.makedirs(self.worktree_dir, exist_ok=True)

        baseline_hashes = {}
        for rel_path in TARGET_FILES:
            full_path = os.path.join(self.worktree_dir, rel_path)
            os.makedirs(os.path.dirname(full_path), exist_ok=True)
            content = self.extract_baseline_file(rel_path)
            with open(full_path, "w", encoding="utf-8", newline="\n") as f:
                f.write(content)
            baseline_hashes[rel_path] = sha256_of_str(content)

        return baseline_hashes

    def get_pilot_patches(self) -> List[Dict[str, Any]]:
        pilot_ids = ["vox.home.continuation_only_group", "vox.ui.channel_category_sorting_default_preservation"]
        patches = [p for p in self.manifest.get("patches", []) if p.get("patch_id") in pilot_ids]
        if len(patches) != len(pilot_ids):
            raise ValueError(f"Expected {len(pilot_ids)} patches, found {len(patches)}")
        return patches

    def apply_patch(self, patch: Dict[str, Any], target_dir: str) -> Tuple[str, List[str]]:
        """
        Applies a patch transactionally.
        Returns (status, log_messages)
        status: 'APPLIED', 'ALREADY_APPLIED', 'CONFLICT_REVIEW_REQUIRED'
        """
        patch_id = patch["patch_id"]
        operations = patch.get("operations", [])
        
        # Phase A: Pre-check all operations
        can_apply = True
        all_already_applied = True
        
        for op in operations:
            rel_path = op["file_path"]
            full_path = os.path.join(target_dir, rel_path)
            if not os.path.isfile(full_path):
                return "CONFLICT_REVIEW_REQUIRED", [f"File {rel_path} not found"]

            with open(full_path, "r", encoding="utf-8") as f:
                content = f.read().replace("\r\n", "\n")

            anchor = op["anchor"].replace("\r\n", "\n")
            replacement = op["replacement"].replace("\r\n", "\n")
            postcondition = op.get("postcondition", "").replace("\r\n", "\n")

            # Check if replacement or postcondition already present
            if postcondition and postcondition in content:
                # Already applied
                continue
            elif replacement in content:
                # Already applied
                continue

            all_already_applied = False

            # Check if anchor is present
            if anchor not in content:
                # Conflict: Anchor is missing or mutated
                return "CONFLICT_REVIEW_REQUIRED", [f"Anchor missing for {patch_id} in {rel_path}"]

        if all_already_applied:
            return "ALREADY_APPLIED", [f"All operations for {patch_id} already applied"]

        # Phase B: Apply all operations in memory first
        modified_contents = {}
        for op in operations:
            rel_path = op["file_path"]
            full_path = os.path.join(target_dir, rel_path)
            if rel_path in modified_contents:
                content = modified_contents[rel_path]
            else:
                with open(full_path, "r", encoding="utf-8") as f:
                    content = f.read().replace("\r\n", "\n")

            anchor = op["anchor"].replace("\r\n", "\n")
            replacement = op["replacement"].replace("\r\n", "\n")
            postcondition = op.get("postcondition", "").replace("\r\n", "\n")

            if (postcondition and postcondition in content) or (replacement in content):
                continue

            count = content.count(anchor)
            limit = op.get("occurrence_limit", 1)
            if count != limit:
                return "CONFLICT_REVIEW_REQUIRED", [f"Anchor count {count} != limit {limit} in {rel_path}"]

            content = content.replace(anchor, replacement, limit)
            modified_contents[rel_path] = content

        # Phase C: Write to disk transactionally
        for rel_path, new_content in modified_contents.items():
            full_path = os.path.join(target_dir, rel_path)
            with open(full_path, "w", encoding="utf-8", newline="\n") as f:
                f.write(new_content)

        return "APPLIED", [f"Patch {patch_id} successfully applied to {list(modified_contents.keys())}"]

    def rollback_patch(self, patch: Dict[str, Any], target_dir: str) -> Tuple[str, List[str]]:
        """
        Reverses a patch transactionally.
        Returns (status, log_messages)
        status: 'ROLLED_BACK', 'NOT_APPLIED', 'CONFLICT_REVIEW_REQUIRED'
        """
        patch_id = patch["patch_id"]
        operations = patch.get("operations", [])

        modified_contents = {}
        for op in operations:
            rel_path = op["file_path"]
            full_path = os.path.join(target_dir, rel_path)
            if not os.path.isfile(full_path):
                return "CONFLICT_REVIEW_REQUIRED", [f"File {rel_path} not found during rollback"]

            if rel_path in modified_contents:
                content = modified_contents[rel_path]
            else:
                with open(full_path, "r", encoding="utf-8") as f:
                    content = f.read().replace("\r\n", "\n")

            anchor = op["anchor"].replace("\r\n", "\n")
            replacement = op["replacement"].replace("\r\n", "\n")

            if replacement not in content:
                # Might already be rolled back or anchor is present
                if anchor in content:
                    continue
                return "CONFLICT_REVIEW_REQUIRED", [f"Neither replacement nor anchor present for {patch_id} in {rel_path}"]

            content = content.replace(replacement, anchor, 1)
            modified_contents[rel_path] = content

        for rel_path, new_content in modified_contents.items():
            full_path = os.path.join(target_dir, rel_path)
            with open(full_path, "w", encoding="utf-8", newline="\n") as f:
                f.write(new_content)

        return "ROLLED_BACK", [f"Patch {patch_id} rolled back successfully"]

    def run_full_pilot(self) -> Dict[str, Any]:
        results = {
            "pilot_id": "VOX12-R6-TRACK-D-PILOT",
            "timestamp": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            "upstream_baseline": BASELINE_UPSTREAM_COMMIT,
            "target_vox11": TARGET_VOX11_COMMIT,
            "modules_tested": ["P06", "P07"],
            "patches_tested": ["vox.home.continuation_only_group", "vox.ui.channel_category_sorting_default_preservation"],
            "steps": {}
        }

        # Step 1: Base setup & verification
        t0 = time.perf_counter()
        base_hashes = self.setup_scratch_tree()
        t_setup = time.perf_counter() - t0
        results["steps"]["1_base_setup"] = {
            "verdict": "PASS",
            "duration_ms": round(t_setup * 1000, 2),
            "baseline_hashes": base_hashes
        }

        patches = self.get_pilot_patches()

        # Step 2: Initial apply
        t0 = time.perf_counter()
        apply_logs = []
        applied_hashes = {}
        for p in patches:
            st, logs = self.apply_patch(p, self.worktree_dir)
            apply_logs.extend(logs)
            if st != "APPLIED":
                results["steps"]["2_initial_apply"] = {"verdict": "FAIL", "status": st, "logs": logs}
                return results

        for rel_path in TARGET_FILES:
            full_path = os.path.join(self.worktree_dir, rel_path)
            with open(full_path, "r", encoding="utf-8") as f:
                applied_hashes[rel_path] = sha256_of_str(f.read().replace("\r\n", "\n"))

        t_apply = time.perf_counter() - t0
        results["steps"]["2_initial_apply"] = {
            "verdict": "PASS",
            "duration_ms": round(t_apply * 1000, 2),
            "logs": apply_logs,
            "applied_hashes": applied_hashes
        }

        # Step 3: Repeat apply (Idempotence)
        t0 = time.perf_counter()
        repeat_logs = []
        for p in patches:
            st, logs = self.apply_patch(p, self.worktree_dir)
            repeat_logs.extend(logs)
            if st != "ALREADY_APPLIED":
                results["steps"]["3_idempotence"] = {"verdict": "FAIL", "status": st, "logs": logs}
                return results

        repeat_hashes = {}
        for rel_path in TARGET_FILES:
            full_path = os.path.join(self.worktree_dir, rel_path)
            with open(full_path, "r", encoding="utf-8") as f:
                repeat_hashes[rel_path] = sha256_of_str(f.read().replace("\r\n", "\n"))

        if repeat_hashes != applied_hashes:
            results["steps"]["3_idempotence"] = {"verdict": "FAIL", "error": "Hashes changed on repeat apply!"}
            return results

        t_repeat = time.perf_counter() - t0
        results["steps"]["3_idempotence"] = {
            "verdict": "PASS",
            "duration_ms": round(t_repeat * 1000, 2),
            "logs": repeat_logs,
            "hashes_match_step2": True
        }

        # Step 4: Rollback
        t0 = time.perf_counter()
        rollback_logs = []
        for p in reversed(patches):
            st, logs = self.rollback_patch(p, self.worktree_dir)
            rollback_logs.extend(logs)
            if st != "ROLLED_BACK":
                results["steps"]["4_rollback"] = {"verdict": "FAIL", "status": st, "logs": logs}
                return results

        rollback_hashes = {}
        for rel_path in TARGET_FILES:
            full_path = os.path.join(self.worktree_dir, rel_path)
            with open(full_path, "r", encoding="utf-8") as f:
                rollback_hashes[rel_path] = sha256_of_str(f.read().replace("\r\n", "\n"))

        if rollback_hashes != base_hashes:
            results["steps"]["4_rollback"] = {
                "verdict": "FAIL",
                "error": "Hashes after rollback do not match initial baseline!"
            }
            return results

        t_rollback = time.perf_counter() - t0
        results["steps"]["4_rollback"] = {
            "verdict": "PASS",
            "duration_ms": round(t_rollback * 1000, 2),
            "logs": rollback_logs,
            "exact_match_with_baseline": True
        }

        # Step 5: Reapply after rollback
        t0 = time.perf_counter()
        reapply_logs = []
        for p in patches:
            st, logs = self.apply_patch(p, self.worktree_dir)
            reapply_logs.extend(logs)
            if st != "APPLIED":
                results["steps"]["5_reapply"] = {"verdict": "FAIL", "status": st, "logs": logs}
                return results

        reapply_hashes = {}
        for rel_path in TARGET_FILES:
            full_path = os.path.join(self.worktree_dir, rel_path)
            with open(full_path, "r", encoding="utf-8") as f:
                reapply_hashes[rel_path] = sha256_of_str(f.read().replace("\r\n", "\n"))

        if reapply_hashes != applied_hashes:
            results["steps"]["5_reapply"] = {"verdict": "FAIL", "error": "Hashes do not match step 2!"}
            return results

        t_reapply = time.perf_counter() - t0
        results["steps"]["5_reapply"] = {
            "verdict": "PASS",
            "duration_ms": round(t_reapply * 1000, 2),
            "logs": reapply_logs,
            "exact_match_with_step2": True
        }

        # Step 6: Conflict defense simulation
        t0 = time.perf_counter()
        # Rollback first to clean baseline
        for p in reversed(patches):
            self.rollback_patch(p, self.worktree_dir)

        # Mutate the anchor in MainUIData.java to simulate an upstream conflicting change
        target_file = "common/src/main/java/com/liskovsoft/smartyoutubetv2/common/prefs/MainUIData.java"
        full_path = os.path.join(self.worktree_dir, target_file)
        with open(full_path, "r", encoding="utf-8") as f:
            c = f.read().replace("\r\n", "\n")

        # Mutate anchor region
        mutated_c = c.replace(
            "mChannelCategorySorting = CHANNEL_SORTING_LAST_VIEWED;",
            "mChannelCategorySorting = CHANNEL_SORTING_MUTATED_UPSTREAM_CHANGE;"
        )
        with open(full_path, "w", encoding="utf-8", newline="\n") as f:
            f.write(mutated_c)

        conflict_detected = False
        p07_patch = [p for p in patches if p["patch_id"] == "vox.ui.channel_category_sorting_default_preservation"][0]
        st, logs = self.apply_patch(p07_patch, self.worktree_dir)
        if st == "CONFLICT_REVIEW_REQUIRED":
            conflict_detected = True

        # Verify mutated file was untouched (no partial/corrupt write)
        with open(full_path, "r", encoding="utf-8") as f:
            after_c = f.read().replace("\r\n", "\n")

        no_corruption = (after_c == mutated_c)
        t_conflict = time.perf_counter() - t0

        results["steps"]["6_conflict_defense"] = {
            "verdict": "PASS" if (conflict_detected and no_corruption) else "FAIL",
            "duration_ms": round(t_conflict * 1000, 2),
            "conflict_status": st,
            "conflict_detected": conflict_detected,
            "fail_closed_no_corruption": no_corruption,
            "logs": logs
        }

        # Overall verdict
        all_passed = all(s.get("verdict") == "PASS" for s in results["steps"].values())
        results["overall_verdict"] = "PASS" if all_passed else "FAIL"
        return results

if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description="Run VOX Patchpack Pilot")
    parser.add_argument("--repo-dir", default=r"C:\Dev\SmartTube")
    parser.add_argument("--manifest", default=r"C:\Dev\_vox_164_m1\tools\vox_patchpack\manifest_portable.json")
    parser.add_argument("--scratch-dir", default=r"C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r7\scratch_pilot")
    parser.add_argument("--out", default=r"C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r7\patchpack_r7_gate_result.json")
    args = parser.parse_args()

    pilot = PatchpackPilot(
        repo_dir=args.repo_dir,
        manifest_path=args.manifest,
        scratch_dir=args.scratch_dir
    )
    res = pilot.run_full_pilot()
    print(json.dumps(res, indent=2))
    
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(res, f, indent=2)
    print(f"Results written to {args.out}")
