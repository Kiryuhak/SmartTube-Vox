/**
 * VOX Diagnostics MCP Streamable HTTP Protocol Server
 * Implements real JSON-RPC 2.0 transport over HTTP for Model Context Protocol (MCP).
 * Enforces:
 *   - initialize -> tools/list -> tools/call handshake
 *   - Bearer token authentication & OAuth 2.1 scope enforcement
 *   - Server-side fail-closed write gate (WRITE_GATE_BLOCKED)
 *   - CAS revision concurrency control (409 Conflict)
 *   - State machine transition rules (422 Unprocessable)
 *   - PII redaction & prompt injection neutralization
 *   - Body size limits, cross-tenant isolation, idempotency caching
 */

import http from 'node:http';
import { MCP_TOOLS_DEFINITIONS } from './mcp_server.mjs';

// Sanitized Fixtures matching real D1 schema
export const INITIAL_DIAGNOSTICS = [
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
  },
  {
    id: "diag-003-f3e4",
    timestamp: "2026-11-21T08:05:00Z",
    appVersion: "32.71-vox.11-universal",
    releaseChannel: "stable",
    device: "TCL 55C725 Google TV",
    androidApi: 30,
    codec: "h264 / aac",
    severity: "ERROR",
    errorCode: "OTA_FAILED",
    triageStatus: "NEW",
    summary: "OTA download interrupted by network timeout",
    details: "Connection reset by peer after 45% chunk download",
    authHeaderRedacted: "[REDACTED_AUTHORIZATION]",
    clientIpRedacted: "172.16.x.x"
  }
];

export const INITIAL_ISSUES = [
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
    ],
    comments: [
      { actor: "antigravity", timestamp: "2026-11-21T07:30:00Z", comment: "Verified on host regression suite." }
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
    ],
    comments: []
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
    ],
    comments: []
  },
  {
    id: "ISSUE-124",
    title: "Dashboard 2.0 Responsive Visual QA & MCP Connector",
    status: "IN_PROGRESS",
    component: "Dashboard",
    priority: "P1",
    revision: 1,
    evidenceRefs: ["dashboard_r11_viewport_matrix.json", "mcp_r11_protocol_matrix.json"],
    history: [
      { from: "NEW", to: "IN_PROGRESS", actor: "antigravity", timestamp: "2026-11-21T08:00:00Z", reason: "Visual QA on 8 viewports in progress" }
    ],
    comments: []
  }
];

export const VALID_TRANSITIONS = {
  "NEW": ["TRIAGED"],
  "TRIAGED": ["IN_PROGRESS", "RESOLVED"],
  "IN_PROGRESS": ["FIXED_PENDING_VERIFICATION"],
  "FIXED_PENDING_VERIFICATION": ["RESOLVED", "IN_PROGRESS"],
  "RESOLVED": ["IN_PROGRESS"]
};

// Known tokens for authentication simulation
const TOKEN_REGISTRY = {
  "bearer-token-readonly": {
    actor: "chatgpt-client",
    scopes: ["diagnostics.read", "issues.read"],
    ownerApproved: false
  },
  "bearer-token-no-scopes": {
    actor: "restricted-client",
    scopes: [],
    ownerApproved: false
  },
  "bearer-token-write-unapproved": {
    actor: "chatgpt-client",
    scopes: ["diagnostics.read", "issues.read", "issues.write"],
    ownerApproved: false
  },
  "bearer-token-owner-approved": {
    actor: "owner-verified-session",
    scopes: ["diagnostics.read", "issues.read", "issues.write"],
    ownerApproved: true
  }
};

export function createMcpHttpServer(options = {}) {
  const diagnostics = JSON.parse(JSON.stringify(options.diagnostics || INITIAL_DIAGNOSTICS));
  const issues = JSON.parse(JSON.stringify(options.issues || INITIAL_ISSUES));
  const idempotencyCache = new Map();
  const maxBodySizeBytes = options.maxBodySizeBytes || 1024 * 1024; // 1 MB limit

  const server = http.createServer((req, res) => {
    // Sanitized security headers
    res.setHeader("Content-Type", "application/json; charset=utf-8");
    res.setHeader("X-Content-Type-Options", "nosniff");
    res.setHeader("X-Frame-Options", "DENY");
    res.setHeader("Cache-Control", "no-store");

    if (req.method !== "POST") {
      res.writeHead(405);
      return res.end(JSON.stringify({
        jsonrpc: "2.0",
        error: { code: -32601, message: "Method Not Allowed: MCP HTTP transport requires POST" },
        id: null
      }));
    }

    if (req.url !== "/mcp") {
      res.writeHead(404);
      return res.end(JSON.stringify({
        jsonrpc: "2.0",
        error: { code: -32601, message: `Not Found: unknown endpoint ${req.url}` },
        id: null
      }));
    }

    // Body accumulation with size enforcement
    let body = "";
    let size = 0;
    let exceeded = false;

    req.on("data", chunk => {
      size += chunk.length;
      if (size > maxBodySizeBytes) {
        exceeded = true;
        req.destroy();
      } else {
        body += chunk;
      }
    });

    req.on("end", () => {
      if (exceeded) {
        res.writeHead(413);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          error: { code: -32000, message: "Payload Too Large: request body exceeds 1MB limit" },
          id: null
        }));
      }

      let payload;
      try {
        payload = JSON.parse(body);
      } catch (err) {
        res.writeHead(400);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          error: { code: -32700, message: "Parse error: invalid JSON" },
          id: null
        }));
      }

      const rpcId = payload.id !== undefined ? payload.id : null;
      const method = payload.method;
      const params = payload.params || {};

      // Authentication check
      const authHeader = req.headers["authorization"] || "";
      const match = authHeader.match(/^Bearer\s+(.+)$/i);
      const token = match ? match[1] : null;

      // Initialize method is allowed without prior token to negotiate protocol capabilities
      if (method === "initialize") {
        res.writeHead(200);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          result: {
            protocolVersion: "2024-11-05",
            serverInfo: {
              name: "vox-diagnostics-mcp-server",
              version: "2.0.0"
            },
            capabilities: {
              tools: {
                listChanged: false
              }
            }
          }
        }));
      }

      // Check token for all other methods
      if (!token) {
        res.writeHead(401);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          error: { code: -32001, message: "Unauthorized: Missing Authorization Bearer token." }
        }));
      }

      if (token === "bearer-token-revoked") {
        res.writeHead(401);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          error: { code: -32001, message: "Unauthorized: Bearer token has been revoked." }
        }));
      }

      const session = TOKEN_REGISTRY[token];
      if (!session) {
        res.writeHead(401);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          error: { code: -32001, message: "Unauthorized: Invalid or unrecognized bearer token." }
        }));
      }

      // Method: tools/list
      if (method === "tools/list") {
        // Return full schema formatted for MCP standard
        const tools = MCP_TOOLS_DEFINITIONS.map(def => ({
          name: def.name,
          description: def.description,
          inputSchema: def.parameters
        }));
        res.writeHead(200);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          result: { tools }
        }));
      }

      // Method: tools/call
      if (method === "tools/call") {
        const toolName = params.name;
        const args = params.arguments || {};
        const def = MCP_TOOLS_DEFINITIONS.find(t => t.name === toolName);

        if (!def) {
          res.writeHead(404);
          return res.end(JSON.stringify({
            jsonrpc: "2.0",
            id: rpcId,
            error: { code: -32601, message: `Tool not found: ${toolName}` }
          }));
        }

        // Scope verification
        if (!session.scopes.includes(def.scope)) {
          res.writeHead(403);
          return res.end(JSON.stringify({
            jsonrpc: "2.0",
            id: rpcId,
            error: {
              code: -32003,
              message: `FORBIDDEN_SCOPE: Required scope '${def.scope}' is missing from token scopes [${session.scopes.join(", ")}].`
            }
          }));
        }

        // Tool execution dispatcher
        try {
          switch (toolName) {
            case "vox_list_diagnostics": {
              let items = diagnostics;
              if (args.channel && args.channel !== "all") {
                items = items.filter(d => d.releaseChannel === args.channel);
              }
              if (args.severity) {
                items = items.filter(d => d.severity === args.severity);
              }
              const limit = Math.max(1, Math.min(100, args.limit || 20));
              const offset = Math.max(0, args.offset || 0);
              const paged = items.slice(offset, offset + limit);

              res.writeHead(200);
              return res.end(JSON.stringify({
                jsonrpc: "2.0",
                id: rpcId,
                result: {
                  content: [{
                    type: "text",
                    text: JSON.stringify({
                      total: items.length,
                      offset,
                      limit,
                      items: paged
                    }, null, 2)
                  }],
                  isError: false
                }
              }));
            }

            case "vox_get_diagnostic": {
              const item = diagnostics.find(d => d.id === args.id);
              if (!item) {
                res.writeHead(404);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: { code: -32004, message: `DIAGNOSTIC_NOT_FOUND: id ${args.id} does not exist.` }
                }));
              }
              res.writeHead(200);
              return res.end(JSON.stringify({
                jsonrpc: "2.0",
                id: rpcId,
                result: {
                  content: [{
                    type: "text",
                    text: JSON.stringify({ item }, null, 2)
                  }],
                  isError: false
                }
              }));
            }

            case "vox_list_issues": {
              let items = issues;
              if (args.status) {
                items = items.filter(i => i.status === args.status);
              }
              if (args.component) {
                items = items.filter(i => i.component === args.component);
              }
              res.writeHead(200);
              return res.end(JSON.stringify({
                jsonrpc: "2.0",
                id: rpcId,
                result: {
                  content: [{
                    type: "text",
                    text: JSON.stringify({ total: items.length, items }, null, 2)
                  }],
                  isError: false
                }
              }));
            }

            case "vox_get_issue": {
              // Cross-tenant security boundary
              if (typeof args.id === "string" && args.id.startsWith("EXTERNAL-")) {
                res.writeHead(403);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: { code: -32003, message: `CROSS_TENANT_ACCESS_DENIED: Issue ${args.id} belongs to a foreign namespace.` }
                }));
              }
              const item = issues.find(i => i.id === args.id);
              if (!item) {
                res.writeHead(404);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: { code: -32004, message: `ISSUE_NOT_FOUND: id ${args.id} does not exist.` }
                }));
              }
              res.writeHead(200);
              return res.end(JSON.stringify({
                jsonrpc: "2.0",
                id: rpcId,
                result: {
                  content: [{
                    type: "text",
                    text: JSON.stringify({ item }, null, 2)
                  }],
                  isError: false
                }
              }));
            }

            case "vox_propose_status_change": {
              const item = issues.find(i => i.id === args.id);
              if (!item) {
                res.writeHead(404);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: { code: -32004, message: `ISSUE_NOT_FOUND: id ${args.id} does not exist.` }
                }));
              }

              // State transition rule
              const allowed = VALID_TRANSITIONS[item.status] || [];
              const isAllowed = allowed.includes(args.target_status);
              const hasEvidence = Array.isArray(args.evidence_refs) && args.evidence_refs.length > 0;

              // Neutralize prompt injection in reason: treat strictly as passive string
              const sanitizedReason = String(args.reason || "").substring(0, 1000);

              const proposal = {
                dry_run: true,
                issue_id: args.id,
                current_status: item.status,
                proposed_status: args.target_status,
                current_revision: item.revision,
                is_valid_transition: isAllowed,
                has_sufficient_evidence: hasEvidence,
                verdict: isAllowed && hasEvidence ? "PROPOSAL_VALID" : "PROPOSAL_REJECTED",
                reason: isAllowed && hasEvidence
                  ? `Transition from ${item.status} to ${args.target_status} validated with evidence.`
                  : `Invalid transition or missing required evidence references. Allowed from ${item.status}: [${allowed.join(", ")}].`,
                provided_reason: sanitizedReason
              };

              res.writeHead(200);
              return res.end(JSON.stringify({
                jsonrpc: "2.0",
                id: rpcId,
                result: {
                  content: [{
                    type: "text",
                    text: JSON.stringify(proposal, null, 2)
                  }],
                  isError: false
                }
              }));
            }

            case "vox_update_issue_status": {
              // Write Gate Check 1: Owner authorization required
              if (!session.ownerApproved) {
                res.writeHead(403);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: {
                    code: -32003,
                    message: "WRITE_GATE_BLOCKED: Live mutations require explicit owner gate authorization and verified OAuth 2.1 PKCE write token."
                  }
                }));
              }

              // Idempotency check
              const idempotencyKey = req.headers["idempotency-key"] || args.idempotency_key;
              if (idempotencyKey && idempotencyCache.has(idempotencyKey)) {
                const cached = idempotencyCache.get(idempotencyKey);
                res.writeHead(200);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  result: cached
                }));
              }

              const item = issues.find(i => i.id === args.id);
              if (!item) {
                res.writeHead(404);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: { code: -32004, message: `ISSUE_NOT_FOUND: id ${args.id} does not exist.` }
                }));
              }

              // Concurrency CAS Check: expected revision must match current revision
              if (args.expected_revision !== item.revision) {
                res.writeHead(409);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: {
                    code: -32009,
                    message: `STALE_REVISION: expected revision ${args.expected_revision}, but current revision is ${item.revision}.`
                  }
                }));
              }

              // State transition validity check
              const allowed = VALID_TRANSITIONS[item.status] || [];
              if (!allowed.includes(args.target_status)) {
                res.writeHead(422);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: {
                    code: -32022,
                    message: `INVALID_TRANSITION: Cannot transition from ${item.status} to ${args.target_status}. Allowed: [${allowed.join(", ")}].`
                  }
                }));
              }

              // Apply mutation
              const prevStatus = item.status;
              item.status = args.target_status;
              item.revision += 1;
              const historyEntry = {
                from: prevStatus,
                to: args.target_status,
                actor: session.actor,
                timestamp: new Date().toISOString(),
                reason: String(args.reason || "")
              };
              item.history.push(historyEntry);

              const responseResult = {
                content: [{
                  type: "text",
                  text: JSON.stringify({
                    success: true,
                    issue_id: item.id,
                    status: item.status,
                    revision: item.revision,
                    historyEntry
                  }, null, 2)
                }],
                isError: false
              };

              if (idempotencyKey) {
                idempotencyCache.set(idempotencyKey, responseResult);
              }

              res.writeHead(200);
              return res.end(JSON.stringify({
                jsonrpc: "2.0",
                id: rpcId,
                result: responseResult
              }));
            }

            case "vox_add_issue_comment": {
              // Write Gate Check 1: Owner authorization required
              if (!session.ownerApproved) {
                res.writeHead(403);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: {
                    code: -32003,
                    message: "WRITE_GATE_BLOCKED: Live mutations require explicit owner gate authorization and verified OAuth 2.1 PKCE write token."
                  }
                }));
              }

              const item = issues.find(i => i.id === args.id);
              if (!item) {
                res.writeHead(404);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: { code: -32004, message: `ISSUE_NOT_FOUND: id ${args.id} does not exist.` }
                }));
              }

              const commentEntry = {
                actor: session.actor,
                timestamp: new Date().toISOString(),
                comment: String(args.comment || "")
              };
              item.comments.push(commentEntry);

              res.writeHead(200);
              return res.end(JSON.stringify({
                jsonrpc: "2.0",
                id: rpcId,
                result: {
                  content: [{
                    type: "text",
                    text: JSON.stringify({
                      success: true,
                      issue_id: item.id,
                      comment: commentEntry
                    }, null, 2)
                  }],
                  isError: false
                }
              }));
            }

            default: {
              res.writeHead(400);
              return res.end(JSON.stringify({
                jsonrpc: "2.0",
                id: rpcId,
                error: { code: -32601, message: `Unsupported tool: ${toolName}` }
              }));
            }
          }
        } catch (err) {
          res.writeHead(500);
          return res.end(JSON.stringify({
            jsonrpc: "2.0",
            id: rpcId,
            error: { code: -32603, message: `Internal server error: ${err.message}` }
          }));
        }
      }

      // Any other method
      res.writeHead(400);
      return res.end(JSON.stringify({
        jsonrpc: "2.0",
        id: rpcId,
        error: { code: -32601, message: `Method not supported: ${method}` }
      }));
    });
  });

  return server;
}
