import json
import os

phase("Audit")

audit_importer_prompt = """
You are the Importer Security Auditor for VOX12-R54.
Audit the host-only QA evidence importer (services/vox-diagnostics/src/local_qa_importer.mjs) and its test suite (services/vox-diagnostics/test/dashboard_r53_importer.test.mjs).
Verify:
1. Sibling directory prefix containment: ensures paths match allowlist root exactly or have directory separator boundary.
2. Symlink rejection: fs.lstatSync detects and blocks symbolic links prior to read.
3. Bounded input: 5MB maximum file size limit strictly enforced.
4. Duplicate suppression and idempotency: identical evidence hashes skip duplicate creation with SKIPPED_DUPLICATE audit log.
5. PII scrubbing, zero shell execution, prompt injection neutralization, and data_mode: 'HISTORICAL_SNAPSHOT' distinction.
6. Test suite execution: 16/16 tests passing.

Return a structured JSON with your findings.
"""

audit_freshness_prompt = """
You are the Dashboard Freshness & Evidence Auditor for VOX12-R54.
Audit the Staging Worker state and issue #125:
1. Current edge state: 9 diagnostics, 10 canonical issues last ingested at 2026-11-21T18:00:00Z (STALE, >35h old).
2. MCP tools naming reconciliation: Canonical tools are vox_list_diagnostics, vox_get_diagnostic, vox_list_issues, vox_get_issue (not informal generic aliases).
3. Issue #125 dual axes: #125-MCP-CONNECTIVITY is VERIFIED (via R52 live trace), #125-FRESH-INGESTION is PENDING_OWNER_APPROVAL.
4. Staging Ingestion Gate: status remains strictly BLOCKED_OWNER_APPROVAL_REQUIRED with FRESH_DATA_IN_CHATGPT = NO until approved.
5. Zero-touch boundary: OnePlus (port 5039), TVs, emulators, and production Cloudflare remain 100% untouched.

Return a structured JSON with your findings.
"""

log("Starting R54 parallel read-only audits: audit_importer_security and audit_dashboard_freshness")

audit_results = await parallel(
    [
        ("audit_importer_security", audit_importer_prompt, "Importer Security Auditor"),
        ("audit_dashboard_freshness", audit_freshness_prompt, "Dashboard Freshness Auditor"),
    ],
    lambda item: agent(
        prompt=item[1],
        role=item[2],
        model="flash",
        schema={
            "type": "object",
            "properties": {
                "auditor_id": {"type": "string"},
                "status": {"type": "string"},
                "checks": {
                    "type": "array",
                    "items": {"type": "string"}
                },
                "verdict": {"type": "string"}
            },
            "required": ["auditor_id", "status", "checks", "verdict"]
        }
    )
)

log(f"Parallel audit completed with {len(audit_results)} auditor responses.")

phase("Review & Handoff")

reviewer_prompt = f"""
You are the Workflow Consensus Reviewer for VOX12-R54.
Audit results received:
Auditor 1: {json.dumps(audit_results[0])}
Auditor 2: {json.dumps(audit_results[1])}

Synthesize a final consensus verdict on R54 Preflight:
1. Confirm both audit branches PASS.
2. Confirm Staging Ingestion remains BLOCKED_OWNER_APPROVAL_REQUIRED (zero write operations to staging in R54).
3. Confirm FRESH_DATA_IN_CHATGPT = NO strictly maintained.
4. Confirm hardware and production zero-touch boundary.
"""

final_consensus = await agent(
    prompt=reviewer_prompt,
    role="Workflow Reviewer & Handoff",
    model="flash",
    schema={
        "type": "object",
        "properties": {
            "overall_verdict": {"type": "string"},
            "importer_security_status": {"type": "string"},
            "dashboard_freshness_status": {"type": "string"},
            "staging_ingestion_gate": {"type": "string"},
            "chatgpt_fresh_data": {"type": "string"},
            "hardware_zero_touch_confirmed": {"type": "boolean"},
            "summary": {"type": "string"}
        },
        "required": [
            "overall_verdict",
            "importer_security_status",
            "dashboard_freshness_status",
            "staging_ingestion_gate",
            "chatgpt_fresh_data",
            "hardware_zero_touch_confirmed",
            "summary"
        ]
    }
)

log(f"Consensus reviewer verdict: {final_consensus.get('overall_verdict')}")

execution_report = {
    "workflow_id": "VOX12-R54-DYNAMIC-WORKFLOW",
    "engine": "Antigravity Dynamic Workflow (Python 3)",
    "phases": ["Audit", "Review & Handoff"],
    "auditors": audit_results,
    "review_consensus": final_consensus
}

output_path = "/home/kirill/Dev/SmartTube-VOX-Private/private-qa/evidence/vox12-r54/workflow_execution_r54.json"
os.makedirs(os.path.dirname(output_path), exist_ok=True)
with open(output_path, "w", encoding="utf-8") as f:
    json.dump(execution_report, f, indent=2)

log(f"R54 Workflow execution report successfully written to {output_path}")
print(json.dumps(execution_report, indent=2))
