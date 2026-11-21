#!/usr/bin/env python3
"""
Classifies the 1,326 paths from vox11-change-map.json into provenance categories:
1. VOX-owned additive
2. upstream modified
3. generated/build/third-party
4. renames
5. ambiguous/manual

Generates vox11_change_map_provenance.json with complete metrics, dependencies, and risk assessments.
"""

import json
import os
import sys

INPUT_MAP = r"C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r6\vox11-change-map.json"
OUTPUT_PROVENANCE = r"C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r7\vox11_change_map_provenance.json"

def classify_entry(entry):
    path = entry.get("path", "")
    status = entry.get("status", "")
    owner = entry.get("functional_owner", "OTHER")
    
    # 1. Renames
    if status == "R":
        return "renames"
    
    # 2. Build / CI / Generated / Third-Party
    if (owner in ("BUILD_CI", "SUBMODULES") or
        path.startswith(".github/") or
        path.startswith("gradle/") or
        path in ("gradlew", "gradlew.bat", ".gitattributes", ".gitignore") or
        path.endswith(".gradle") or
        path.endswith(".pro") or
        "third_party" in path or
        "exoplayer" in path.lower() and status == "A"):
        return "generated_build_third_party"
    
    # 3. VOX-owned additive
    if status == "A":
        return "vox_owned_additive"
        
    # 4. Upstream modified
    if status == "M":
        return "upstream_modified"
        
    return "ambiguous_manual"

def main():
    if not os.path.exists(INPUT_MAP):
        print(f"Error: input file {INPUT_MAP} not found")
        sys.exit(1)
        
    with open(INPUT_MAP, "r", encoding="utf-8") as f:
        data = json.load(f)
        
    changes = data.get("changes", [])
    total_files = len(changes)
    
    categories = {
        "vox_owned_additive": [],
        "upstream_modified": [],
        "generated_build_third_party": [],
        "renames": [],
        "ambiguous_manual": []
    }
    
    risk_summary = {
        "LOW": 0,
        "MEDIUM": 0,
        "HIGH": 0
    }
    
    owner_by_category = {}
    
    for c in changes:
        cat = classify_entry(c)
        c_copy = dict(c)
        c_copy["provenance_category"] = cat
        categories[cat].append(c_copy)
        
        risk = c.get("merge_risk", "LOW")
        risk_summary[risk] = risk_summary.get(risk, 0) + 1
        
        owner = c.get("functional_owner", "OTHER")
        if cat not in owner_by_category:
            owner_by_category[cat] = {}
        owner_by_category[cat][owner] = owner_by_category[cat].get(owner, 0) + 1
        
    counts = {k: len(v) for k, v in categories.items()}
    
    result = {
        "schema_version": "1.0.0",
        "generated_for": "VOX12-R7 Track D",
        "baseline_upstream": data.get("baseline_upstream"),
        "target_vox11": data.get("target_vox11"),
        "total_files_analyzed": total_files,
        "category_counts": counts,
        "risk_summary": risk_summary,
        "owner_distribution_by_category": owner_by_category,
        "categories": {
            k: [
                {
                    "path": x["path"],
                    "status": x["status"],
                    "functional_owner": x["functional_owner"],
                    "merge_risk": x["merge_risk"],
                    "strategy": x["strategy"],
                    "dependencies": x.get("dependencies", [])
                }
                for x in v
            ]
            for k, v in categories.items()
        }
    }
    
    os.makedirs(os.path.dirname(OUTPUT_PROVENANCE), exist_ok=True)
    with open(OUTPUT_PROVENANCE, "w", encoding="utf-8") as f:
        json.dump(result, f, indent=2)
        
    print(f"Successfully classified {total_files} files.")
    for cat, count in counts.items():
        print(f"  {cat}: {count}")
    print(f"Saved to {OUTPUT_PROVENANCE}")

if __name__ == "__main__":
    main()
