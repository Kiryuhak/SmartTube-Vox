/**
 * VOX Diagnostics MCP Streamable HTTP Protocol Server
 * Implements standard Model Context Protocol (MCP) Streamable HTTP transport:
 * Specifications supported:
 *   - 2026-07-28 (Modern Streamable HTTP)
 *   - 2025-03-26 (Initial Streamable HTTP)
 *   - 2024-11-05 (Backward-compatible HTTP+SSE fallback)
 *
 * Enforces:
 *   - Dynamic protocol version negotiation via MCP-Protocol-Version header and params
 *   - Session ID lifecycle via Mcp-Session-Id header
 *   - CORS preflight handling for OPTIONS /mcp
 *   - OAuth 2.1 Protected Resource Metadata (GET /.well-known/oauth-protected-resource)
 *   - Streamable HTTP SSE / health ping (GET /mcp)
 *   - JSON-RPC notifications (requests without id -> HTTP 204 No Content)
 *   - Bearer token authentication & OAuth 2.1 scope enforcement
 *   - Server-side fail-closed write gate (WRITE_GATE_BLOCKED)
 *   - CAS revision concurrency control (409 Conflict)
 *   - State machine transition rules (422 Unprocessable)
 *   - Deep recursive PII redaction across nested objects, query strings, logs, device IDs
 *   - Body size limits, cross-tenant isolation, idempotency caching
 */

import http from 'node:http';
import crypto from 'node:crypto';
import { MCP_TOOLS_DEFINITIONS } from './mcp_server.mjs';

export const SUPPORTED_PROTOCOL_VERSIONS = [
  "2026-07-28",
  "2025-03-26",
  "2024-11-05"
];
export const DEFAULT_PROTOCOL_VERSION = "2026-07-28";

// Deep Recursive PII Sanitizer
export function sanitizePii(data) {
  if (data === null || data === undefined) return data;
  if (typeof data === "number" || typeof data === "boolean") return data;

  if (typeof data === "string") {
    let s = data;
    // 1. Authorization Bearer tokens
    s = s.replace(/Bearer\s+[A-Za-z0-9_\-\.~+/]+=*/gi, "Bearer [REDACTED_BEARER]");
    // 2. Sensitive query string params (token, key, secret, auth, password)
    s = s.replace(/([?&](?:token|key|secret|auth|api_key|password)=)[^&]*/gi, "$1[REDACTED]");
    // 3. API keys and passwords in key-value text
    s = s.replace(/((?:api[_-]?key|access[_-]?token|secret|password|passwd|auth[_-]?token)\s*[:=]\s*["']?)[A-Za-z0-9_\-\.~+/]{8,}(["']?)/gi, "$1[REDACTED]$2");
    // 4. Google API keys & tokens (AIza..., ya29...)
    s = s.replace(/\bAIza[0-9A-Za-z-_]{35}\b/g, "[REDACTED_GOOGLE_API_KEY]");
    s = s.replace(/\bya29\.[0-9A-Za-z-_]+\b/g, "[REDACTED_OAUTH_TOKEN]");
    // 5. MAC addresses
    s = s.replace(/\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b/g, "[REDACTED_MAC]");
    // 6. Device Serial / IMEI
    s = s.replace(/((?:serial|imei|device_id|android_id)\s*[:=]\s*["']?)[A-Za-z0-9_-]{8,}(["']?)/gi, "$1[REDACTED_DEVICE_ID]$2");
    // 7. Cookies
    s = s.replace(/((?:cookie|set-cookie|sessionid)\s*[:=]\s*)[^\r\n;]+/gi, "$1[REDACTED_COOKIE]");
    // 8. IPv4 private/public redaction (mask last two octets)
    s = s.replace(/\b(\d{1,3}\.\d{1,3})\.\d{1,3}\.\d{1,3}\b/g, "$1.x.x");
    return s;
  }

  if (Array.isArray(data)) {
    return data.map(item => sanitizePii(item));
  }

  if (typeof data === "object") {
    const clean = {};
    for (const [key, val] of Object.entries(data)) {
      const lower = key.toLowerCase();
      if (typeof val === "string" && val.startsWith("[REDACTED")) {
        clean[key] = val;
      } else if (lower.includes("auth") || lower.includes("cookie") || lower.includes("password") || lower.includes("secret") || lower.includes("token")) {
        clean[key] = "[REDACTED_SECURITY_FIELD]";
      } else {
        clean[key] = sanitizePii(val);
      }
    }
    return clean;
  }

  return data;
}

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
    details: "Buffer recovered after 120ms. No stall observed. Trace log: auth=Bearer secret_abc123456789 from ip 192.168.1.55",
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
    details: "Checked URL https://github.com/vox/releases/download/v12/beta.json with token=tok_9988776655",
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
    details: "Connection reset by peer after 45% chunk download. Device serial=SN9876543210MAC=00:1A:2B:3C:4D:5E",
    authHeaderRedacted: "[REDACTED_AUTHORIZATION]",
    clientIpRedacted: "172.16.x.x"
  }
];

// Disambiguated Issues Registry:
// ISSUE-124: Account Retention & Settings Persistence across OTA (P0, BLOCKED_OWNER_GATE)
// ISSUE-125: Dashboard 2.0 Responsive & ChatGPT MCP Transport (P1, FIXED_PENDING_VERIFICATION)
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

export const VALID_TRANSITIONS = {
  "NEW": ["TRIAGED", "BLOCKED_OWNER_GATE"],
  "TRIAGED": ["IN_PROGRESS", "RESOLVED"],
  "IN_PROGRESS": ["FIXED_PENDING_VERIFICATION", "TRIAGED"],
  "FIXED_PENDING_VERIFICATION": ["RESOLVED", "IN_PROGRESS"],
  "RESOLVED": ["IN_PROGRESS"],
  "BLOCKED_OWNER_GATE": ["NEW", "IN_PROGRESS"]
};

// Known tokens for authentication simulation
const TOKEN_REGISTRY = {
  "bearer-token-readonly": {
    actor: "chatgpt-client",
    scopes: ["diagnostics.read", "issues.read", "issues.propose"],
    ownerApproved: false
  },
  "bearer-token-no-scopes": {
    actor: "restricted-client",
    scopes: [],
    ownerApproved: false
  },
  "bearer-token-write-unapproved": {
    actor: "chatgpt-client",
    scopes: ["diagnostics.read", "issues.read", "issues.propose", "issues.write", "issues.comment"],
    ownerApproved: false
  },
  "bearer-token-owner-approved": {
    actor: "owner-verified-session",
    scopes: ["diagnostics.read", "issues.read", "issues.propose", "issues.write", "issues.comment"],
    ownerApproved: true
  },
  "bearer-token-expired": {
    actor: "expired-client",
    expired: true,
    scopes: ["diagnostics.read"],
    ownerApproved: false
  },
  "bearer-token-wrong-audience": {
    actor: "foreign-audience-client",
    wrongAudience: true,
    scopes: ["diagnostics.read"],
    ownerApproved: false
  }
};

function negotiateProtocolVersion(requestedVersion) {
  if (!requestedVersion) return DEFAULT_PROTOCOL_VERSION;
  if (SUPPORTED_PROTOCOL_VERSIONS.includes(requestedVersion)) {
    return requestedVersion;
  }
  // Client requested unknown/unsupported version; return best supported
  return DEFAULT_PROTOCOL_VERSION;
}

export function createMcpHttpServer(options = {}) {
  const diagnostics = JSON.parse(JSON.stringify(options.diagnostics || INITIAL_DIAGNOSTICS));
  const issues = JSON.parse(JSON.stringify(options.issues || INITIAL_ISSUES));
  const idempotencyCache = new Map();
  const maxBodySizeBytes = options.maxBodySizeBytes || 1024 * 1024; // 1 MB limit

  const server = http.createServer((req, res) => {
    // Determine requested protocol version from header
    const requestedHeaderVersion = req.headers["mcp-protocol-version"];
    let negotiatedVersion = negotiateProtocolVersion(requestedHeaderVersion);

    // Session ID management
    const clientSessionId = req.headers["mcp-session-id"];
    const sessionId = clientSessionId || `vox-mcp-session-${crypto.randomBytes(8).toString('hex')}`;

    // Base sanitized security and MCP headers
    res.setHeader("X-Content-Type-Options", "nosniff");
    res.setHeader("X-Frame-Options", "DENY");
    res.setHeader("Cache-Control", "no-store");
    res.setHeader("MCP-Protocol-Version", negotiatedVersion);
    res.setHeader("Mcp-Session-Id", sessionId);

    // Standard CORS Preflight handler
    if (req.method === "OPTIONS") {
      res.setHeader("Access-Control-Allow-Origin", "*");
      res.setHeader("Access-Control-Allow-Methods", "POST, GET, OPTIONS");
      res.setHeader("Access-Control-Allow-Headers", "Authorization, Content-Type, MCP-Protocol-Version, Mcp-Session-Id, Idempotency-Key");
      res.setHeader("Access-Control-Expose-Headers", "MCP-Protocol-Version, Mcp-Session-Id");
      res.setHeader("Access-Control-Max-Age", "86400");
      res.writeHead(204);
      return res.end();
    }

    // OAuth 2.1 Protected Resource Metadata (RFC 9704 / Cloudflare Workers OAuth)
    if (req.method === "GET" && req.url === "/.well-known/oauth-protected-resource") {
      res.setHeader("Content-Type", "application/json; charset=utf-8");
      res.writeHead(200);
      return res.end(JSON.stringify({
        resource: "https://vox-diagnostics.internal/mcp",
        authorization_servers: ["https://auth.vox-platform.internal"],
        scopes_supported: [
          "diagnostics.read",
          "issues.read",
          "issues.propose",
          "issues.write",
          "issues.comment"
        ],
        bearer_methods_supported: ["header"],
        resource_documentation: "https://vox-platform.internal/docs/mcp"
      }, null, 2));
    }

    // Streamable HTTP GET /mcp (SSE stream or health status)
    if (req.method === "GET" && req.url === "/mcp") {
      const acceptHeader = req.headers["accept"] || "";
      if (acceptHeader.includes("text/event-stream")) {
        res.writeHead(200, {
          "Content-Type": "text/event-stream",
          "Cache-Control": "no-cache",
          "Connection": "keep-alive"
        });
        res.write(`event: endpoint\ndata: /mcp\n\n`);
        // Stream initialized
        res.end();
        return;
      }

      res.setHeader("Content-Type", "application/json; charset=utf-8");
      res.writeHead(200);
      return res.end(JSON.stringify({
        status: "ok",
        service: "vox-diagnostics-mcp-server",
        protocolVersions: SUPPORTED_PROTOCOL_VERSIONS,
        activeVersion: negotiatedVersion,
        sessionId,
        documentation: "https://vox-platform.internal/docs/mcp"
      }, null, 2));
    }

    // Only POST allowed for RPC handling on /mcp
    if (req.method !== "POST") {
      res.setHeader("Content-Type", "application/json; charset=utf-8");
      res.writeHead(405);
      return res.end(JSON.stringify({
        jsonrpc: "2.0",
        error: { code: -32601, message: "Method Not Allowed: MCP HTTP transport requires POST" },
        id: null
      }));
    }

    if (req.url !== "/mcp") {
      res.setHeader("Content-Type", "application/json; charset=utf-8");
      res.writeHead(404);
      return res.end(JSON.stringify({
        jsonrpc: "2.0",
        error: { code: -32601, message: `Not Found: unknown endpoint ${req.url}` },
        id: null
      }));
    }

    res.setHeader("Content-Type", "application/json; charset=utf-8");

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

      if (!payload || typeof payload !== "object" || Array.isArray(payload) || typeof payload.method !== "string") {
        res.writeHead(400);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          error: { code: -32600, message: "Invalid Request: object with method string required" },
          id: null
        }));
      }

      const isNotification = payload.id === undefined;
      const rpcId = payload.id !== undefined ? payload.id : null;
      const method = payload.method;
      const params = payload.params || {};

      // Notification handler: Streamable HTTP specification specifies 204 No Content
      if (isNotification || method.startsWith("notifications/")) {
        res.writeHead(204);
        return res.end();
      }

      // Initialize method: handles protocol negotiation
      if (method === "initialize") {
        if (params.protocolVersion) {
          negotiatedVersion = negotiateProtocolVersion(params.protocolVersion);
          res.setHeader("MCP-Protocol-Version", negotiatedVersion);
        }

        res.writeHead(200);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          result: {
            protocolVersion: negotiatedVersion,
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

      // Authentication check for all non-initialize methods
      const authHeader = req.headers["authorization"] || "";
      const match = authHeader.match(/^Bearer\s+(.+)$/i);
      const token = match ? match[1] : null;

      if (!token) {
        res.setHeader("WWW-Authenticate", 'Bearer realm="vox-diagnostics", error="invalid_token"');
        res.writeHead(401);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          error: { code: -32001, message: "Unauthorized: Missing Authorization Bearer token." }
        }));
      }

      if (token === "bearer-token-revoked") {
        res.setHeader("WWW-Authenticate", 'Bearer realm="vox-diagnostics", error="invalid_token", error_description="Token revoked"');
        res.writeHead(401);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          error: { code: -32001, message: "Unauthorized: Bearer token has been revoked." }
        }));
      }

      const session = TOKEN_REGISTRY[token];
      if (!session) {
        res.setHeader("WWW-Authenticate", 'Bearer realm="vox-diagnostics", error="invalid_token"');
        res.writeHead(401);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          error: { code: -32001, message: "Unauthorized: Invalid or unrecognized bearer token." }
        }));
      }

      if (session.expired) {
        res.setHeader("WWW-Authenticate", 'Bearer realm="vox-diagnostics", error="invalid_token", error_description="Token expired"');
        res.writeHead(401);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          error: { code: -32001, message: "Unauthorized: Bearer token has expired." }
        }));
      }

      if (session.wrongAudience) {
        res.writeHead(403);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          error: { code: -32003, message: "Forbidden: Token audience does not match this resource." }
        }));
      }

      // Method: tools/list
      if (method === "tools/list") {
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
        const requiredScope = def.scope;
        const hasScope = session.scopes.includes(requiredScope) ||
          (requiredScope === "issues.write" && session.scopes.includes("issues.comment") && toolName === "vox_add_issue_comment") ||
          (requiredScope === "issues.read" && session.scopes.includes("issues.propose") && toolName === "vox_propose_status_change");

        if (!hasScope) {
          res.writeHead(403);
          return res.end(JSON.stringify({
            jsonrpc: "2.0",
            id: rpcId,
            error: {
              code: -32003,
              message: `FORBIDDEN_SCOPE: Required scope '${requiredScope}' is missing from token scopes [${session.scopes.join(", ")}].`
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

              const sanitizedItems = sanitizePii(paged);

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
                      items: sanitizedItems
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
              const sanitizedItem = sanitizePii(item);
              res.writeHead(200);
              return res.end(JSON.stringify({
                jsonrpc: "2.0",
                id: rpcId,
                result: {
                  content: [{
                    type: "text",
                    text: JSON.stringify({ item: sanitizedItem }, null, 2)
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
              const sanitizedItems = sanitizePii(items);
              res.writeHead(200);
              return res.end(JSON.stringify({
                jsonrpc: "2.0",
                id: rpcId,
                result: {
                  content: [{
                    type: "text",
                    text: JSON.stringify({ total: items.length, items: sanitizedItems }, null, 2)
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
              const sanitizedItem = sanitizePii(item);
              res.writeHead(200);
              return res.end(JSON.stringify({
                jsonrpc: "2.0",
                id: rpcId,
                result: {
                  content: [{
                    type: "text",
                    text: JSON.stringify({ item: sanitizedItem }, null, 2)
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
              const sanitizedReason = sanitizePii(String(args.reason || "").substring(0, 1000));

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
                reason: sanitizePii(String(args.reason || ""))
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
                comment: sanitizePii(String(args.comment || ""))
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
