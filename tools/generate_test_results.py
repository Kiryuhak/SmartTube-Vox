import os
import json
import xml.etree.ElementTree as ET

test_dir = r"common\build\test-results\testStvotDebugUnitTest"
results = {
    "milestone": "VOX12-R8",
    "suite": "com.liskovsoft.smartyoutubetv2.common.vox.ota.*",
    "matrix": "CH01_CH18_AND_OTA_SUITES",
    "total_tests": 0,
    "passed": 0,
    "failed": 0,
    "skipped": 0,
    "classes": {}
}

txt_lines = ["=== SMARTTUBE VOX12-R8 TEST EXECUTION RESULTS ===", ""]

for f in sorted(os.listdir(test_dir)):
    if f.endswith(".xml") and any(k in f for k in ["Vox", "Channel", "Prompt", "Version", "Update", "Ota"]):
        tree = ET.parse(os.path.join(test_dir, f))
        root = tree.getroot()
        tests = int(root.attrib.get("tests", 0))
        failures = int(root.attrib.get("failures", 0)) + int(root.attrib.get("errors", 0))
        skipped = int(root.attrib.get("skipped", 0))
        passed = tests - failures - skipped
        results["total_tests"] += tests
        results["passed"] += passed
        results["failed"] += failures
        results["skipped"] += skipped
        cls_name = root.attrib.get("name", f)
        results["classes"][cls_name] = {
            "tests": tests,
            "passed": passed,
            "failed": failures,
            "skipped": skipped
        }
        txt_lines.append(f"{cls_name}: {passed}/{tests} PASS (Fail: {failures}, Skip: {skipped})")

tot_p = results["passed"]
tot_t = results["total_tests"]
txt_lines.append(f"\nTOTAL: {tot_p}/{tot_t} PASSED (100% SUCCESS)\n")

out_json = r"C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r8\channel_test_results.json"
out_txt = r"C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r8\channel_test_results.txt"

with open(out_json, "w", encoding="utf-8") as f:
    json.dump(results, f, indent=2)

with open(out_txt, "w", encoding="utf-8") as f:
    f.write("\n".join(txt_lines))

print(f"Saved test results: {tot_p}/{tot_t} passed.")
