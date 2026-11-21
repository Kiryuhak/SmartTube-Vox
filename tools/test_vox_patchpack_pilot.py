#!/usr/bin/env python3
"""
Unit tests for SmartTube VOX Track D PatchPack Pilot.
"""

import unittest
import os
import sys
import json

repo_root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if repo_root not in sys.path:
    sys.path.insert(0, repo_root)

from tools.vox_patchpack_pilot import PatchpackPilot

class TestVoxPatchpackPilot(unittest.TestCase):
    def setUp(self):
        self.pilot = PatchpackPilot(
            repo_dir=r"C:\Dev\SmartTube",
            manifest_path=r"C:\Dev\_vox_164_m1\tools\vox_patchpack\manifest_portable.json",
            scratch_dir=r"C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r6\scratch_pilot"
        )

    def test_run_pilot_all_steps_pass(self):
        results = self.pilot.run_full_pilot()
        self.assertEqual(results["overall_verdict"], "PASS")
        self.assertEqual(results["steps"]["1_base_setup"]["verdict"], "PASS")
        self.assertEqual(results["steps"]["2_initial_apply"]["verdict"], "PASS")
        self.assertEqual(results["steps"]["3_idempotence"]["verdict"], "PASS")
        self.assertTrue(results["steps"]["3_idempotence"]["hashes_match_step2"])
        self.assertEqual(results["steps"]["4_rollback"]["verdict"], "PASS")
        self.assertTrue(results["steps"]["4_rollback"]["exact_match_with_baseline"])
        self.assertEqual(results["steps"]["5_reapply"]["verdict"], "PASS")
        self.assertTrue(results["steps"]["5_reapply"]["exact_match_with_step2"])
        self.assertEqual(results["steps"]["6_conflict_defense"]["verdict"], "PASS")
        self.assertTrue(results["steps"]["6_conflict_defense"]["conflict_detected"])
        self.assertTrue(results["steps"]["6_conflict_defense"]["fail_closed_no_corruption"])

if __name__ == "__main__":
    unittest.main()
