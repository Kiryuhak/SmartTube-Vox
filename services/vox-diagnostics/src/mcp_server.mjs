/**
 * VOX Dashboard MCP Connector (Mock & Contract Implementation)
 * Provides Model Context Protocol (MCP) tool bindings for diagnostic analysis.
 * In R10: Read-only tools supported in local/mock mode. Write tools gated fail-closed.
 */

// Simulated Mock In-Memory Store for Diagnostics & Issues
const MOCK_DIAGNOSTICS = [
  {
    id: "diag-001-c8f9",
    timestamp: "2026-11-21T06:30:00Z",
    appVersion: "32.71-vox.11-universal",
    releaseChannel: "stable",
    device: "Chromecast with Google TV (4K)",
    androidApi: 34,
    codec: "vp9 / opus",
    severity: "WARNING",
    errorCode: "AUDIO_DESYNC_LIVE",
    triageStatus: "FIXED_PENDING_VERIFICATION",
    summary: "Live stream audio drift during initial sync buffer fill",
    details: "Buffer recovered after 120ms. No stall observed.",
    authHeaderRedacted: "[REDACTED_AUTHORIZATION]",
    clientIpRedacted: "192.168.x.x"
  },
  {
    id: "diag-002-a1b2",
    timestamp: "2026-11-21T07:15:00Z",
    appVersion: "32.72-vox.12-beta.1",
    releaseChannel: "beta",
    device: "Sony Bravia 4K TV",
    androidApi: 31,
    codec: "av01 / aac",
    severity: "INFO",
    errorCode: "NONE",
    triageStatus: "RESOLVED",
    summary: "OTA check succeeded for channel beta",
    details: "Checked URL https://github.com/vox/releases/download/v12/beta.json",
    authHeaderRedacted: "[REDACTED_AUTHORIZATION]",
    clientIpRedacted: "10.0.x.x"
  }
];

const MOCK_ISSUES = [
  {
    id: "ISSUE-121",
    title: "Stable/Beta Channel Matrix Invariants (CH01-CH34)",
    status: "FIXED_PENDING_VERIFICATION",
    component: "OTA Engine",
    priority: "P0",
    revision: 3,
    evidenceRefs: ["r10_ota_callgraph.md", "r10_channel_runtime_matrix.json", "r10_ota_regression_results.json"],
    history: [
      { from: "NEW", to: "IN_PROGRESS", actor: "antigravity", timestamp: "2026-11-20T18:00:00Z", reason: "Investigating channel matrix" },
      { from: "IN_PROGRESS", to: "FIXED_PENDING_VERIFICATION", actor: "antigravity", timestamp: "2026-11-21T07:30:00Z", reason: "Host unit regression 220/220 PASS" }
    ]
  },
  {
    id: "ISSUE-122",
    title: "Staging Release Validator Continuity",
    status: "FIXED_PENDING_VERIFICATION",
    component: "Release Tools",
    priority: "P0",
    revision: 2,
    evidenceRefs: ["r10_release_validator_result.json"],
    history: [
      { from: "NEW", to: "FIXED_PENDING_VERIFICATION", actor: "antigravity", timestamp: "2026-11-21T07:40:00Z", reason: "16/16 test cases passed in offline dry run" }
    ]
  },
  {
    id: "ISSUE-123",
    title: "Patch Engine Rebase Pilot (P05/P06/P07)",
    status: "IN_PROGRESS",
    component: "Source Tooling",
    priority: "P1",
    revision: 1,
    evidenceRefs: ["r10_patch_engine_coverage.md"],
    history: [
      { from: "NEW", to: "IN_PROGRESS", actor: "antigravity", timestamp: "2026-11-21T07:45:00Z", reason: "Pilot coverage 7/172 files active" }
    ]
  },
  {
    id: "ISSUE-124",
    title: "Account Retention & Settings Persistence across OTA",
    status: "BLOCKED_OWNER_GATE",
    component: "Account Retention",
    priority: "P0",
    revision: 1,
    evidenceRefs: ["r5_account_retention_spec.md"],
    history: [
      { from: "NEW", to: "BLOCKED_OWNER_GATE", actor: "lead-engineer", timestamp: "2026-11-20T19:00:00Z", reason: "Blocked pending explicit isolated scratch AVD owner gate" }
    ],
    comments: []
  },
  {
    id: "ISSUE-125",
    title: "Dashboard 2.0 Responsive & ChatGPT MCP Transport",
    status: "FIXED_PENDING_VERIFICATION",
    component: "Dashboard",
    priority: "P1",
    revision: 2,
    evidenceRefs: ["dashboard_r12_viewport_matrix.json", "mcp_r12_protocol_version_matrix.json"],
    history: [
      { from: "NEW", to: "IN_PROGRESS", actor: "antigravity", timestamp: "2026-11-21T08:00:00Z", reason: "Visual QA across 8 viewports and Streamable HTTP upgrade in progress" },
      { from: "IN_PROGRESS", to: "FIXED_PENDING_VERIFICATION", actor: "antigravity", timestamp: "2026-11-21T08:45:00Z", reason: "Streamable HTTP 2026-07-28 & 8 viewports verified locally" }
    ],
    comments: []
  }
];

export const MCP_TOOLS_DEFINITIONS = [
  {
    name: "vox_list_diagnostics",
    description: "List diagnostic reports with optional filtering by channel, version, or severity.",
    scope: "diagnostics.read",
    parameters: {
      type: "object",
      properties: {
        channel: { type: "string", enum: ["stable", "beta", "all"] },
        severity: { type: "string" },
        limit: { type: "number", default: 20 },
        offset: { type: "number", default: 0 }
      }
    }
  },
  {
    name: "vox_get_diagnostic",
    description: "Get full details of a single diagnostic report by ID with PII redacted.",
    scope: "diagnostics.read",
    parameters: {
      type: "object",
      properties: {
        id: { type: "string" }
      },
      required: ["id"]
    }
  },
  {
    name: "vox_list_issues",
    description: "List issues and tracking items filtered by status, component, or priority.",
    scope: "issues.read",
    parameters: {
      type: "object",
      properties: {
        status: { type: "string" },
        component: { type: "string" }
      }
    }
  },
  {
    name: "vox_get_issue",
    description: "Get single issue tracking item with history and evidence references.",
    scope: "issues.read",
    parameters: {
      type: "object",
      properties: {
        id: { type: "string" }
      },
      required: ["id"]
    }
  },
  {
    name: "vox_propose_status_change",
    description: "Dry-run analysis proposing an issue status transition without mutating database.",
    scope: "issues.read",
    parameters: {
      type: "object",
      properties: {
        id: { type: "string" },
        target_status: { type: "string" },
        reason: { type: "string" },
        evidence_refs: { type: "array", items: { type: "string" } }
      },
      required: ["id", "target_status", "reason", "evidence_refs"]
    }
  },
  {
    name: "vox_update_issue_status",
    description: "Apply a status transition to an issue. Requires write scope and explicit owner authorization.",
    scope: "issues.write",
    parameters: {
      type: "object",
      properties: {
        id: { type: "string" },
        target_status: { type: "string" },
        expected_revision: { type: "number" },
        reason: { type: "string" },
        evidence_refs: { type: "array", items: { type: "string" } }
      },
      required: ["id", "target_status", "expected_revision", "reason"]
    }
  },
  {
    name: "vox_add_issue_comment",
    description: "Add an audit comment to an issue. Requires write scope and explicit owner authorization.",
    scope: "issues.write",
    parameters: {
      type: "object",
      properties: {
        id: { type: "string" },
        comment: { type: "string" }
      },
      required: ["id", "comment"]
    }
  }
];

export class VoxMcpServer {
  constructor(options = {}) {
    this.writeAuthorized = options.writeAuthorized || false;
    this.grantedScopes = new Set(options.grantedScopes || ["diagnostics.read", "issues.read"]);
  }

  handleToolCall(toolName, params) {
    // 1. Tool existence check
    const def = MCP_TOOLS_DEFINITIONS.find(t => t.name === toolName);
    if (!def) {
      return { error: `UNKNOWN_TOOL: ${toolName}`, code: 404 };
    }

    // 2. Scope check
    if (!this.grantedScopes.has(def.scope)) {
      return {
        error: `FORBIDDEN_SCOPE: Required scope '${def.scope}' was not granted to this token.`,
        code: 403
      };
    }

    // 3. Dispatch read-only tools
    switch (toolName) {
      case "vox_list_diagnostics": {
        let items = MOCK_DIAGNOSTICS;
        if (params.channel && params.channel !== "all") {
          items = items.filter(d => d.releaseChannel === params.channel);
        }
        if (params.severity) {
          items = items.filter(d => d.severity === params.severity);
        }
        return {
          total: items.length,
          items: items.slice(params.offset || 0, (params.offset || 0) + (params.limit || 20))
        };
      }

      case "vox_get_diagnostic": {
        const item = MOCK_DIAGNOSTICS.find(d => d.id === params.id);
        if (!item) {
          return { error: `DIAGNOSTIC_NOT_FOUND: ${params.id}`, code: 404 };
        }
        return { item };
      }

      case "vox_list_issues": {
        let items = MOCK_ISSUES;
        if (params.status) {
          items = items.filter(i => i.status === params.status);
        }
        if (params.component) {
          items = items.filter(i => i.component === params.component);
        }
        return { total: items.length, items };
      }

      case "vox_get_issue": {
        const item = MOCK_ISSUES.find(i => i.id === params.id);
        if (!item) {
          return { error: `ISSUE_NOT_FOUND: ${params.id}`, code: 404 };
        }
        return { item };
      }

      case "vox_propose_status_change": {
        const item = MOCK_ISSUES.find(i => i.id === params.id);
        if (!item) {
          return { error: `ISSUE_NOT_FOUND: ${params.id}`, code: 404 };
        }
        // State machine transition rule validation
        const validTransitions = {
          "NEW": ["TRIAGED"],
          "TRIAGED": ["IN_PROGRESS", "RESOLVED"],
          "IN_PROGRESS": ["FIXED_PENDING_VERIFICATION"],
          "FIXED_PENDING_VERIFICATION": ["RESOLVED", "IN_PROGRESS"],
          "RESOLVED": ["IN_PROGRESS"]
        };
        const allowed = validTransitions[item.status] || [];
        const isAllowed = allowed.includes(params.target_status);
        const hasEvidence = Array.isArray(params.evidence_refs) && params.evidence_refs.length > 0;

        return {
          dry_run: true,
          issue_id: params.id,
          current_status: item.status,
          proposed_status: params.target_status,
          current_revision: item.revision,
          is_valid_transition: isAllowed,
          has_sufficient_evidence: hasEvidence,
          verdict: isAllowed && hasEvidence ? "PROPOSAL_VALID" : "PROPOSAL_REJECTED",
          reason: isAllowed && hasEvidence
            ? `Transition from ${item.status} to ${params.target_status} is supported by evidence.`
            : `Invalid transition or missing required evidence references.`
        };
      }

      case "vox_update_issue_status":
      case "vox_add_issue_comment": {
        // Strict Fail-Closed Write Gate
        if (!this.writeAuthorized) {
          return {
            error: "WRITE_GATE_BLOCKED: Live mutations require explicit owner gate authorization and verified OAuth 2.1 PKCE write token.",
            code: 403,
            gated: true
          };
        }
        return { error: "WRITE_NOT_IMPLEMENTED_IN_R10_HOST_ONLY", code: 501 };
      }

      default:
        return { error: `UNSUPPORTED_METHOD: ${toolName}`, code: 400 };
    }
  }
}
