import json
import os

phase("Audit")

audit_scanner_cardinality_privacy_prompt = """
You are the Scanner Security, Cardinality & Privacy Auditor (Agent A) for VOX12-R60.
Independently audit the host QA log reader scanner, candidate quality audit, and cardinality decision:
1. Scanner Security & Codex Findings Remediation:
   - Verify host_qa_scanner.mjs and local_qa_importer.mjs.
   - Confirm explicit timestamp_source tracking (PAYLOAD_VERIFIED_AT, DOC_HEADER_DATE, FS_MTIME_FALLBACK, FUTURE_ANOMALY).
   - Confirm parent directory symlink checks in validateEvidencePath.
   - Confirm sanitized quarantined rejection messages (deep PII scrubbing + prompt injection neutralization).
   - Confirm persistent baseline deduplication (baselineHashes).
2. Candidate Quality Audit & Cardinality Decision:
   - Verify r60_candidate_quality_matrix.json and r60_cardinality_decision.md.
   - Confirm all 8 R58 candidate files are rigorously classified (0 DIAGNOSTIC_CANDIDATE, 2 OFFLINE_SPECIFICATION, 6 SUPPORTING_EVIDENCE).
   - STRICT INVARIANT: Confirm eligible_new_unique_count is exactly 0.
   - STRICT INVARIANT: Confirm target post-import cardinality is strictly 11 (11 + 0 = 11, NOT 19).
   - Confirm r60_eligible_batch_preview.json is empty ([]).
   - Invariant: confirm ZERO records are classified as 'LIVE_DEVICE' across all inventory and preview records.
3. Regression & Security Test Matrix:
   - Verify r60_dedup_privacy_test_matrix.json confirms 64/64 tests PASS across 4 suites (including candidate quality, scanner security, and regression tests).

Produce a structured JSON with binary gate PASS or FAIL.
"""

audit_issue_proposals_prompt = """
You are the Issue #129 Semantics, Evidence & Release Gates Auditor (Agent B) for VOX12-R60.
Independently audit the candidate revision 2 for Issue #129, supporting R58 evidence, and release gates:
1. Issue #129 Candidate Revision 2 Semantics:
   - Confirm issue129_revision2_candidate.json and r60_issue_status_diff.md.
   - Confirm candidate revision 2 is proposed based on R58 matrix D01–D12 host JVM tests (31/31 PASS: VoiceTranslatePlaybackRecoveryTest 5/5, VotAudioTrackHelperTest 14/14, VotAudioTrackMatrixD01D12Test 12/12).
   - STRICT INVARIANT: Confirm status strictly remains FIXED_PENDING_VERIFICATION (never prematurely promoted to RESOLVED on host tests alone).
   - Missing gate explicitly identified: Physical GUI verification on Android TV hardware (Owner Gate C).
   - Pinned dependencies: Yandex VOT 1.12.6 pinned.
2. Canonical Issues Continuity & Baseline Invariants:
   - Confirm Issue #127 status remains INVESTIGATING with unproven root cause (PLAYBACK127_ROOT_CAUSE: UNPROVEN_UNLESS_NEW_EVIDENCE).
   - Confirm strict isolation from 4PDA #266 (Xiaomi OTA package error) and historical PLAYER_REBUFFER event.
   - Confirm Issue #125 remains revision 6 (FIXED_VERIFIED_PENDING_DEVICE_TELEMETRY; telemetry contract is offline spec only).
   - Confirm Issue #124 remains BLOCKED_GATE_A (zero emulator/device touch).
   - Confirm CAS expected revision is 1 for Issue #129.
3. Non-Mutation & Scope Boundaries:
   - Confirm r60_issue_status_diff.md enforces non-mutation policy (candidate_only: true, owner_approval_required: true).
   - Confirm Staging deploy in R60 is NOT_RUN (Worker version 3590278c-2938-462c-8c3d-b28c10b46334, 11 diagnostics, 10 issues).
   - Confirm zero production mutations, zero hardware touch, and Cloudflare Free Tier ($0.00) strictly preserved.
   - Confirm Android release readiness strictly maintained at 45% DONE / 55% REMAINING, STRICT NO-GO.

Produce a structured JSON with binary gate PASS or FAIL.
"""

log("Starting R60 parallel read-only audit: audit_scanner_cardinality_privacy (Agent A) and audit_issue_proposals (Agent B)")

audit_results = await parallel(
    [
        ("audit_scanner_cardinality_privacy", audit_scanner_cardinality_privacy_prompt, "Scanner, Cardinality & Privacy Auditor (Agent A)"),
        ("audit_issue_proposals", audit_issue_proposals_prompt, "Issue Proposals & Release Gates Auditor (Agent B)"),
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
                    "items": {
                        "type": "object",
                        "properties": {
                            "check_name": {"type": "string"},
                            "verdict": {"type": "string", "enum": ["PASS", "FAIL", "BLOCKED"]},
                            "details": {"type": "string"}
                        },
                        "required": ["check_name", "verdict", "details"]
                    }
                },
                "findings": {"type": "array", "items": {"type": "string"}},
                "summary": {"type": "string"}
            },
            "required": ["auditor_id", "gate", "checks", "summary"]
        }
    )
)

agent_a_report = audit_results[0]
agent_b_report = audit_results[1]

log(f"Agent A gate verdict: {agent_a_report.get('gate')}")
log(f"Agent B gate verdict: {agent_b_report.get('gate')}")

phase("Consensus")

consensus_prompt = f"""
You are the Sequential Consensus Reviewer for VOX12-R60.
Reconcile and cross-verify the independent audit reports from Agent A and Agent B:

Agent A (Scanner Security, Cardinality & Privacy) Result:
{json.dumps(agent_a_report, indent=2)}

Agent B (Issue #129 Semantics & Evidence) Result:
{json.dumps(agent_b_report, indent=2)}

Verification Goals:
1. Verify agreement on Scanner Security & Codex Remediation (timestamp tracking, parent symlink rejection, sanitized quarantine, baseline dedup).
2. Verify agreement on Cardinality Decision (8 files audited, 0 DIAGNOSTIC_CANDIDATE, eligible_new_unique_count = 0, target cardinality strictly 11, NOT 19).
3. Verify agreement on Issue #129 Candidate Revision 2 (status strictly FIXED_PENDING_VERIFICATION, 31/31 host tests PASS, physical GUI gate missing, CAS expected revision 1).
4. Verify agreement on Zero Edge Mutation / Zero Staging Deploy (Cloudflare Free Tier preserved, zero device/emulator touch).
5. Produce final consensus gate: PASS, FAIL, or BLOCKED.
"""

consensus_result = await agent(
    prompt=consensus_prompt,
    role="Sequential Consensus Reviewer",
    model="flash",
    schema={
        "type": "object",
        "properties": {
            "consensus_verdict": {"type": "string", "enum": ["PASS", "FAIL", "BLOCKED"]},
            "agent_a_concurrence": {"type": "boolean"},
            "agent_b_concurrence": {"type": "boolean"},
            "gate_a_staging_import_status": {"type": "string"},
            "gate_b_issue129_status": {"type": "string"},
            "gate_c_gui_status": {"type": "string"},
            "cardinality_decision": {
                "type": "object",
                "properties": {
                    "live_baseline": {"type": "integer"},
                    "eligible_new_unique": {"type": "integer"},
                    "target_total": {"type": "integer"},
                    "blind_19_rejected": {"type": "boolean"}
                },
                "required": ["live_baseline", "eligible_new_unique", "target_total", "blind_19_rejected"]
            },
            "consensus_summary": {"type": "string"}
        },
        "required": ["consensus_verdict", "agent_a_concurrence", "agent_b_concurrence", "gate_a_staging_import_status", "gate_b_issue129_status", "gate_c_gui_status", "cardinality_decision", "consensus_summary"]
    }
)

log(f"Consensus verdict: {consensus_result.get('consensus_verdict')}")

workflow_output = {
    "workflow_milestone": "VOX12-R60",
    "workflow_type": "MULTI_AGENT_READONLY_AUDIT_AND_CONSENSUS",
    "agent_a_scanner_cardinality_privacy": agent_a_report,
    "agent_b_issue_proposals_release_gates": agent_b_report,
    "sequential_consensus_reviewer": consensus_result
}

output_path = "/home/kirill/Dev/SmartTube-VOX-Private/private-qa/evidence/vox12-r60/workflow_execution_r60.json"
os.makedirs(os.path.dirname(output_path), exist_ok=True)
with open(output_path, "w", encoding="utf-8") as f:
    json.dump(workflow_output, f, indent=2)

log(f"R60 Workflow trace written successfully to {output_path}")
