import json
import os

phase("Audit")

audit_mcp_prompt = """
You are the MCP & Freshness Auditor for VOX12-R53.
Review the following state:
1. Issue #125 status: The ChatGPT MCP connectivity issue was resolved in R52. All 4 read-only tools (search_reports, get_report, get_system_status, get_active_incidents) return HTTP 200 and comply with MCP 2026-07-28 streamable HTTP discovery. Issue #125 is split into #125-MCP-CONNECTIVITY (VERIFIED) and #125-FRESH-INGESTION (PENDING).
2. Freshness state: Staging Worker edge memory holds diagnostics last ingested at 2026-11-21T18:00:00Z (STALE, >24h).
3. ChatGPT freshness: FRESH_DATA_IN_CHATGPT = NO strictly maintained until explicit Owner Gate authorization.
4. Production/Hardware boundary: OnePlus (port 5039), TVs, emulators, production D1/KV/R2 strictly ZERO-TOUCH.

Validate these points and call finish with your structured audit result.
"""

audit_ingestion_prompt = """
You are the Local QA Importer Auditor for VOX12-R53.
Review the following state:
1. Local QA Importer (services/vox-diagnostics/src/local_qa_importer.mjs):
   - Strict allowlisting of evidence roots (R45-R53).
   - Rejection of sibling directory prefix attacks (NEG-06) and symbolic links (NEG-07).
   - Rejection of path traversal (NEG-01) and forbidden patterns (.apk, .keystore, .env, .sql) (NEG-03).
   - Deep recursive PII scrubbing (IPs, tokens, Bearer, cookies) and prompt-injection neutralization.
   - Deterministic SHA-256 evidence hashing and freshness classification (POS-04).
2. Test suite (services/vox-diagnostics/test/dashboard_r53_importer.test.mjs): 14/14 tests passing.
3. Codex CLI review (private-qa/evidence/vox12-r53/codex-review-r53.md) conducted in read-only sandbox.

Validate these points and call finish with your structured audit result.
"""

log("Starting parallel audit subagents: audit_mcp_freshness and audit_local_ingestion")

audit_results = await parallel(
    [
        ("audit_mcp_freshness", audit_mcp_prompt, "MCP & Freshness Auditor"),
        ("audit_local_ingestion", audit_ingestion_prompt, "Local QA Importer Auditor"),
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
You are the Workflow Reviewer & Handoff Agent for VOX12-R53.
Audit results received:
Auditor 1: {json.dumps(audit_results[0])}
Auditor 2: {json.dumps(audit_results[1])}

Evaluate:
1. Are both audit branches PASS?
2. Is issue #125 properly split (#125-MCP-CONNECTIVITY: VERIFIED, #125-FRESH-INGESTION: PENDING)?
3. Is FRESH_DATA_IN_CHATGPT = NO confirmed?
4. Is Staging Ingestion blocked by Owner Gate (BLOCKED_OWNER_APPROVAL_REQUIRED)?
5. Are all hardware and production zero-touch constraints confirmed?

Produce a structured final review consensus.
"""

final_consensus = await agent(
    prompt=reviewer_prompt,
    role="Workflow Reviewer & Handoff",
    model="flash",
    schema={
        "type": "object",
        "properties": {
            "overall_verdict": {"type": "string"},
            "mcp_connectivity_status": {"type": "string"},
            "freshness_gap_status": {"type": "string"},
            "staging_ingestion_gate": {"type": "string"},
            "local_importer_status": {"type": "string"},
            "hardware_zero_touch_confirmed": {"type": "boolean"},
            "summary": {"type": "string"}
        },
        "required": [
            "overall_verdict",
            "mcp_connectivity_status",
            "freshness_gap_status",
            "staging_ingestion_gate",
            "local_importer_status",
            "hardware_zero_touch_confirmed",
            "summary"
        ]
    }
)

log(f"Workflow Reviewer verdict: {final_consensus.get('overall_verdict')}")

execution_report = {
    "workflow_id": "VOX12-R53-DYNAMIC-WORKFLOW",
    "engine": "Antigravity Dynamic Workflow (Python 3)",
    "phases": ["Audit", "Review & Handoff"],
    "auditors": audit_results,
    "review_consensus": final_consensus
}

output_path = "/home/kirill/Dev/SmartTube-VOX-Private/private-qa/evidence/vox12-r53/r53_workflow_execution.json"
os.makedirs(os.path.dirname(output_path), exist_ok=True)
with open(output_path, "w", encoding="utf-8") as f:
    json.dump(execution_report, f, indent=2)

log(f"Workflow execution report successfully written to {output_path}")
print(json.dumps(execution_report, indent=2))
