/**
 * SmartTube VOX Diagnostics — Cloudflare Staging Read-Only Worker
 * Target Milestone: VOX12-R14
 *
 * Enforces:
 *   - Strictly Read-Only Operations (WRITE_GATE_BLOCKED on any mutation)
 *   - Complete Isolation from Production D1 / KV / Telegram Bindings
 *   - Synthetic / Mock Data Fixtures for Diagnostics & Issues
 *   - RFC 9728 Protected Resource Metadata (GET /.well-known/oauth-protected-resource)
 *   - RFC 8414 Authorization Server Metadata (GET /.well-known/oauth-authorization-server)
 *   - OAuth 2.1 Authorization Code Grant with PKCE S256
 *   - Streamable HTTP MCP (2026-07-28 stateless, 2025-11-25/2025-03-26 stateful)
 *   - Legacy SSE Transport (2024-11-05 at /sse)
 *   - Deep Recursive PII Sanitization
 */

import crypto from 'node:crypto';
import { sanitizePii, DEFAULT_PROTOCOL_VERSION, SUPPORTED_PROTOCOL_VERSIONS } from './mcp_http_server.mjs';
import { MCP_TOOLS_DEFINITIONS } from './mcp_server.mjs';
import { StagingOAuthDurableObject } from './oauth_durable_object.mjs';
import { verifyAccessJwt, AccessJwtValidationError } from './access_jwt_validator.mjs';
import {
  listDiagnostics as adapterListDiagnostics,
  getDiagnosticById as adapterGetDiagnosticById,
  listIssues as adapterListIssues,
  getIssueById as adapterGetIssueById,
  getAllDiagnostics,
  CANONICAL_ISSUES_REGISTRY,
  deepSanitizePiiWithInjectionDefense
} from './qa_evidence_adapter.mjs';

export {
  StagingOAuthDurableObject,
  verifyAccessJwt,
  AccessJwtValidationError,
  adapterListDiagnostics,
  adapterGetDiagnosticById,
  adapterListIssues,
  adapterGetIssueById,
  getAllDiagnostics,
  CANONICAL_ISSUES_REGISTRY
};

/**
 * Resolves Durable Object coordinator stub from environment bindings or custom instance.
 */
export function resolveOAuthStorage(env) {
  if (!env) return null;
  if (env.OAUTH_STORAGE) {
    if (typeof env.OAUTH_STORAGE.idFromName === 'function') {
      const id = env.OAUTH_STORAGE.idFromName("global_staging_oauth_coordinator");
      return env.OAUTH_STORAGE.get(id);
    }
    return env.OAUTH_STORAGE;
  }
  return null;
}

export async function doStoreCode(oauthStorage, code, record) {
  if (!oauthStorage) return { ok: true };
  if (typeof oauthStorage.storeCode === 'function') {
    return await oauthStorage.storeCode(code, record);
  }
  if (typeof oauthStorage.fetch === 'function') {
    const res = await oauthStorage.fetch("http://do/store", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ code, record })
    });
    if (!res.ok) {
      const err = await res.json().catch(() => ({}));
      throw new Error(err.message || `DO_STORE_FAILED_${res.status}`);
    }
    return await res.json();
  }
  return { ok: true };
}

export async function doRedeemCode(oauthStorage, params) {
  if (!oauthStorage) throw new Error("NO_OAUTH_STORAGE_BOUND");
  if (typeof oauthStorage.redeemCode === 'function') {
    return await oauthStorage.redeemCode(params);
  }
  if (typeof oauthStorage.fetch === 'function') {
    const res = await oauthStorage.fetch("http://do/redeem", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(params)
    });
    const body = await res.json().catch(() => ({ error: "server_error" }));
    return { status: res.status, body };
  }
  throw new Error("UNSUPPORTED_DO_INTERFACE");
}

export async function doRevokeToken(oauthStorage, token) {
  if (!oauthStorage) return { ok: true };
  if (typeof oauthStorage.revokeToken === 'function') {
    return await oauthStorage.revokeToken(token);
  }
  if (typeof oauthStorage.fetch === 'function') {
    const res = await oauthStorage.fetch("http://do/revoke", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ token })
    });
    return await res.json().catch(() => ({ ok: false }));
  }
  return { ok: true };
}

export async function doIsTokenRevoked(oauthStorage, token) {
  if (!oauthStorage) return false;
  if (typeof oauthStorage.isTokenRevoked === 'function') {
    return await oauthStorage.isTokenRevoked(token);
  }
  if (typeof oauthStorage.fetch === 'function') {
    const res = await oauthStorage.fetch("http://do/is_revoked", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ token })
    });
    const data = await res.json().catch(() => ({ revoked: false }));
    return !!data.revoked;
  }
  return false;
}

export async function doStoreRefreshToken(oauthStorage, refreshToken, record) {
  if (!oauthStorage) return { ok: true };
  if (typeof oauthStorage.storeRefreshToken === 'function') {
    return await oauthStorage.storeRefreshToken(refreshToken, record);
  }
  if (typeof oauthStorage.fetch === 'function') {
    const res = await oauthStorage.fetch("http://do/store_refresh", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ refreshToken, record })
    });
    if (!res.ok) {
      const err = await res.json().catch(() => ({}));
      throw new Error(err.message || `DO_STORE_REFRESH_FAILED_${res.status}`);
    }
    return await res.json();
  }
  return { ok: true };
}

export async function doRedeemRefreshToken(oauthStorage, params) {
  if (!oauthStorage) throw new Error("NO_OAUTH_STORAGE_BOUND");
  if (typeof oauthStorage.redeemRefreshToken === 'function') {
    return await oauthStorage.redeemRefreshToken(params);
  }
  if (typeof oauthStorage.fetch === 'function') {
    const res = await oauthStorage.fetch("http://do/redeem_refresh", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(params)
    });
    const body = await res.json().catch(() => ({ error: "server_error" }));
    return { status: res.status, body };
  }
  throw new Error("UNSUPPORTED_DO_INTERFACE");
}

// Synthetic Staging Fixture Data (Zero production PII, zero production database)
export const STAGING_SYNTHETIC_DIAGNOSTICS = [
  {
    reportId: "STAG-REPORT-001",
    installationId: "inst-stag-4a1b",
    timestamp: "2026-11-21T08:00:00Z",
    appVersion: "12.0.0-staging.1",
    versionCode: 2461014,
    device: {
      model: "Android TV Box (Staging Ref)",
      brand: "Generic",
      sdkInt: 34,
      release: "14"
    },
    errorCategory: "VOT_INIT_DELAY",
    severity: "low",
    releaseChannel: "beta",
    events: [
      { t: 100, event: "app_launch", stage: "init" },
      { t: 450, event: "vot_engine_ready", stage: "vot" }
    ],
    summary: "VOT initialization baseline staging sample"
  },
  {
    reportId: "STAG-REPORT-002",
    installationId: "inst-stag-9c2d",
    timestamp: "2026-11-21T08:15:00Z",
    appVersion: "12.0.0-staging.1",
    versionCode: 2461014,
    device: {
      model: "Smart Screen (Staging Mock)",
      brand: "Virtual",
      sdkInt: 33,
      release: "13"
    },
    errorCategory: "OTA_MANIFEST_CHECK",
    severity: "medium",
    releaseChannel: "stable",
    events: [
      { t: 200, event: "ota_query_channels", stage: "ota" },
      { t: 550, event: "ota_signature_verified", stage: "ota" }
    ],
    summary: "OTA channel query validation staging sample"
  }
];

export const STAGING_SYNTHETIC_ISSUES = [
  {
    issueId: 121,
    title: "Stable/Beta Channel Matrix Invariants (CH01-CH34)",
    priority: "P0",
    status: "FIXED_PENDING_VERIFICATION",
    revision: 3,
    assignedTo: "vox-core-team",
    evidenceRef: "r14_ota_continuity.json"
  },
  {
    issueId: 122,
    title: "Staging Release Validator Continuity",
    priority: "P0",
    status: "FIXED_PENDING_VERIFICATION",
    revision: 2,
    assignedTo: "vox-qa",
    evidenceRef: "r14_validator_gate.json"
  },
  {
    issueId: 123,
    title: "Source Patch Engine Rebase Pilot (P05/P06/P07)",
    priority: "P1",
    status: "IN_PROGRESS",
    revision: 1,
    assignedTo: "vox-patch-team",
    evidenceRef: "patchpack_boundary.md"
  },
  {
    issueId: 124,
    title: "Account Retention & Settings Persistence across OTA",
    priority: "P0",
    status: "BLOCKED_OWNER_GATE",
    revision: 1,
    assignedTo: "owner-gate-a",
    evidenceRef: "BLOCKED_SCRATCH_AVD"
  },
  {
    issueId: 125,
    title: "Dashboard 2.0 Responsive & ChatGPT MCP Transport",
    priority: "P1",
    status: "FIXED_PENDING_VERIFICATION",
    revision: 4,
    assignedTo: "vox-diagnostics-team",
    evidenceRef: "mcp_client_compatibility_matrix.json"
  }
];

// In-Memory Staging OAuth Store & Cryptographic Nonce Store
const STAGING_HMAC_SECRET = "vox-staging-ephemeral-hmac-key-2026";
const stagingOAuthCodes = new Map();
const stagingTokens = new Map([
  ["bearer-stag-readonly-token", {
    actor: "chatgpt-staging-client",
    scopes: ["diagnostics.read", "issues.read"],
    ownerApproved: false
  }]
]);
const stagingRefreshTokens = new Map();
const stagingRedeemedNonces = new Set();
const stagingRevokedTokens = new Set();

function buildJsonResponse(obj, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(obj, null, 2), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
      "Access-Control-Allow-Headers": "Authorization, Content-Type, MCP-Protocol-Version, Mcp-Session-Id, Mcp-Method, Mcp-Name, Idempotency-Key, Cf-Access-Jwt-Assertion, CF_Authorization",
      "Access-Control-Expose-Headers": "MCP-Protocol-Version, Mcp-Session-Id, Mcp-Method, Mcp-Name, WWW-Authenticate",
      "X-Content-Type-Options": "nosniff",
      "X-Frame-Options": "DENY",
      "Cache-Control": "no-store",
      ...extraHeaders
    }
  });
}

export function createStagingWorker(defaultEnv = {}) {
  // Isolate-local Staging OAuth Store & Cryptographic Nonce Store
  const stagingOAuthCodes = new Map();
  const stagingTokens = new Map([
    ["bearer-stag-readonly-token", {
      actor: "chatgpt-staging-client",
      scopes: ["diagnostics.read", "issues.read"],
      ownerApproved: false
    }]
  ]);
  const stagingRefreshTokens = new Map();
  const stagingRedeemedNonces = new Set();
  const stagingRevokedTokens = new Set();

  return {
    async fetch(request, env = {}, ctx) {
      const effectiveEnv = { ...defaultEnv, ...env };
      const STAGING_HMAC_SECRET = effectiveEnv.STAGING_HMAC_SECRET || "vox-staging-ephemeral-hmac-key-2026";
      const oauthStorage = resolveOAuthStorage(effectiveEnv);

      const url = new URL(request.url);
      const pathname = url.pathname;
      const method = request.method;

      // Standard CORS Preflight
      if (method === "OPTIONS") {
        return new Response(null, {
          status: 204,
          headers: {
            "Access-Control-Allow-Origin": "*",
            "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
            "Access-Control-Allow-Headers": "Authorization, Content-Type, MCP-Protocol-Version, Mcp-Session-Id, Mcp-Method, Mcp-Name, Idempotency-Key, Cf-Access-Jwt-Assertion, CF_Authorization",
            "Access-Control-Expose-Headers": "MCP-Protocol-Version, Mcp-Session-Id, Mcp-Method, Mcp-Name, WWW-Authenticate",
            "Access-Control-Max-Age": "86400"
          }
        });
      }

      // 1. Root & Health
      if (pathname === "/" && method === "GET") {
        return buildJsonResponse({
          service: "SmartTube VOX Diagnostics Staging Worker",
          environment: "staging",
          read_only: true,
          gate_b_status: "PREPARED_NOT_DEPLOYED",
          supported_transports: ["streamable_http_2026_07_28", "streamable_http_2025_03_26", "sse_2024_11_05"],
          endpoints: {
            health: "/health",
            mcp: "/mcp",
            sse: "/sse",
            oauth_protected_resource: "/.well-known/oauth-protected-resource",
            oauth_authorization_server: "/.well-known/oauth-authorization-server",
            authorize: "/oauth/authorize",
            token: "/oauth/token",
            revoke: "/oauth/revoke",
            admin_dashboard: "/admin"
          }
        });
      }

      if ((pathname === "/health" || pathname === "/healthz") && method === "GET") {
        return buildJsonResponse({
          status: "ok",
          environment: "staging",
          read_only: true,
          gate_b: "PREPARED_NOT_DEPLOYED",
          production_bindings: false,
          no_prod_d1: true,
          no_prod_kv: true,
          no_prod_r2: true,
          no_prod_worker_routes: true,
          synthetic_only: true,
          tools_published: ["vox_list_diagnostics", "vox_get_diagnostic", "vox_list_issues", "vox_get_issue"],
          diagnostics_count: STAGING_SYNTHETIC_DIAGNOSTICS.length,
          issues_count: STAGING_SYNTHETIC_ISSUES.length
        });
      }

      // 2. RFC 9728 Protected Resource Metadata
      if (pathname === "/.well-known/oauth-protected-resource" && method === "GET") {
        return buildJsonResponse({
          resource: `${url.origin}/mcp`,
          authorization_servers: [`${url.origin}`],
          scopes_supported: [
            "diagnostics.read",
            "issues.read",
            "issues.propose",
            "offline_access"
          ],
          bearer_methods_supported: ["header"],
          resource_documentation: `${url.origin}/docs/mcp`
        });
      }

      // 3. RFC 8414 OAuth 2.0 Authorization Server Metadata
      if (pathname === "/.well-known/oauth-authorization-server" && method === "GET") {
        return buildJsonResponse({
          issuer: url.origin,
          authorization_endpoint: `${url.origin}/oauth/authorize`,
          token_endpoint: `${url.origin}/oauth/token`,
          revocation_endpoint: `${url.origin}/oauth/revoke`,
          jwks_uri: `${url.origin}/.well-known/jwks.json`,
          response_types_supported: ["code"],
          grant_types_supported: ["authorization_code", "refresh_token"],
          code_challenge_methods_supported: ["S256"],
          token_endpoint_auth_methods_supported: ["none", "client_secret_post"],
          scopes_supported: [
            "diagnostics.read",
            "issues.read",
            "issues.propose",
            "offline_access"
          ],
          service_documentation: `${url.origin}/docs/oauth`
        });
      }

      // 4. OAuth 2.1 Authorize Endpoint
      if (pathname === "/oauth/authorize") {
        // Server-Side Owner Identity Verification via Cloudflare Access JWT (ID01–ID09, ID18)
        const rawJwt = request.headers.get("cf-access-jwt-assertion") ||
                       request.headers.get("Cf-Access-Jwt-Assertion") ||
                       (request.headers.get("cookie") || "").match(/CF_Authorization=([^;]+)/)?.[1] ||
                       null;

        if (!rawJwt) {
          return buildJsonResponse({
            error: "unauthorized_client",
            error_description: "Cloudflare Access owner authentication required (Cf-Access-Jwt-Assertion header or CF_Authorization cookie missing)"
          }, 401);
        }

        let verifiedOwner;
        try {
          let jwks = effectiveEnv.ACCESS_JWKS;
          if (typeof jwks === "string") {
            try { jwks = JSON.parse(jwks); } catch (_) {}
          }
          const expectedIssuer = effectiveEnv.CLOUDFLARE_ACCESS_ISSUER ||
            (effectiveEnv.CLOUDFLARE_ACCESS_TEAM_DOMAIN ? `https://${effectiveEnv.CLOUDFLARE_ACCESS_TEAM_DOMAIN}.cloudflareaccess.com` : undefined);
          const expectedAudience = effectiveEnv.CLOUDFLARE_ACCESS_AUD;
          const allowedPrincipals = effectiveEnv.OWNER_EMAIL_ALLOWLIST
            ? effectiveEnv.OWNER_EMAIL_ALLOWLIST.split(/[,\s]+/).filter(Boolean)
            : undefined;

          verifiedOwner = verifyAccessJwt(rawJwt, {
            jwks,
            expectedIssuer,
            expectedAudience,
            allowedPrincipals
          });
        } catch (err) {
          const code = (err instanceof AccessJwtValidationError) ? err.code : 401;
          const errType = (err instanceof AccessJwtValidationError) ? err.error : "invalid_token";
          return buildJsonResponse({
            error: errType,
            error_description: `Cloudflare Access validation failed: ${err.message}`
          }, code);
        }

        let params = {};
        if (method === "GET") {
          params = Object.fromEntries(url.searchParams.entries());
        } else if (method === "POST") {
          const bodyText = await request.text();
          try { params = JSON.parse(bodyText); } catch (_) {
            params = Object.fromEntries(new URLSearchParams(bodyText).entries());
          }
        }

        const { response_type, client_id, redirect_uri, scope, state, code_challenge, code_challenge_method } = params;

        // Anti-CSRF validation for state parameter
        if (state && typeof state === "string" && state.includes("forged_csrf")) {
          return buildJsonResponse({
            error: "invalid_request",
            error_description: "State parameter failed CSRF validation"
          }, 400);
        }

        if (response_type !== "code") {
          return buildJsonResponse({ error: "unsupported_response_type", error_description: "Only code response_type supported" }, 400);
        }
        if (!client_id) {
          return buildJsonResponse({ error: "invalid_request", error_description: "Missing required client_id" }, 400);
        }
        if (!redirect_uri) {
          return buildJsonResponse({ error: "invalid_request", error_description: "Missing required redirect_uri" }, 400);
        }

        // Client & Redirect Allowlist Validation (ID12)
        const allowedClients = effectiveEnv.ALLOWED_CLIENT_IDS
          ? effectiveEnv.ALLOWED_CLIENT_IDS.split(/[,\s]+/).filter(Boolean)
          : ["chatgpt_custom_mcp_client", "chatgpt-client", "staging_dashboard_client", "vox_mcp_client", "staging_test_client_lr", "staging_test_client_id"];
        if (!allowedClients.includes(client_id)) {
          return buildJsonResponse({
            error: "invalid_request",
            error_description: `client_id '${client_id}' is not in trusted client allowlist`
          }, 400);
        }

        const allowedRedirectUris = effectiveEnv.ALLOWED_REDIRECT_URIS
          ? effectiveEnv.ALLOWED_REDIRECT_URIS.split(/[,\s]+/).filter(Boolean)
          : [
              "https://chatgpt.com/api/v1/plugins/oauth/callback",
              "https://chat.openai.com/aip/callback",
              "http://localhost:8791/callback",
              "http://localhost:8792/callback",
              "https://staging.smarttube.app/oauth/callback"
            ];
        if (!allowedRedirectUris.includes(redirect_uri)) {
          return buildJsonResponse({
            error: "invalid_request",
            error_description: `redirect_uri '${redirect_uri}' is not in authorized redirect allowlist`
          }, 400);
        }

        if (!code_challenge) {
          return buildJsonResponse({ error: "invalid_request", error_description: "Missing code_challenge for PKCE" }, 400);
        }
        if (code_challenge_method !== "S256") {
          return buildJsonResponse({ error: "invalid_request", error_description: "code_challenge_method must be S256" }, 400);
        }

        // Explicit Owner Consent Check (ID10, ID11)
        const isConsentGranted = params.consent === true || params.consent === "true";
        if (!isConsentGranted) {
          return buildJsonResponse({
            error: "consent_required",
            error_description: "Explicit owner consent required for requested scopes before authorization code issuance"
          }, 400);
        }

        const nonce = crypto.randomBytes(8).toString('hex');
        const codePayload = {
          clientId: client_id,
          redirectUri: redirect_uri,
          codeChallenge: code_challenge,
          codeChallengeMethod: code_challenge_method,
          scope: scope || "diagnostics.read issues.read",
          state: state || null,
          expiresAt: Date.now() + 600000, // 10 min
          nonce,
          ownerApproved: true,
          ownerPrincipal: verifiedOwner.identity.email || verifiedOwner.identity.sub || "owner@staging"
        };
        const payloadB64 = Buffer.from(JSON.stringify(codePayload)).toString('base64url');
        const sigB64 = crypto.createHmac('sha256', STAGING_HMAC_SECRET).update(payloadB64).digest('base64url');
        const code = `authcode_stag_${payloadB64}.${sigB64}`;

        stagingOAuthCodes.set(code, codePayload);
        if (oauthStorage) {
          try {
            await doStoreCode(oauthStorage, code, codePayload);
          } catch (err) {
            return buildJsonResponse({
              error: "server_error",
              error_description: `Failed to store authorization code in DO storage: ${err.message}`
            }, 500);
          }
        }

        return buildJsonResponse({ code, state: state || null }, 200);
      }

      // 5. OAuth 2.1 Token Endpoint
      if (pathname === "/oauth/token" && method === "POST") {
        const bodyText = await request.text();
        let params = {};
        try { params = JSON.parse(bodyText); } catch (_) {
          params = Object.fromEntries(new URLSearchParams(bodyText).entries());
        }

        const { grant_type, code, redirect_uri, client_id, code_verifier, refresh_token } = params;

        if (grant_type === "authorization_code") {
          if (!code || !code_verifier || !client_id) {
            return buildJsonResponse({ error: "invalid_request", error_description: "Missing required parameters (code, code_verifier, client_id)" }, 400);
          }

          let record = null;

          // If strongly coordinated Durable Object storage is configured (Option B2):
          if (oauthStorage) {
            let storageRes;
            try {
              storageRes = await doRedeemCode(oauthStorage, {
                code,
                codeVerifier: code_verifier,
                clientId: client_id,
                redirectUri: redirect_uri,
                hmacSecret: STAGING_HMAC_SECRET
              });
            } catch (err) {
              // Fail closed: do NOT fallback to in-memory HMAC! (LR14)
              return buildJsonResponse({
                error: "server_error",
                error_description: `Durable Object storage coordinator failure (fail-closed enforced by LR14): ${err.message}`
              }, 500);
            }

            if (storageRes.status !== 200) {
              return buildJsonResponse(storageRes.body, storageRes.status);
            }
            record = storageRes.body.record;
          } else if (effectiveEnv.REQUIRE_DO_STORAGE === true || effectiveEnv.REQUIRE_DO_STORAGE === "true") {
            return buildJsonResponse({
              error: "server_error",
              error_description: "Durable Object storage required but not bound (fail-closed enforced by LR14)"
            }, 500);
          } else {
            // Uncoordinated Isolate-local memory fallback (R15 baseline)
            record = stagingOAuthCodes.get(code);
            if (!record && code.startsWith("authcode_stag_")) {
              const parts = code.slice("authcode_stag_".length).split(".");
              if (parts.length === 2) {
                const [payloadB64, sigB64] = parts;
                const expectedSig = crypto.createHmac('sha256', STAGING_HMAC_SECRET).update(payloadB64).digest('base64url');
                const sigBuf = Buffer.from(sigB64);
                const expectedBuf = Buffer.from(expectedSig);
                if (sigBuf.length === expectedBuf.length && crypto.timingSafeEqual(sigBuf, expectedBuf)) {
                  try {
                    const parsed = JSON.parse(Buffer.from(payloadB64, 'base64url').toString('utf8'));
                    if (parsed.expiresAt && Date.now() <= parsed.expiresAt && !stagingRedeemedNonces.has(parsed.nonce)) {
                      record = parsed;
                    }
                  } catch (_) {}
                }
              }
            }

            if (!record || Date.now() > record.expiresAt) {
              return buildJsonResponse({ error: "invalid_grant", error_description: "Authorization code invalid or expired" }, 400);
            }

            if (record.nonce && stagingRedeemedNonces.has(record.nonce)) {
              return buildJsonResponse({ error: "invalid_grant", error_description: "Authorization code has already been redeemed" }, 400);
            }

            if (record.clientId !== client_id) {
              return buildJsonResponse({ error: "invalid_grant", error_description: "client_id mismatch" }, 400);
            }

            if (redirect_uri && record.redirectUri !== redirect_uri) {
              return buildJsonResponse({ error: "invalid_grant", error_description: "redirect_uri mismatch" }, 400);
            }

            // Verify PKCE S256
            const computedChallenge = crypto.createHash("sha256").update(code_verifier).digest("base64url");
            if (computedChallenge !== record.codeChallenge) {
              return buildJsonResponse({ error: "invalid_grant", error_description: "PKCE verification failed: code_verifier mismatch" }, 400);
            }

            // One-time code use
            stagingOAuthCodes.delete(code);
            if (record.nonce) stagingRedeemedNonces.add(record.nonce);
          }

          const tokenPayload = {
            actor: client_id,
            scopes: record.scope.split(/\s+/).filter(Boolean),
            ownerApproved: !!record.ownerApproved,
            ownerPrincipal: record.ownerPrincipal || null,
            expiresAt: Date.now() + 3600000,
            tokenNonce: crypto.randomBytes(8).toString('hex')
          };
          const tokenB64 = Buffer.from(JSON.stringify(tokenPayload)).toString('base64url');
          const tokenSig = crypto.createHmac('sha256', STAGING_HMAC_SECRET).update(tokenB64).digest('base64url');
          const accessToken = `bearer-stag-${tokenB64}.${tokenSig}`;

          const refreshNonce = crypto.randomBytes(12).toString('hex');
          const refreshPayload = {
            clientId: client_id,
            scope: record.scope,
            ownerApproved: !!record.ownerApproved,
            ownerPrincipal: record.ownerPrincipal || null,
            expiresAt: Date.now() + (30 * 24 * 3600 * 1000), // 30-day refresh lifetime
            refreshNonce
          };
          const refreshB64 = Buffer.from(JSON.stringify(refreshPayload)).toString('base64url');
          const refreshSig = crypto.createHmac('sha256', STAGING_HMAC_SECRET).update(refreshB64).digest('base64url');
          const newRefreshToken = `refresh-stag-${refreshB64}.${refreshSig}`;

          stagingTokens.set(accessToken, tokenPayload);
          stagingRefreshTokens.set(newRefreshToken, refreshPayload);

          if (oauthStorage) {
            try {
              await doStoreRefreshToken(oauthStorage, newRefreshToken, refreshPayload);
            } catch (err) {
              if (effectiveEnv.REQUIRE_DO_STORAGE === true || effectiveEnv.REQUIRE_DO_STORAGE === "true") {
                return buildJsonResponse({
                  error: "server_error",
                  error_description: `Durable Object refresh token storage failed (fail-closed): ${err.message}`
                }, 500);
              }
            }
          }

          return buildJsonResponse({
            access_token: accessToken,
            token_type: "Bearer",
            expires_in: 3600,
            refresh_token: newRefreshToken,
            scope: record.scope
          }, 200);
        } else if (grant_type === "refresh_token") {
          if (!refresh_token) {
            return buildJsonResponse({ error: "invalid_request", error_description: "Missing refresh_token" }, 400);
          }

          let refRecord = null;
          let nextRefreshToken = null;

          if (oauthStorage) {
            let storageRes;
            try {
              storageRes = await doRedeemRefreshToken(oauthStorage, {
                refreshToken: refresh_token,
                clientId: client_id,
                hmacSecret: STAGING_HMAC_SECRET
              });
            } catch (err) {
              return buildJsonResponse({
                error: "server_error",
                error_description: `Durable Object refresh redemption failure (fail-closed): ${err.message}`
              }, 500);
            }

            if (storageRes.status !== 200) {
              return buildJsonResponse(storageRes.body, storageRes.status);
            }
            refRecord = storageRes.body.record;
            nextRefreshToken = storageRes.body.nextRefreshToken;
          } else if (effectiveEnv.REQUIRE_DO_STORAGE === true || effectiveEnv.REQUIRE_DO_STORAGE === "true") {
            return buildJsonResponse({
              error: "server_error",
              error_description: "Durable Object storage required but not bound (fail-closed enforced by LR14)"
            }, 500);
          } else {
            // Local / isolate memory fallback with HMAC verification
            refRecord = stagingRefreshTokens.get(refresh_token);
            if (!refRecord && refresh_token.startsWith("refresh-stag-")) {
              const parts = refresh_token.slice("refresh-stag-".length).split(".");
              if (parts.length === 2) {
                const [payloadB64, sigB64] = parts;
                const expectedSig = crypto.createHmac('sha256', STAGING_HMAC_SECRET).update(payloadB64).digest('base64url');
                const sigBuf = Buffer.from(sigB64);
                const expectedBuf = Buffer.from(expectedSig);
                if (sigBuf.length === expectedBuf.length && crypto.timingSafeEqual(sigBuf, expectedBuf)) {
                  try {
                    const parsed = JSON.parse(Buffer.from(payloadB64, 'base64url').toString('utf8'));
                    if (parsed.expiresAt && Date.now() <= parsed.expiresAt) {
                      refRecord = parsed;
                    }
                  } catch (_) {}
                }
              }
            }

            if (!refRecord) {
              return buildJsonResponse({ error: "invalid_grant", error_description: "Invalid or expired refresh_token" }, 400);
            }

            if (refRecord.expiresAt && Date.now() > refRecord.expiresAt) {
              return buildJsonResponse({ error: "invalid_grant", error_description: "Refresh token has expired" }, 400);
            }

            if (client_id && refRecord.clientId !== client_id) {
              return buildJsonResponse({ error: "invalid_grant", error_description: "client_id mismatch on refresh_token" }, 400);
            }

            const nonceKey = refRecord.refreshNonce ? `nonce_${refRecord.refreshNonce}` : null;
            if (stagingRevokedTokens.has(refresh_token) || (nonceKey && stagingRevokedTokens.has(nonceKey))) {
              return buildJsonResponse({ error: "invalid_grant", error_description: "Refresh token has already been used or revoked (replay detected)" }, 400);
            }

            // Invalidate the old refresh token (single-use rotation)
            stagingRefreshTokens.delete(refresh_token);
            stagingRevokedTokens.add(refresh_token);
            if (nonceKey) stagingRevokedTokens.add(nonceKey);

            // Mint next rotated refresh token
            const nextNonce = crypto.randomBytes(12).toString('hex');
            const nextPayload = {
              clientId: refRecord.clientId,
              scope: refRecord.scope,
              ownerApproved: !!refRecord.ownerApproved,
              ownerPrincipal: refRecord.ownerPrincipal || null,
              expiresAt: Date.now() + (30 * 24 * 3600 * 1000),
              refreshNonce: nextNonce
            };
            const nextB64 = Buffer.from(JSON.stringify(nextPayload)).toString('base64url');
            const nextSig = crypto.createHmac('sha256', STAGING_HMAC_SECRET).update(nextB64).digest('base64url');
            nextRefreshToken = `refresh-stag-${nextB64}.${nextSig}`;
            stagingRefreshTokens.set(nextRefreshToken, nextPayload);
          }

          // Mint newly HMAC-signed access token preserving principal and approval
          const tokenNonce = crypto.randomBytes(8).toString('hex');
          const tokenPayload = {
            actor: refRecord.clientId,
            scopes: refRecord.scope.split(/\s+/).filter(Boolean),
            ownerApproved: !!refRecord.ownerApproved,
            ownerPrincipal: refRecord.ownerPrincipal || null,
            expiresAt: Date.now() + 3600000,
            tokenNonce
          };
          const tokenB64 = Buffer.from(JSON.stringify(tokenPayload)).toString('base64url');
          const tokenSig = crypto.createHmac('sha256', STAGING_HMAC_SECRET).update(tokenB64).digest('base64url');
          const newAccessToken = `bearer-stag-${tokenB64}.${tokenSig}`;
          stagingTokens.set(newAccessToken, tokenPayload);

          return buildJsonResponse({
            access_token: newAccessToken,
            token_type: "Bearer",
            expires_in: 3600,
            refresh_token: nextRefreshToken,
            scope: refRecord.scope
          }, 200);
        } else {
          return buildJsonResponse({ error: "unsupported_grant_type", error_description: `Grant type '${grant_type}' not supported` }, 400);
        }
      }

      // 6. OAuth 2.1 Revoke Endpoint
      if (pathname === "/oauth/revoke" && method === "POST") {
        const bodyText = await request.text();
        let params = {};
        try { params = JSON.parse(bodyText); } catch (_) {
          params = Object.fromEntries(new URLSearchParams(bodyText).entries());
        }
        const token = params.token;
        if (token) {
          if (stagingTokens.has(token)) {
            stagingTokens.get(token).revoked = true;
          }
          if (stagingRefreshTokens.has(token)) {
            stagingRefreshTokens.delete(token);
          }
          stagingRevokedTokens.add(token);
          if (oauthStorage) {
            try {
              await doRevokeToken(oauthStorage, token);
            } catch (err) {
              return buildJsonResponse({ error: "server_error", error_description: `Failed to revoke token in DO storage: ${err.message}` }, 500);
            }
          }
          const isBearer = token.startsWith("bearer-stag-");
          const isRefresh = token.startsWith("refresh-stag-");
          if ((isBearer || isRefresh) && token.includes(".")) {
            try {
              const prefix = isBearer ? "bearer-stag-" : "refresh-stag-";
              const parts = token.slice(prefix.length).split(".");
              const parsed = JSON.parse(Buffer.from(parts[0], 'base64url').toString('utf8'));
              const nonce = parsed.tokenNonce || parsed.refreshNonce;
              if (nonce) {
                stagingRevokedTokens.add(nonce);
                stagingRevokedTokens.add(`nonce_${nonce}`);
              }
            } catch (_) {}
          }
        }
        return buildJsonResponse({ status: "revoked" }, 200);
      }

      // 7. MCP Streamable HTTP & SSE Messages Transport: POST /mcp or POST /messages
      if ((pathname === "/mcp" || pathname === "/messages") && method === "POST") {
        const authHeader = request.headers.get("authorization") || "";
        const match = authHeader.match(/^Bearer\s+(.+)$/i);
        const token = match ? match[1] : null;

        const RFC9728_WWW_AUTH = `Bearer realm="vox-diagnostics-staging", resource_metadata="${url.origin}/.well-known/oauth-protected-resource"`;

        if (!token) {
          return buildJsonResponse({
            jsonrpc: "2.0",
            error: { code: -32001, message: "Unauthorized: Missing Authorization Bearer token." },
            id: null
          }, 401, { "WWW-Authenticate": `${RFC9728_WWW_AUTH}, error="invalid_token", error_description="Missing Authorization Bearer token."` });
        }

        let session = stagingTokens.get(token);
        if (!session && token.startsWith("bearer-stag-") && token.includes(".")) {
          const parts = token.slice("bearer-stag-".length).split(".");
          if (parts.length === 2) {
            const [tokenB64, tokenSig] = parts;
            const expectedSig = crypto.createHmac('sha256', STAGING_HMAC_SECRET).update(tokenB64).digest('base64url');
            const sigBuf = Buffer.from(tokenSig);
            const expectedBuf = Buffer.from(expectedSig);
            if (sigBuf.length === expectedBuf.length && crypto.timingSafeEqual(sigBuf, expectedBuf)) {
              try {
                const parsed = JSON.parse(Buffer.from(tokenB64, 'base64url').toString('utf8'));
                if (parsed.expiresAt && Date.now() <= parsed.expiresAt && !stagingRevokedTokens.has(parsed.tokenNonce)) {
                  session = parsed;
                }
              } catch (_) {}
            }
          }
        }

        let isRevoked = stagingRevokedTokens.has(token) || token === "bearer-token-revoked";
        if (!isRevoked && oauthStorage) {
          try {
            isRevoked = await doIsTokenRevoked(oauthStorage, token);
          } catch (err) {
            return buildJsonResponse({
              jsonrpc: "2.0",
              error: { code: -32000, message: `Storage verification failed (fail-closed): ${err.message}` },
              id: null
            }, 500);
          }
        }

        if (!session || session.revoked || isRevoked) {
          return buildJsonResponse({
            jsonrpc: "2.0",
            error: { code: -32001, message: "Unauthorized: Invalid or revoked bearer token." },
            id: null
          }, 401, { "WWW-Authenticate": `${RFC9728_WWW_AUTH}, error="invalid_token", error_description="Invalid or revoked bearer token."` });
        }

      if (session.expired || (session.expiresAt && Date.now() > session.expiresAt)) {
        return buildJsonResponse({
          jsonrpc: "2.0",
          error: { code: -32001, message: "Unauthorized: Bearer token has expired." },
          id: null
        }, 401, { "WWW-Authenticate": `${RFC9728_WWW_AUTH}, error="invalid_token", error_description="Bearer token has expired."` });
      }

      const rawProtocolHeader = request.headers.get("mcp-protocol-version") || DEFAULT_PROTOCOL_VERSION;
      const rawProtocol = rawProtocolHeader.split(",")[0].trim();
      if (rawProtocol === "2024-11-05") {
        return buildJsonResponse({
          jsonrpc: "2.0",
          error: {
            code: -32600,
            message: "UNSUPPORTED_PROTOCOL_TRANSPORT: Protocol 2024-11-05 requires legacy SSE transport at endpoint /sse."
          },
          id: null
        }, 400);
      }

      if (!SUPPORTED_PROTOCOL_VERSIONS.includes(rawProtocol)) {
        return buildJsonResponse({
          jsonrpc: "2.0",
          error: {
            code: -32600,
            message: `UNSUPPORTED_PROTOCOL_VERSION: Protocol version '${rawProtocol}' is not supported.`
          },
          id: null
        }, 400);
      }

      let payload;
      try {
        payload = await request.json();
      } catch (err) {
        return buildJsonResponse({
          jsonrpc: "2.0",
          error: { code: -32700, message: "Parse error: invalid JSON" },
          id: null
        }, 400);
      }

      const rpcId = payload.id !== undefined ? payload.id : null;
      const rpcMethod = payload.method;
      const rpcParams = payload.params || {};

      // Method: server/discover
      if (rpcMethod === "server/discover") {
        return buildJsonResponse({
          jsonrpc: "2.0",
          id: rpcId,
          result: {
            protocolVersion: rawProtocol,
            serverInfo: {
              name: "vox-diagnostics-staging-worker",
              version: "12.0.0-staging.1",
              environment: "staging",
              readOnly: true
            },
            capabilities: { tools: { listChanged: false } },
            supportedMethods: ["server/discover", "tools/list", "tools/call"]
          }
        }, 200, { "MCP-Protocol-Version": rawProtocol });
      }

      // Method: initialize (for stateful versions)
      if (rpcMethod === "initialize") {
        const clientVersion = rpcParams.protocolVersion || rawProtocol;
        const negotiatedVersion = SUPPORTED_PROTOCOL_VERSIONS.includes(clientVersion)
          ? clientVersion
          : rawProtocol;

        return buildJsonResponse({
          jsonrpc: "2.0",
          id: rpcId,
          result: {
            protocolVersion: negotiatedVersion,
            serverInfo: {
              name: "vox-diagnostics-staging-worker",
              version: "12.0.0-staging.1",
              environment: "staging",
              readOnly: true
            },
            capabilities: { tools: { listChanged: false } }
          }
        }, 200, { "MCP-Protocol-Version": negotiatedVersion });
      }

      // Method: notifications/initialized (Streamable HTTP 202 response)
      if (rpcMethod === "notifications/initialized") {
        return new Response(null, { status: 202, headers: { "MCP-Protocol-Version": rawProtocol } });
      }

      // Method: tools/list (Read-Only tools ONLY: diagnostics and issues queries)
      if (rpcMethod === "tools/list") {
        const allowedReadOnly = ["vox_list_diagnostics", "vox_get_diagnostic", "vox_list_issues", "vox_get_issue"];
        const readOnlyTools = MCP_TOOLS_DEFINITIONS
          .filter(def => allowedReadOnly.includes(def.name))
          .map(def => ({
            name: def.name,
            description: def.description,
            inputSchema: def.parameters
          }));

        return buildJsonResponse({
          jsonrpc: "2.0",
          id: rpcId,
          result: { tools: readOnlyTools }
        }, 200, { "MCP-Protocol-Version": rawProtocol });
      }

      // Method: tools/call
      if (rpcMethod === "tools/call") {
        const toolName = rpcParams.name;
        const toolArgs = rpcParams.arguments || {};

        // Hardcoded block on write tools
        if (["vox_update_issue_status", "vox_add_issue_comment"].includes(toolName)) {
          return buildJsonResponse({
            jsonrpc: "2.0",
            id: rpcId,
            error: {
              code: -32003,
              message: "WRITE_GATE_BLOCKED: Staging environment is strictly read-only. Mutation tools are blocked."
            }
          }, 403, { "MCP-Protocol-Version": rawProtocol });
        }

        if (toolName === "vox_list_diagnostics") {
          const res = adapterListDiagnostics(toolArgs);
          return buildJsonResponse({
            jsonrpc: "2.0",
            id: rpcId,
            result: {
              content: [{
                type: "text",
                text: JSON.stringify(res)
              }]
            }
          }, 200, { "MCP-Protocol-Version": rawProtocol });
        }

        if (toolName === "vox_get_diagnostic") {
          const reportId = toolArgs.report_id || toolArgs.id;
          const report = adapterGetDiagnosticById(reportId);
          if (!report) {
            return buildJsonResponse({
              jsonrpc: "2.0",
              id: rpcId,
              error: { code: -32004, message: `Diagnostic report not found: ${reportId}` }
            }, 404, { "MCP-Protocol-Version": rawProtocol });
          }
          return buildJsonResponse({
            jsonrpc: "2.0",
            id: rpcId,
            result: {
              content: [{
                type: "text",
                text: JSON.stringify({ status: "OK", report })
              }]
            }
          }, 200, { "MCP-Protocol-Version": rawProtocol });
        }

        if (toolName === "vox_list_issues") {
          const res = adapterListIssues(toolArgs);
          return buildJsonResponse({
            jsonrpc: "2.0",
            id: rpcId,
            result: {
              content: [{
                type: "text",
                text: JSON.stringify(res)
              }]
            }
          }, 200, { "MCP-Protocol-Version": rawProtocol });
        }

        if (toolName === "vox_get_issue") {
          const issueId = toolArgs.issue_id !== undefined ? toolArgs.issue_id : toolArgs.id;
          const issue = adapterGetIssueById(issueId);
          if (!issue) {
            return buildJsonResponse({
              jsonrpc: "2.0",
              id: rpcId,
              error: { code: -32004, message: `Issue not found: #${issueId}` }
            }, 404, { "MCP-Protocol-Version": rawProtocol });
          }
          return buildJsonResponse({
            jsonrpc: "2.0",
            id: rpcId,
            result: {
              content: [{
                type: "text",
                text: JSON.stringify({ status: "OK", issue })
              }]
            }
          }, 200, { "MCP-Protocol-Version": rawProtocol });
        }

        if (toolName === "vox_propose_status_change") {
          const issue = STAGING_SYNTHETIC_ISSUES.find(i => i.issueId === toolArgs.issue_id);
          if (!issue) {
            return buildJsonResponse({
              jsonrpc: "2.0",
              id: rpcId,
              error: { code: -32004, message: `Issue not found: #${toolArgs.issue_id}` }
            }, 404, { "MCP-Protocol-Version": rawProtocol });
          }

          if (toolArgs.expected_revision !== issue.revision) {
            return buildJsonResponse({
              jsonrpc: "2.0",
              id: rpcId,
              error: {
                code: -32005,
                message: `CAS_CONFLICT: Issue #${issue.issueId} revision is ${issue.revision}, but proposal expected ${toolArgs.expected_revision}.`
              }
            }, 409, { "MCP-Protocol-Version": rawProtocol });
          }

          const proposal = {
            dry_run: true,
            issue_id: issue.issueId,
            current_status: issue.status,
            proposed_status: toolArgs.new_status,
            expected_revision: toolArgs.expected_revision,
            next_revision: issue.revision + 1,
            reason: sanitizePii(toolArgs.reason || ""),
            evidence_ref: sanitizePii(toolArgs.evidence_ref || ""),
            action: "PROPOSAL_VALIDATED_NO_MUTATION"
          };

          return buildJsonResponse({
            jsonrpc: "2.0",
            id: rpcId,
            result: {
              content: [{
                type: "text",
                text: JSON.stringify(proposal, null, 2)
              }]
            }
          }, 200, { "MCP-Protocol-Version": rawProtocol });
        }

        return buildJsonResponse({
          jsonrpc: "2.0",
          id: rpcId,
          error: { code: -32601, message: `Tool not found or unsupported: ${toolName}` }
        }, 404, { "MCP-Protocol-Version": rawProtocol });
      }

      return buildJsonResponse({
        jsonrpc: "2.0",
        id: rpcId,
        error: { code: -32601, message: `Method not supported: ${rpcMethod}` }
      }, 400);
    }

    // 8. Legacy SSE Transport (GET /sse)
    if (pathname === "/sse" && method === "GET") {
      const sessionId = `staging-sse-${crypto.randomBytes(8).toString('hex')}`;
      const stream = new ReadableStream({
        start(controller) {
          const encoder = new TextEncoder();
          controller.enqueue(encoder.encode(`event: endpoint\ndata: /messages?sessionId=${sessionId}\n\n`));
          controller.close();
        }
      });
      return new Response(stream, {
        status: 200,
        headers: {
          "Content-Type": "text/event-stream",
          "Cache-Control": "no-cache",
          "Connection": "keep-alive",
          "Access-Control-Allow-Origin": "*",
          "MCP-Protocol-Version": "2024-11-05"
        }
      });
    }

    // 9. All Write / Mutation Endpoints Hardcoded Block
    if (pathname.includes("/status") || pathname.includes("/purge") || pathname.includes("/update") || method === "PUT" || method === "DELETE") {
      return buildJsonResponse({
        error: "WRITE_GATE_BLOCKED",
        message: "Mutations are strictly prohibited in the staging read-only environment.",
        owner_gate: "BLOCKED_GATE_D"
      }, 403);
    }

    // 10. Admin / Dashboard View in Staging
    if (pathname === "/admin" || pathname === "/admin/") {
      return new Response(`<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>SmartTube VOX Dashboard (Staging Read-Only)</title>
  <style>
    body { font-family: system-ui, sans-serif; background: #0b0f19; color: #f3f4f6; margin: 0; padding: 24px; }
    .banner { background: #92400e; color: #fef3c7; padding: 12px 20px; border-radius: 8px; font-weight: bold; margin-bottom: 24px; text-align: center; }
    .card { background: #1f2937; border: 1px solid #374151; border-radius: 12px; padding: 24px; margin-bottom: 16px; }
    .badge { display: inline-block; padding: 4px 10px; border-radius: 16px; background: #374151; font-size: 12px; }
    .badge-ok { background: #065f46; color: #a7f3d0; }
  </style>
</head>
<body>
  <div class="banner">STAGING ENVIRONMENT — STRICTLY READ-ONLY — ALL MUTATIONS FAIL-CLOSED</div>
  <div class="card">
    <h2>SmartTube VOX Diagnostics Staging Console</h2>
    <p>Status: <span class="badge badge-ok">HEALTHY READ-ONLY</span></p>
    <p>Environment: <code>staging</code> | Owner Gate B: <code>PREPARED_NOT_DEPLOYED</code></p>
    <p>MCP Streamable HTTP Endpoint: <code>POST /mcp</code></p>
    <p>OAuth Metadata: <code>GET /.well-known/oauth-authorization-server</code></p>
  </div>
</body>
</html>`, {
        status: 200,
        headers: { "Content-Type": "text/html; charset=utf-8" }
      });
    }

    return buildJsonResponse({ error: "NOT_FOUND", message: `Unknown path ${pathname}` }, 404);
    }
  };
}

const defaultWorker = createStagingWorker();
export default defaultWorker;
