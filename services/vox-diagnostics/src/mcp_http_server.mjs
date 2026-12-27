/**
 * VOX Diagnostics MCP Streamable HTTP & Legacy SSE Protocol Server
 * Implements standard Model Context Protocol (MCP) wire transports:
 * Specifications supported:
 *   - 2026-07-28: Stateless Streamable HTTP transport (server/discover, Mcp-Method/Mcp-Name headers, _meta, sessionless)
 *   - 2025-11-25: Modern stateful Streamable HTTP transport (initialize, Mcp-Session-Id)
 *   - 2025-03-26: Initial stateful Streamable HTTP transport (initialize, Mcp-Session-Id)
 *   - 2024-11-05: Legacy HTTP+SSE transport (/sse + /messages, deprecated on /mcp Streamable HTTP)
 *
 * Enforces:
 *   - RFC 9728 Protected Resource Metadata (GET /.well-known/oauth-protected-resource)
 *   - WWW-Authenticate header with resource_metadata URI
 *   - Dynamic protocol version negotiation & strict rejection of unknown versions
 *   - Bearer token authentication & OAuth 2.1 scope enforcement
 *   - Server-side fail-closed write gate (WRITE_GATE_BLOCKED)
 *   - CAS revision concurrency control (409 Conflict)
 *   - State machine transition rules (422 Unprocessable)
 *   - Deep recursive PII redaction (IPv4, IPv6, email, gaia/account IDs, secrets, tokens)
 *   - Body size limits, cross-tenant isolation, idempotency caching
 */

import http from 'node:http';
import crypto from 'node:crypto';
import { MCP_TOOLS_DEFINITIONS } from './mcp_server.mjs';

export const SUPPORTED_PROTOCOL_VERSIONS = [
  "2026-07-28",
  "2025-11-25",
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
    // 5. Email addresses
    s = s.replace(/\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b/g, "[REDACTED_EMAIL]");
    // 6. IPv6 addresses (full, shortened, mixed)
    s = s.replace(/\b(?:[0-9a-fA-F]{1,4}:){7}[0-9a-fA-F]{1,4}\b/g, "[REDACTED_IPV6]");
    s = s.replace(/\b(?:[0-9a-fA-F]{1,4}:){1,6}:[0-9a-fA-F]{1,4}\b/g, "[REDACTED_IPV6]");
    // 7. MAC addresses
    s = s.replace(/\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b/g, "[REDACTED_MAC]");
    // 8. Device Serial / IMEI / Android ID
    s = s.replace(/((?:serial|imei|device_id|android_id)\s*[:=]\s*["']?)[A-Za-z0-9_-]{8,}(["']?)/gi, "$1[REDACTED_DEVICE_ID]$2");
    // 9. Gaia ID / User ID / Account ID
    s = s.replace(/((?:gaia_id|user_id|account_id)\s*[:=]\s*["']?)[A-Za-z0-9_-]{8,}(["']?)/gi, "$1[REDACTED_ACCOUNT_ID]$2");
    // 10. Cookies
    s = s.replace(/((?:cookie|set-cookie|sessionid)\s*[:=]\s*)[^\r\n;]+/gi, "$1[REDACTED_COOKIE]");
    // 10. IPv4 redaction (mask last two octets)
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
    details: "Buffer recovered after 120ms. No stall observed. Trace log: auth=Bearer secret_abc123456789 from ip 192.168.1.55 email=dev@internal.net",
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
    details: "Checked URL https://github.com/vox/releases/download/v12/beta.json with token=tok_9988776655 ipv6=2001:db8::1",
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

export function createMcpHttpServer(options = {}) {
  const diagnostics = JSON.parse(JSON.stringify(options.diagnostics || INITIAL_DIAGNOSTICS));
  const issues = JSON.parse(JSON.stringify(options.issues || INITIAL_ISSUES));
  const idempotencyCache = new Map();
  const legacySseConnections = new Map(); // sessionId -> http.ServerResponse
  const oauthCodes = new Map(); // code -> { clientId, redirectUri, codeChallenge, codeChallengeMethod, scope, state, expiresAt }
  const oauthRefreshTokens = new Map(); // token -> { clientId, scope, originalToken }
  const isReadOnlyMode = Boolean(options.readOnlyMode);
  const maxBodySizeBytes = options.maxBodySizeBytes || 1024 * 1024; // 1 MB limit

  const server = http.createServer((req, res) => {
    const urlObj = new URL(req.url, 'http://127.0.0.1');
    const pathname = urlObj.pathname;

    // Base security headers
    res.setHeader("X-Content-Type-Options", "nosniff");
    res.setHeader("X-Frame-Options", "DENY");
    res.setHeader("Cache-Control", "no-store");

    // Standard CORS Preflight handler
    if (req.method === "OPTIONS") {
      res.setHeader("Access-Control-Allow-Origin", "*");
      res.setHeader("Access-Control-Allow-Methods", "POST, GET, OPTIONS");
      res.setHeader("Access-Control-Allow-Headers", "Authorization, Content-Type, MCP-Protocol-Version, Mcp-Session-Id, Mcp-Method, Mcp-Name, Idempotency-Key");
      res.setHeader("Access-Control-Expose-Headers", "MCP-Protocol-Version, Mcp-Session-Id, Mcp-Method, Mcp-Name, WWW-Authenticate");
      res.setHeader("Access-Control-Max-Age", "86400");
      res.writeHead(204);
      return res.end();
    }

    // OAuth 2.1 / RFC 9728 Protected Resource Metadata (GET /.well-known/oauth-protected-resource)
    if (req.method === "GET" && pathname === "/.well-known/oauth-protected-resource") {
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

    // RFC 8414 OAuth 2.0 Authorization Server Metadata (GET /.well-known/oauth-authorization-server)
    if (req.method === "GET" && pathname === "/.well-known/oauth-authorization-server") {
      res.setHeader("Content-Type", "application/json; charset=utf-8");
      res.writeHead(200);
      return res.end(JSON.stringify({
        issuer: "https://auth.vox-platform.internal",
        authorization_endpoint: "https://auth.vox-platform.internal/oauth/authorize",
        token_endpoint: "https://auth.vox-platform.internal/oauth/token",
        revocation_endpoint: "https://auth.vox-platform.internal/oauth/revoke",
        jwks_uri: "https://auth.vox-platform.internal/.well-known/jwks.json",
        response_types_supported: ["code"],
        grant_types_supported: ["authorization_code", "refresh_token"],
        code_challenge_methods_supported: ["S256"],
        token_endpoint_auth_methods_supported: ["none", "client_secret_post"],
        scopes_supported: [
          "diagnostics.read",
          "issues.read",
          "issues.propose"
        ],
        service_documentation: "https://vox-platform.internal/docs/oauth"
      }, null, 2));
    }

    // Health ping (GET /health, GET /healthz, GET /)
    if (req.method === "GET" && (pathname === "/health" || pathname === "/healthz")) {
      res.setHeader("Content-Type", "application/json; charset=utf-8");
      res.writeHead(200);
      return res.end(JSON.stringify({
        status: "ok",
        environment: isReadOnlyMode ? "staging" : "development",
        read_only: isReadOnlyMode,
        owner_gate_b: "PREPARED_NOT_DEPLOYED"
      }));
    }

    // OAuth 2.1 Authorization Endpoint (GET /oauth/authorize, POST /oauth/authorize)
    if (pathname === "/oauth/authorize") {
      const handleAuthorize = (params) => {
        const { response_type, client_id, redirect_uri, scope, state, code_challenge, code_challenge_method } = params;

        if (response_type !== "code") {
          res.setHeader("Content-Type", "application/json; charset=utf-8");
          res.writeHead(400);
          return res.end(JSON.stringify({ error: "unsupported_response_type", error_description: "Only 'code' response_type is supported" }));
        }
        if (!client_id) {
          res.setHeader("Content-Type", "application/json; charset=utf-8");
          res.writeHead(400);
          return res.end(JSON.stringify({ error: "invalid_request", error_description: "Missing required client_id" }));
        }
        if (!redirect_uri) {
          res.setHeader("Content-Type", "application/json; charset=utf-8");
          res.writeHead(400);
          return res.end(JSON.stringify({ error: "invalid_request", error_description: "Missing required redirect_uri" }));
        }
        if (!code_challenge) {
          res.setHeader("Content-Type", "application/json; charset=utf-8");
          res.writeHead(400);
          return res.end(JSON.stringify({ error: "invalid_request", error_description: "Missing code_challenge for PKCE" }));
        }
        if (code_challenge_method !== "S256") {
          res.setHeader("Content-Type", "application/json; charset=utf-8");
          res.writeHead(400);
          return res.end(JSON.stringify({ error: "invalid_request", error_description: "code_challenge_method must be S256" }));
        }

        const code = `authcode_${crypto.randomBytes(16).toString('hex')}`;
        oauthCodes.set(code, {
          clientId: client_id,
          redirectUri: redirect_uri,
          codeChallenge: code_challenge,
          codeChallengeMethod: code_challenge_method,
          scope: scope || "diagnostics.read issues.read",
          state: state || null,
          expiresAt: Date.now() + 600000 // 10 minutes
        });

        res.setHeader("Content-Type", "application/json; charset=utf-8");
        res.writeHead(200);
        return res.end(JSON.stringify({ code, state: state || null }));
      };

      if (req.method === "GET") {
        const params = Object.fromEntries(urlObj.searchParams.entries());
        return handleAuthorize(params);
      } else if (req.method === "POST") {
        let body = "";
        req.on("data", c => { body += c; });
        req.on("end", () => {
          let params = {};
          try { params = JSON.parse(body); } catch (_) {
            params = Object.fromEntries(new URLSearchParams(body).entries());
          }
          return handleAuthorize(params);
        });
        return;
      }
    }

    // OAuth 2.1 Token Endpoint (POST /oauth/token)
    if (req.method === "POST" && pathname === "/oauth/token") {
      let body = "";
      req.on("data", c => { body += c; });
      req.on("end", () => {
        let params = {};
        try { params = JSON.parse(body); } catch (_) {
          params = Object.fromEntries(new URLSearchParams(body).entries());
        }

        const { grant_type, code, redirect_uri, client_id, code_verifier, refresh_token } = params;

        res.setHeader("Content-Type", "application/json; charset=utf-8");

        if (grant_type === "authorization_code") {
          if (!code || !code_verifier || !client_id) {
            res.writeHead(400);
            return res.end(JSON.stringify({ error: "invalid_request", error_description: "Missing required token parameters (code, code_verifier, client_id)" }));
          }

          const record = oauthCodes.get(code);
          if (!record || Date.now() > record.expiresAt) {
            res.writeHead(400);
            return res.end(JSON.stringify({ error: "invalid_grant", error_description: "Authorization code is invalid or expired" }));
          }

          if (record.clientId !== client_id) {
            res.writeHead(400);
            return res.end(JSON.stringify({ error: "invalid_grant", error_description: "client_id mismatch" }));
          }

          if (redirect_uri && record.redirectUri !== redirect_uri) {
            res.writeHead(400);
            return res.end(JSON.stringify({ error: "invalid_grant", error_description: "redirect_uri mismatch" }));
          }

          // Compute S256 PKCE digest: BASE64URL-ENCODE(SHA256(code_verifier))
          const computedChallenge = crypto.createHash("sha256").update(code_verifier).digest("base64url");
          if (computedChallenge !== record.codeChallenge) {
            res.writeHead(400);
            return res.end(JSON.stringify({ error: "invalid_grant", error_description: "PKCE verification failed: code_verifier does not match code_challenge" }));
          }

          // One-time code consumption
          oauthCodes.delete(code);

          const accessToken = `bearer-stag-${crypto.randomBytes(16).toString('hex')}`;
          const newRefreshToken = `refresh-stag-${crypto.randomBytes(16).toString('hex')}`;
          const scopes = record.scope.split(/\s+/).filter(Boolean);

          TOKEN_REGISTRY[accessToken] = {
            actor: client_id,
            scopes: scopes,
            ownerApproved: false,
            expiresAt: Date.now() + 3600000 // 1 hour
          };

          oauthRefreshTokens.set(newRefreshToken, {
            clientId: client_id,
            scope: record.scope,
            originalToken: accessToken
          });

          res.writeHead(200);
          return res.end(JSON.stringify({
            access_token: accessToken,
            token_type: "Bearer",
            expires_in: 3600,
            refresh_token: newRefreshToken,
            scope: record.scope
          }));
        } else if (grant_type === "refresh_token") {
          if (!refresh_token) {
            res.writeHead(400);
            return res.end(JSON.stringify({ error: "invalid_request", error_description: "Missing refresh_token" }));
          }
          const refRecord = oauthRefreshTokens.get(refresh_token);
          if (!refRecord) {
            res.writeHead(400);
            return res.end(JSON.stringify({ error: "invalid_grant", error_description: "Invalid or expired refresh_token" }));
          }
          const newAccessToken = `bearer-stag-${crypto.randomBytes(16).toString('hex')}`;
          TOKEN_REGISTRY[newAccessToken] = {
            actor: refRecord.clientId,
            scopes: refRecord.scope.split(/\s+/).filter(Boolean),
            ownerApproved: false,
            expiresAt: Date.now() + 3600000
          };
          res.writeHead(200);
          return res.end(JSON.stringify({
            access_token: newAccessToken,
            token_type: "Bearer",
            expires_in: 3600,
            refresh_token: refresh_token,
            scope: refRecord.scope
          }));
        } else {
          res.writeHead(400);
          return res.end(JSON.stringify({ error: "unsupported_grant_type", error_description: `Grant type '${grant_type}' is not supported` }));
        }
      });
      return;
    }

    // OAuth 2.1 Revocation Endpoint (POST /oauth/revoke)
    if (req.method === "POST" && pathname === "/oauth/revoke") {
      let body = "";
      req.on("data", c => { body += c; });
      req.on("end", () => {
        let params = {};
        try { params = JSON.parse(body); } catch (_) {
          params = Object.fromEntries(new URLSearchParams(body).entries());
        }
        const tokenToRevoke = params.token;
        if (tokenToRevoke && TOKEN_REGISTRY[tokenToRevoke]) {
          TOKEN_REGISTRY[tokenToRevoke].revoked = true;
        }
        res.setHeader("Content-Type", "application/json; charset=utf-8");
        res.writeHead(200);
        return res.end(JSON.stringify({ status: "revoked" }));
      });
      return;
    }

    // Legacy MCP 2024-11-05 SSE Transport: GET /sse
    if (req.method === "GET" && pathname === "/sse") {
      const sessionId = `legacy-sse-${crypto.randomBytes(8).toString('hex')}`;
      res.writeHead(200, {
        "Content-Type": "text/event-stream",
        "Cache-Control": "no-cache",
        "Connection": "keep-alive",
        "Access-Control-Allow-Origin": "*",
        "X-Content-Type-Options": "nosniff",
        "MCP-Protocol-Version": "2024-11-05"
      });

      legacySseConnections.set(sessionId, res);
      // Emit initial endpoint event per MCP 2024-11-05 SSE spec
      res.write(`event: endpoint\ndata: /messages?sessionId=${sessionId}\n\n`);

      req.on("close", () => {
        legacySseConnections.delete(sessionId);
      });
      return;
    }

    // Streamable HTTP GET /mcp (SSE stream or health ping)
    if (req.method === "GET" && pathname === "/mcp") {
      const acceptHeader = req.headers["accept"] || "";
      if (acceptHeader.includes("text/event-stream")) {
        res.writeHead(200, {
          "Content-Type": "text/event-stream",
          "Cache-Control": "no-cache",
          "Connection": "keep-alive",
          "Access-Control-Allow-Origin": "*"
        });
        res.write(`event: endpoint\ndata: /mcp\n\n`);
        res.end();
        return;
      }

      res.setHeader("Content-Type", "application/json; charset=utf-8");
      res.writeHead(200);
      return res.end(JSON.stringify({
        status: "ok",
        service: "vox-diagnostics-mcp-server",
        protocolVersions: SUPPORTED_PROTOCOL_VERSIONS,
        activeVersion: DEFAULT_PROTOCOL_VERSION,
        documentation: "https://vox-platform.internal/docs/mcp"
      }, null, 2));
    }

    // Dispatch POST handling for /mcp and /messages
    const isMcpEndpoint = pathname === "/mcp";
    const isMessagesEndpoint = pathname === "/messages";

    if (!isMcpEndpoint && !isMessagesEndpoint) {
      res.setHeader("Content-Type", "application/json; charset=utf-8");
      res.writeHead(404);
      return res.end(JSON.stringify({
        jsonrpc: "2.0",
        error: { code: -32601, message: `Not Found: unknown endpoint ${pathname}` },
        id: null
      }));
    }

    if (req.method !== "POST") {
      res.setHeader("Content-Type", "application/json; charset=utf-8");
      res.writeHead(405);
      return res.end(JSON.stringify({
        jsonrpc: "2.0",
        error: { code: -32601, message: `Method Not Allowed: MCP HTTP transport requires POST` },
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

      // Check protocol version
      const rawHeaderVersion = req.headers["mcp-protocol-version"];
      const requestedHeaderVersion = rawHeaderVersion ? rawHeaderVersion.split(",")[0].trim() : undefined;
      let negotiatedVersion = DEFAULT_PROTOCOL_VERSION;

      if (isMessagesEndpoint) {
        negotiatedVersion = "2024-11-05";
      } else if (requestedHeaderVersion) {
        if (!SUPPORTED_PROTOCOL_VERSIONS.includes(requestedHeaderVersion)) {
          res.writeHead(400);
          return res.end(JSON.stringify({
            jsonrpc: "2.0",
            error: {
              code: -32600,
              message: `UNSUPPORTED_PROTOCOL_VERSION: Protocol version '${requestedHeaderVersion}' is not supported. Supported: [${SUPPORTED_PROTOCOL_VERSIONS.join(", ")}].`
            },
            id: null
          }));
        }
        negotiatedVersion = requestedHeaderVersion;
      }

      res.setHeader("MCP-Protocol-Version", negotiatedVersion);

      // Session ID handling:
      // If client provides Mcp-Session-Id header, echo it.
      // If client does not provide Mcp-Session-Id:
      //   - 2026-07-28 stateless: no Mcp-Session-Id generated/required (unless explicit initialize handshake requested).
      //   - 2025-11-25 / 2025-03-26 or initialize: stateful Streamable HTTP -> generate and return Mcp-Session-Id.
      const isStateless2026 = negotiatedVersion === "2026-07-28" && payload.method !== "initialize";
      const clientSessionId = req.headers["mcp-session-id"];
      let sessionId = clientSessionId || null;
      if (!isStateless2026 && !isMessagesEndpoint && !sessionId) {
        sessionId = `vox-mcp-session-${crypto.randomBytes(8).toString('hex')}`;
      }
      if (sessionId) {
        res.setHeader("Mcp-Session-Id", sessionId);
      }

      // 2026-07-28 Header Conformance Checks: Mcp-Method and Mcp-Name
      if (isStateless2026) {
        const headerMethod = req.headers["mcp-method"];
        if (headerMethod && headerMethod !== payload.method) {
          res.writeHead(400);
          return res.end(JSON.stringify({
            jsonrpc: "2.0",
            error: {
              code: -32600,
              message: `HEADER_MISMATCH: Mcp-Method header '${headerMethod}' does not match payload method '${payload.method}'.`
            },
            id: null
          }));
        }

        const headerName = req.headers["mcp-name"];
        if (payload.method === "tools/call" && headerName && headerName !== payload.params?.name) {
          res.writeHead(400);
          return res.end(JSON.stringify({
            jsonrpc: "2.0",
            error: {
              code: -32600,
              message: `HEADER_MISMATCH: Mcp-Name header '${headerName}' does not match params.name '${payload.params?.name}'.`
            },
            id: null
          }));
        }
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

      // Stateless Discovery for 2026-07-28: server/discover
      if (method === "server/discover") {
        const allowedReadOnly = ["vox_list_diagnostics", "vox_get_diagnostic", "vox_list_issues", "vox_get_issue"];
        const readOnlyTools = MCP_TOOLS_DEFINITIONS
          .filter(def => allowedReadOnly.includes(def.name))
          .map(def => ({
            name: def.name,
            description: def.description,
            inputSchema: def.parameters,
            readOnlyHint: true,
            annotations: {
              readOnlyHint: true
            }
          }));

        res.setHeader("MCP-Protocol-Version", "2026-07-28");
        res.writeHead(200);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          result: {
            resultType: "complete",
            protocolVersion: "2026-07-28",
            supportedVersions: SUPPORTED_PROTOCOL_VERSIONS,
            serverInfo: {
              name: "vox-diagnostics-mcp-server",
              version: "2.0.0"
            },
            _meta: {
              "io.modelcontextprotocol/serverInfo": {
                name: "vox-diagnostics-mcp-server",
                version: "2.0.0"
              }
            },
            capabilities: {
              tools: {
                listChanged: false
              }
            },
            tools: readOnlyTools,
            instructions: "SmartTube VOX Diagnostics MCP Server provides read-only diagnostics reports and known issues for SmartTube VOX.",
            ttlMs: 3600000,
            cacheScope: "public",
            supportedMethods: ["server/discover", "tools/list", "tools/call"]
          }
        }));
      }

      // Initialize method: handles protocol negotiation for 2025-11-25 / 2025-03-26 and backward compat
      if (method === "initialize") {
        if (params.protocolVersion) {
          if (!SUPPORTED_PROTOCOL_VERSIONS.includes(params.protocolVersion)) {
            res.writeHead(400);
            return res.end(JSON.stringify({
              jsonrpc: "2.0",
              error: {
                code: -32600,
                message: `UNSUPPORTED_PROTOCOL_VERSION: Protocol version '${params.protocolVersion}' is not supported.`
              },
              id: rpcId
            }));
          }
          negotiatedVersion = params.protocolVersion;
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

      // Authentication check for all operational methods
      const authHeader = req.headers["authorization"] || "";
      const match = authHeader.match(/^Bearer\s+(.+)$/i);
      const token = match ? match[1] : null;

      const RFC9728_WWW_AUTH = 'Bearer realm="vox-diagnostics", resource_metadata="https://vox-diagnostics.internal/.well-known/oauth-protected-resource"';

      if (!token) {
        res.setHeader("WWW-Authenticate", `${RFC9728_WWW_AUTH}, error="invalid_token", error_description="Missing Authorization Bearer token."`);
        res.writeHead(401);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          error: { code: -32001, message: "Unauthorized: Missing Authorization Bearer token." }
        }));
      }

      const session = TOKEN_REGISTRY[token];

      if (token === "bearer-token-revoked" || session?.revoked) {
        res.setHeader("WWW-Authenticate", `${RFC9728_WWW_AUTH}, error="invalid_token", error_description="Bearer token has been revoked."`);
        res.writeHead(401);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          error: { code: -32001, message: "Unauthorized: Bearer token has been revoked." }
        }));
      }

      if (!session) {
        res.setHeader("WWW-Authenticate", `${RFC9728_WWW_AUTH}, error="invalid_token", error_description="Invalid or unrecognized bearer token."`);
        res.writeHead(401);
        return res.end(JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          error: { code: -32001, message: "Unauthorized: Invalid or unrecognized bearer token." }
        }));
      }

      if (session.expired || (session.expiresAt && Date.now() > session.expiresAt)) {
        res.setHeader("WWW-Authenticate", `${RFC9728_WWW_AUTH}, error="invalid_token", error_description="Bearer token has expired."`);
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
          error: { code: -32003, message: "FORBIDDEN_AUDIENCE: Token audience does not match this resource." }
        }));
      }

      // Method: tools/list
      if (method === "tools/list") {
        let tools = MCP_TOOLS_DEFINITIONS.map(def => ({
          name: def.name,
          description: def.description,
          inputSchema: def.parameters
        }));
        if (isReadOnlyMode) {
          tools = tools.filter(t => !["vox_update_issue_status", "vox_add_issue_comment"].includes(t.name));
        }
        const responseJson = JSON.stringify({
          jsonrpc: "2.0",
          id: rpcId,
          result: { tools }
        });

        // If legacy SSE client, deliver over SSE if active
        if (isMessagesEndpoint) {
          const sid = urlObj.searchParams.get("sessionId");
          const sseRes = sid ? legacySseConnections.get(sid) : null;
          if (sseRes) {
            sseRes.write(`event: message\ndata: ${responseJson}\n\n`);
          }
        }

        res.writeHead(200);
        return res.end(responseJson);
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

        if (isReadOnlyMode && ["vox_update_issue_status", "vox_add_issue_comment"].includes(toolName)) {
          res.writeHead(403);
          return res.end(JSON.stringify({
            jsonrpc: "2.0",
            id: rpcId,
            error: {
              code: -32003,
              message: "WRITE_GATE_BLOCKED: Staging environment is strictly read-only. Tool write execution is blocked."
            }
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
          let toolResult = null;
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

              toolResult = {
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
              };
              break;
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
              toolResult = {
                content: [{
                  type: "text",
                  text: JSON.stringify({ item: sanitizedItem }, null, 2)
                }],
                isError: false
              };
              break;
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
              toolResult = {
                content: [{
                  type: "text",
                  text: JSON.stringify({ total: items.length, items: sanitizedItems }, null, 2)
                }],
                isError: false
              };
              break;
            }

            case "vox_get_issue": {
              const targetId = args.id !== undefined ? args.id : args.issue_id;
              // Cross-tenant security boundary
              if (typeof targetId === "string" && targetId.startsWith("EXTERNAL-")) {
                res.writeHead(403);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: { code: -32003, message: `CROSS_TENANT_ACCESS_DENIED: Issue ${targetId} belongs to a foreign namespace.` }
                }));
              }
              const searchStr = String(targetId).replace(/^ISSUE-/i, "");
              const item = issues.find(i => {
                const iStr = String(i.id || i.issueId || "").replace(/^ISSUE-/i, "");
                return iStr === searchStr;
              });
              if (!item) {
                res.writeHead(404);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: { code: -32004, message: `ISSUE_NOT_FOUND: id ${targetId} does not exist.` }
                }));
              }
              const sanitizedItem = sanitizePii(item);
              toolResult = {
                content: [{
                  type: "text",
                  text: JSON.stringify({ item: sanitizedItem }, null, 2)
                }],
                isError: false
              };
              break;
            }

            case "vox_propose_status_change": {
              const targetId = args.id !== undefined ? args.id : args.issue_id;
              const searchStr = String(targetId).replace(/^ISSUE-/i, "");
              const item = issues.find(i => {
                const iStr = String(i.id || i.issueId || "").replace(/^ISSUE-/i, "");
                return iStr === searchStr;
              });
              if (!item) {
                res.writeHead(404);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: { code: -32004, message: `ISSUE_NOT_FOUND: id ${targetId} does not exist.` }
                }));
              }

              if (args.expected_revision !== undefined && args.expected_revision !== item.revision) {
                res.writeHead(409);
                return res.end(JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpcId,
                  error: {
                    code: -32005,
                    message: `CAS_CONFLICT: Issue #${targetId} revision is ${item.revision}, but proposal expected ${args.expected_revision}.`
                  }
                }));
              }

              const targetStatus = args.target_status || args.new_status;

              // State transition rule
              const allowed = VALID_TRANSITIONS[item.status] || [];
              const isAllowed = targetStatus ? allowed.includes(targetStatus) : false;
              const hasEvidence = (Array.isArray(args.evidence_refs) && args.evidence_refs.length > 0) || Boolean(args.evidence_ref);

              // Neutralize prompt injection in reason: treat strictly as passive string
              const sanitizedReason = sanitizePii(String(args.reason || "").substring(0, 1000));

              const proposal = {
                dry_run: true,
                issue_id: targetId,
                current_status: item.status,
                proposed_status: targetStatus,
                current_revision: item.revision,
                expected_revision: args.expected_revision !== undefined ? args.expected_revision : item.revision,
                is_valid_transition: isAllowed,
                has_sufficient_evidence: hasEvidence,
                verdict: isAllowed && hasEvidence ? "PROPOSAL_VALID" : "PROPOSAL_REJECTED",
                reason: isAllowed && hasEvidence
                  ? `Transition from ${item.status} to ${targetStatus} validated with evidence.`
                  : `Invalid transition or missing required evidence references. Allowed from ${item.status}: [${allowed.join(", ")}].`,
                provided_reason: sanitizedReason,
                action: "PROPOSAL_VALIDATED_NO_MUTATION"
              };

              toolResult = {
                content: [{
                  type: "text",
                  text: JSON.stringify(proposal, null, 2)
                }],
                isError: false
              };
              break;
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

              toolResult = {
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
                idempotencyCache.set(idempotencyKey, toolResult);
              }
              break;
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

              toolResult = {
                content: [{
                  type: "text",
                  text: JSON.stringify({
                    success: true,
                    issue_id: item.id,
                    comment: commentEntry
                  }, null, 2)
                }],
                isError: false
              };
              break;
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

          const responseJson = JSON.stringify({
            jsonrpc: "2.0",
            id: rpcId,
            result: toolResult
          });

          if (isMessagesEndpoint) {
            const sid = urlObj.searchParams.get("sessionId");
            const sseRes = sid ? legacySseConnections.get(sid) : null;
            if (sseRes) {
              sseRes.write(`event: message\ndata: ${responseJson}\n\n`);
            }
          }

          res.writeHead(200);
          return res.end(responseJson);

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
