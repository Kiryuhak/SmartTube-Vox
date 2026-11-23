import json
import os

phase("Audit")

audit_privacy_prompt = """
You are the Snapshot Privacy & Security Auditor (Agent A) for VOX12-R55.
Independently audit the proposed snapshot records (VOX-HOST-R52-01 and VOX-HOST-R53-01) and Issue #125 revision 5:
1. Source Provenance: source_kind is strictly 'HOST_QA_EVIDENCE', data_mode is strictly 'HISTORICAL_SNAPSHOT'. No live Android device telemetry is claimed or misrepresented.
2. High-Risk Payload Policy: Zero raw Authorization headers, cookies, Bearer tokens, or IP addresses in the diagnostic payload. Summary metrics only.
3. Size & Boundary: Input files adhere to the 5MB ceiling. Path traversal and symlinks are defended.
4. Prompt Injection Neutralization: All directives sanitized to inert markers.
5. Deterministic Hashing: Evidence digests match verified ledger (R52: 361fc64a5001b923f269bccf3f32752fde31a0a7b9b9b4ae4ab3fcfdd4a914d2, R53: 19d3f3dc37413e6e3e3733b5dc1e3ea95dcb0bed02b8031abc57a1530fb38fd6).
6. Idempotency: Duplicate suppression via hash matching confirmed.

Produce a structured JSON with binary gate PASS or FAIL.
"""

audit_mcp_prompt = """
You are the Staging MCP Compatibility Auditor (Agent B) for VOX12-R55.
Audit the Cloudflare Staging Worker MCP contract and baseline state:
1. Live Baseline: Staging Worker edge memory holds exactly 9 diagnostics (7 historical + 2 synthetic) and 10 canonical issues.
2. Issue #125 Baseline: Revision 4 is live with status 'FIXED_PENDING_LIVE_VERIFICATION' (noting R54 documentation variance resolved).
3. Read-Only MCP Surface: Exact 4 tools published: vox_list_diagnostics, vox_get_diagnostic, vox_list_issues, vox_get_issue.
4. Security Invariants: No new OAuth scopes introduced. No mutation/write tools exposed to ChatGPT (-32003 fail-closed write gate).
5. Rollback Target: c4b03ec8-9e31-4dbf-9ba3-011e3a5c1c7f validated as immediate rollback candidate.
6. Zero-Touch Boundary: OnePlus (port 5039), TVs, emulators, and production Cloudflare (production D1 vox_diagnostics_db, KV, R2) are 100% untouched.

Produce a structured JSON with binary gate PASS or FAIL.
"""

log("Starting R55 parallel read-only preflight: audit_snapshot_privacy and audit_staging_mcp_compat")

audit_results = await parallel(
    [
        ("audit_snapshot_privacy", audit_privacy_prompt, "Snapshot Privacy Auditor (Agent A)"),
        ("audit_staging_mcp_compat", audit_mcp_prompt, "Staging MCP Compatibility Auditor (Agent B)"),
    ],
    lambda item: agent(
        prompt=item[1],
        role=item[2],
        model="flash",
        schema={
            "type": "object",
            "properties": {
                "auditor_id": {"type": "string"},
                "gate": {"type": "string", "enum": ["PASS", "FAIL"]},
                "checks": {
                    "type": "array",
                    "items": {"type": "string"}
                },
                "evidence_hashes": {
                    "type": "array",
                    "items": {"type": "string"}
                },
                "summary": {"type": "string"}
            },
            "required": ["auditor_id", "gate", "checks", "evidence_hashes", "summary"]
        }
    )
)

log(f"Parallel preflight audit completed with {len(audit_results)} auditor responses.")

phase("Review & Handoff")

reviewer_prompt = f"""
You are the Consensus Gate Reviewer for VOX12-R55.
Audit results received:
Agent A (Privacy & Provenance): {json.dumps(audit_results[0])}
Agent B (MCP Compatibility & Baseline): {json.dumps(audit_results[1])}

Evaluate:
1. Do both Agent A and Agent B report gate = PASS?
2. Has the Owner sent explicit written approval in the current session authorizing deployment? (Fact: The user provided only the prompt file without approval phrase; therefore OWNER_APPROVAL is BLOCKED/PENDING).
3. Confirm that Staging Ingestion remains strictly BLOCKED_OWNER_APPROVAL_REQUIRED with zero staging mutations performed.
4. Confirm that FRESH_DATA_IN_CHATGPT = NO strictly maintained.
5. Confirm hardware zero-touch invariants.

Synthesize a final consensus report.
"""

final_consensus = await agent(
    prompt=reviewer_prompt,
    role="Consensus Gate Reviewer",
    model="flash",
    schema={
        "type": "object",
        "properties": {
            "preflight_verdict": {"type": "string", "enum": ["PASS", "FAIL"]},
            "owner_approval_status": {"type": "string"},
            "staging_deployment_action": {"type": "string"},
            "chatgpt_fresh_data_status": {"type": "string"},
            "live_device_telemetry_status": {"type": "string"},
            "hardware_zero_touch_confirmed": {"type": "boolean"},
            "summary": {"type": "string"}
        },
        "required": [
            "preflight_verdict",
            "owner_approval_status",
            "staging_deployment_action",
            "chatgpt_fresh_data_status",
            "live_device_telemetry_status",
            "hardware_zero_touch_confirmed",
            "summary"
        ]
    }
)

log(f"Consensus reviewer preflight verdict: {final_consensus.get('preflight_verdict')}")
log(f"Owner approval status: {final_consensus.get('owner_approval_status')}")

execution_report = {
    "workflow_id": "VOX12-R55-DYNAMIC-WORKFLOW",
    "engine": "Antigravity Dynamic Workflow (Python 3)",
    "phases": ["Audit", "Review & Handoff"],
    "auditors": audit_results,
    "review_consensus": final_consensus
}

output_path = "/home/kirill/Dev/SmartTube-VOX-Private/private-qa/evidence/vox12-r55/workflow_execution_r55.json"
os.makedirs(os.path.dirname(output_path), exist_ok=True)
with open(output_path, "w", encoding="utf-8") as f:
    json.dump(execution_report, f, indent=2)

log(f"R55 Workflow execution report successfully written to {output_path}")
print(json.dumps(execution_report, indent=2))
