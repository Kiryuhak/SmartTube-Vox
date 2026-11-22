/**
 * SmartTube VOX Diagnostics — Cloudflare Staging OAuth Durable Object Coordinator
 * Milestone: VOX12-R17
 *
 * Implements Option B2: Strongly Consistent, Globally Coordinated Atomic OAuth Storage.
 * Provides atomic single-use code redemption across distributed isolates, race condition serialization,
 * token revocation tracking, replay protection across isolate restarts with SQLite-backed Durable Object storage,
 * and fail-closed handling under storage failure (LR14).
 *
 * Compatible with Cloudflare Workers Durable Object runtime (ctx.storage), Workers RPC, and HTTP fetch dispatch.
 */

import crypto from 'node:crypto';

let BaseDurableObject = class {};
try {
  const cw = await import('cloudflare:workers');
  if (cw && cw.DurableObject) {
    BaseDurableObject = cw.DurableObject;
  }
} catch (_) {}

export class StagingOAuthDurableObject extends BaseDurableObject {
  /**
   * @param {DurableObjectState} state
   * @param {object} env
   */
  constructor(state = {}, env = {}) {
    super(state, env);
    this.ctx = state;
    this.storage = state?.storage || null;
    this.env = env;

    this.codes = new Map();
    this.redeemedCodes = new Map(); // code -> timestamp of redemption
    this.revokedTokens = new Set();
    this.tokens = new Map();
    this.refreshTokens = new Map();
    this.pendingAuths = new Map();
    this.clients = new Map();
    this.failClosedMode = false; // For failure injection (LR14)

    // Pre-populate trusted default clients (Option A: Pre-registered MCP client for ChatGPT)
    const defaultClients = [
      {
        clientId: "chatgpt-custom-mcp-client",
        clientName: "ChatGPT Custom MCP Client",
        tokenEndpointAuthMethod: "none",
        allowedScopes: ["diagnostics.read", "issues.read", "offline_access"],
        redirectUris: [
          "https://chatgpt.com/connector_platform_oauth_redirect",
          "https://chatgpt.com/api/v1/plugins/oauth/callback",
          "https://chat.openai.com/aip/callback",
          "https://chatgpt.com/api/mcp/callback",
          "http://localhost:8791/callback",
          "http://localhost:8792/callback",
          "https://staging.smarttube.app/oauth/callback"
        ],
        createdAt: 1700000000000
      },
      {
        clientId: "vox-chatgpt-mcp-staging",
        clientName: "SmartTube VOX ChatGPT Staging Client",
        tokenEndpointAuthMethod: "none",
        allowedScopes: ["diagnostics.read", "issues.read", "offline_access"],
        redirectUris: [
          "https://chatgpt.com/connector_platform_oauth_redirect",
          "https://chatgpt.com/api/v1/plugins/oauth/callback",
          "https://chat.openai.com/aip/callback",
          "https://chatgpt.com/api/mcp/callback"
        ],
        createdAt: 1700000000000
      }
    ];
    for (const c of defaultClients) {
      this.clients.set(c.clientId, c);
    }
  }

  /**
   * Toggle simulated storage failure for negative testing (LR14).
   * @param {boolean} enable
   */
  simulateStorageFailure(enable = true) {
    this.failClosedMode = enable;
  }

  /**
   * Atomically store an authorization code.
   * @param {string} code
   * @param {object} record
   */
  async storeCode(code, record) {
    if (this.failClosedMode) {
      throw new Error("SIMULATED_DO_STORAGE_FAILURE: Durable Object storage unavailable");
    }

    this.codes.set(code, record);

    if (this.storage) {
      try {
        await this.storage.put("code:" + code, record);
        await this.storage.put("code_created:" + code, Date.now());
      } catch (err) {
        throw new Error(`DO_STORAGE_PUT_FAILED: ${err.message}`);
      }
    }

    return { ok: true };
  }

  /**
   * Atomically redeem an authorization code.
   * Guaranteed single-execution: serialized by the Durable Object single-threaded actor.
   * @param {object} params
   * @param {string} params.code
   * @param {string} params.codeVerifier
   * @param {string} params.clientId
   * @param {string} [params.redirectUri]
   * @param {string} params.hmacSecret
   */
  async redeemCode({ code, codeVerifier, clientId, redirectUri, hmacSecret }) {
    if (this.failClosedMode) {
      throw new Error("SIMULATED_DO_STORAGE_FAILURE: Durable Object storage unavailable");
    }

    // 1. Check if already redeemed globally (in-memory or SQLite storage)
    let isRedeemed = this.redeemedCodes.has(code);
    if (!isRedeemed && this.storage) {
      try {
        const storedRedeemed = await this.storage.get("redeemed:" + code);
        if (storedRedeemed !== undefined && storedRedeemed !== null) {
          isRedeemed = true;
          this.redeemedCodes.set(code, storedRedeemed);
        }
      } catch (err) {
        throw new Error(`DO_STORAGE_GET_FAILED: ${err.message}`);
      }
    }

    if (isRedeemed) {
      return {
        status: 400,
        body: {
          error: "invalid_grant",
          error_description: "Authorization code has already been redeemed (single-use enforced by Durable Object)"
        }
      };
    }

    // 2. Retrieve code record (from in-memory store, persistent SQLite storage, or fallback cryptographic HMAC)
    let record = this.codes.get(code);
    if (!record && this.storage) {
      try {
        record = await this.storage.get("code:" + code);
      } catch (err) {
        throw new Error(`DO_STORAGE_GET_FAILED: ${err.message}`);
      }
    }

    if (!record && code.startsWith("authcode_stag_")) {
      const parts = code.slice("authcode_stag_".length).split(".");
      if (parts.length === 2) {
        const [payloadB64, sigB64] = parts;
        const expectedSig = crypto.createHmac('sha256', hmacSecret).update(payloadB64).digest('base64url');
        const sigBuf = Buffer.from(sigB64);
        const expectedBuf = Buffer.from(expectedSig);
        if (sigBuf.length === expectedBuf.length && crypto.timingSafeEqual(sigBuf, expectedBuf)) {
          try {
            record = JSON.parse(Buffer.from(payloadB64, 'base64url').toString('utf8'));
          } catch (_) {}
        }
      }
    }

    if (!record) {
      return {
        status: 400,
        body: {
          error: "invalid_grant",
          error_description: "Authorization code invalid or cryptographic signature verification failed"
        }
      };
    }

    // 3. Nonce replay check
    if (record.nonce) {
      let isNonceRedeemed = this.redeemedCodes.has(`nonce_${record.nonce}`);
      if (!isNonceRedeemed && this.storage) {
        try {
          const storedNonce = await this.storage.get("nonce:" + record.nonce);
          if (storedNonce !== undefined && storedNonce !== null) {
            isNonceRedeemed = true;
            this.redeemedCodes.set(`nonce_${record.nonce}`, storedNonce);
          }
        } catch (err) {
          throw new Error(`DO_STORAGE_GET_FAILED: ${err.message}`);
        }
      }

      if (isNonceRedeemed) {
        return {
          status: 400,
          body: {
            error: "invalid_grant",
            error_description: "Authorization code nonce has already been redeemed"
          }
        };
      }
    }

    // 4. Expiration check
    if (Date.now() > record.expiresAt) {
      return {
        status: 400,
        body: {
          error: "invalid_grant",
          error_description: "Authorization code has expired"
        }
      };
    }

    // 5. Client ID binding check
    if (record.clientId !== clientId) {
      return {
        status: 400,
        body: {
          error: "invalid_grant",
          error_description: "client_id mismatch"
        }
      };
    }

    // 6. Redirect URI binding check
    if (redirectUri && record.redirectUri !== redirectUri) {
      return {
        status: 400,
        body: {
          error: "invalid_grant",
          error_description: "redirect_uri mismatch"
        }
      };
    }

    // 7. PKCE S256 verification
    const computedChallenge = crypto.createHash("sha256").update(codeVerifier).digest("base64url");
    if (computedChallenge !== record.codeChallenge) {
      return {
        status: 400,
        body: {
          error: "invalid_grant",
          error_description: "PKCE verification failed: code_verifier mismatch"
        }
      };
    }

    // 8. Atomic Consume-Once: mark code as redeemed immediately before returning
    const now = Date.now();
    this.redeemedCodes.set(code, now);
    if (record.nonce) {
      this.redeemedCodes.set(`nonce_${record.nonce}`, now);
    }
    this.codes.delete(code);

    if (this.storage) {
      try {
        await this.storage.put("redeemed:" + code, now);
        if (record.nonce) {
          await this.storage.put("nonce:" + record.nonce, now);
        }
        await this.storage.delete("code:" + code);
      } catch (err) {
        throw new Error(`DO_STORAGE_PUT_FAILED: ${err.message}`);
      }
    }

    return {
      status: 200,
      body: {
        success: true,
        record
      }
    };
  }

  /**
   * Atomically store an issued refresh token.
   * @param {string} refreshToken
   * @param {object} record
   */
  async storeRefreshToken(refreshToken, record) {
    if (this.failClosedMode) {
      throw new Error("SIMULATED_DO_STORAGE_FAILURE: Durable Object storage unavailable");
    }

    this.refreshTokens.set(refreshToken, record);

    if (this.storage) {
      try {
        await this.storage.put("refresh:" + refreshToken, record);
        await this.storage.put("refresh_created:" + refreshToken, Date.now());
      } catch (err) {
        throw new Error(`DO_STORAGE_PUT_FAILED: ${err.message}`);
      }
    }

    return { ok: true };
  }

  /**
   * Atomically redeem and rotate a refresh token.
   * Enforces single-use rotation across all isolates.
   * @param {object} params
   * @param {string} params.refreshToken
   * @param {string} [params.clientId]
   * @param {string} params.hmacSecret
   */
  async redeemRefreshToken({ refreshToken, clientId, hmacSecret }) {
    if (this.failClosedMode) {
      throw new Error("SIMULATED_DO_STORAGE_FAILURE: Durable Object storage unavailable");
    }

    // 1. Check if token or its nonce has already been revoked or redeemed
    let isRevoked = this.revokedTokens.has(refreshToken);
    if (!isRevoked && this.storage) {
      try {
        const storedRevoked = await this.storage.get("revoked:" + refreshToken);
        if (storedRevoked !== undefined && storedRevoked !== null) {
          isRevoked = true;
          this.revokedTokens.add(refreshToken);
        }
      } catch (err) {
        throw new Error(`DO_STORAGE_GET_FAILED: ${err.message}`);
      }
    }

    if (isRevoked) {
      return {
        status: 400,
        body: {
          error: "invalid_grant",
          error_description: "Refresh token has already been used or revoked (replay detected, rotation enforced by Durable Object)"
        }
      };
    }

    // 2. Retrieve refresh record (from in-memory, SQLite DO storage, or fallback HMAC verification)
    let record = this.refreshTokens.get(refreshToken);
    if (!record && this.storage) {
      try {
        record = await this.storage.get("refresh:" + refreshToken);
      } catch (err) {
        throw new Error(`DO_STORAGE_GET_FAILED: ${err.message}`);
      }
    }

    if (!record && refreshToken.startsWith("refresh-stag-")) {
      const parts = refreshToken.slice("refresh-stag-".length).split(".");
      if (parts.length === 2) {
        const [payloadB64, sigB64] = parts;
        const expectedSig = crypto.createHmac('sha256', hmacSecret).update(payloadB64).digest('base64url');
        const sigBuf = Buffer.from(sigB64);
        const expectedBuf = Buffer.from(expectedSig);
        if (sigBuf.length === expectedBuf.length && crypto.timingSafeEqual(sigBuf, expectedBuf)) {
          try {
            record = JSON.parse(Buffer.from(payloadB64, 'base64url').toString('utf8'));
          } catch (_) {}
        }
      }
    }

    if (!record) {
      return {
        status: 400,
        body: {
          error: "invalid_grant",
          error_description: "Refresh token invalid or cryptographic signature verification failed"
        }
      };
    }

    // 3. Nonce replay check
    if (record.refreshNonce) {
      const nonceKey = `nonce_${record.refreshNonce}`;
      let isNonceRevoked = this.revokedTokens.has(nonceKey);
      if (!isNonceRevoked && this.storage) {
        try {
          const storedNonce = await this.storage.get("revoked_nonce:" + record.refreshNonce);
          if (storedNonce !== undefined && storedNonce !== null) {
            isNonceRevoked = true;
            this.revokedTokens.add(nonceKey);
          }
        } catch (err) {
          throw new Error(`DO_STORAGE_GET_FAILED: ${err.message}`);
        }
      }

      if (isNonceRevoked) {
        return {
          status: 400,
          body: {
            error: "invalid_grant",
            error_description: "Refresh token nonce has already been redeemed (replay detected)"
          }
        };
      }
    }

    // 4. Expiration check
    if (record.expiresAt && Date.now() > record.expiresAt) {
      return {
        status: 400,
        body: {
          error: "invalid_grant",
          error_description: "Refresh token has expired"
        }
      };
    }

    // 5. Client binding check
    if (clientId && record.clientId !== clientId) {
      return {
        status: 400,
        body: {
          error: "invalid_grant",
          error_description: "client_id mismatch on refresh_token"
        }
      };
    }

    // 6. Invalidate old refresh token (single-use rotation)
    const now = Date.now();
    this.revokedTokens.add(refreshToken);
    if (record.refreshNonce) {
      this.revokedTokens.add(`nonce_${record.refreshNonce}`);
    }
    this.refreshTokens.delete(refreshToken);

    if (this.storage) {
      try {
        await this.storage.put("revoked:" + refreshToken, now);
        if (record.refreshNonce) {
          await this.storage.put("revoked_nonce:" + record.refreshNonce, now);
        }
        await this.storage.delete("refresh:" + refreshToken);
      } catch (err) {
        throw new Error(`DO_STORAGE_PUT_FAILED: ${err.message}`);
      }
    }

    // 7. Mint next rotated refresh token
    const nextNonce = crypto.randomBytes(12).toString('hex');
    const nextPayload = {
      clientId: record.clientId,
      scope: record.scope,
      ownerApproved: !!record.ownerApproved,
      ownerPrincipal: record.ownerPrincipal || null,
      expiresAt: Date.now() + (30 * 24 * 3600 * 1000), // 30 days
      refreshNonce: nextNonce
    };
    const nextB64 = Buffer.from(JSON.stringify(nextPayload)).toString('base64url');
    const nextSig = crypto.createHmac('sha256', hmacSecret).update(nextB64).digest('base64url');
    const nextRefreshToken = `refresh-stag-${nextB64}.${nextSig}`;

    this.refreshTokens.set(nextRefreshToken, nextPayload);
    if (this.storage) {
      try {
        await this.storage.put("refresh:" + nextRefreshToken, nextPayload);
      } catch (err) {
        throw new Error(`DO_STORAGE_PUT_FAILED: ${err.message}`);
      }
    }

    return {
      status: 200,
      body: {
        success: true,
        record,
        nextRefreshToken
      }
    };
  }

  /**
   * Revoke an issued access or refresh token.
   * @param {string} token
   */
  async revokeToken(token) {
    if (this.failClosedMode) {
      throw new Error("SIMULATED_DO_STORAGE_FAILURE: Durable Object storage unavailable");
    }

    const now = Date.now();
    this.revokedTokens.add(token);

    if (this.storage) {
      try {
        await this.storage.put("revoked:" + token, now);
      } catch (err) {
        throw new Error(`DO_STORAGE_PUT_FAILED: ${err.message}`);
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
          this.revokedTokens.add(`nonce_${nonce}`);
          if (this.storage) {
            await this.storage.put("revoked_nonce:" + nonce, now);
          }
        }
      } catch (_) {}
    }

    return { ok: true };
  }

  /**
   * Check if a token has been revoked globally.
   * @param {string} token
   */
  async isTokenRevoked(token) {
    if (this.failClosedMode) {
      throw new Error("SIMULATED_DO_STORAGE_FAILURE: Durable Object storage unavailable");
    }

    if (this.revokedTokens.has(token)) return true;

    if (this.storage) {
      try {
        const stored = await this.storage.get("revoked:" + token);
        if (stored !== undefined && stored !== null) {
          this.revokedTokens.add(token);
          return true;
        }
      } catch (err) {
        throw new Error(`DO_STORAGE_GET_FAILED: ${err.message}`);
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
          if (this.revokedTokens.has(`nonce_${nonce}`)) return true;
          if (this.storage) {
            const storedNonce = await this.storage.get("revoked_nonce:" + nonce);
            if (storedNonce !== undefined && storedNonce !== null) {
              this.revokedTokens.add(`nonce_${nonce}`);
              return true;
            }
          }
        }
      } catch (_) {}
    }

    return false;
  }

  /**
   * Atomically store a pending OAuth authorization transaction (e.g. before GitHub OAuth redirect).
   * @param {string} state
   * @param {object} record
   */
  async storePendingAuth(state, record) {
    if (this.failClosedMode) {
      throw new Error("SIMULATED_DO_STORAGE_FAILURE: Durable Object storage unavailable");
    }
    this.pendingAuths.set(state, record);
    if (this.storage) {
      try {
        await this.storage.put("pending:" + state, record);
      } catch (err) {
        throw new Error(`DO_STORAGE_PUT_FAILED: ${err.message}`);
      }
    }
    return { ok: true };
  }

  /**
   * Atomically retrieve and delete a pending OAuth authorization transaction (single-use anti-replay).
   * @param {string} state
   * @returns {Promise<object|null>}
   */
  async consumePendingAuth(state) {
    if (this.failClosedMode) {
      throw new Error("SIMULATED_DO_STORAGE_FAILURE: Durable Object storage unavailable");
    }
    let record = this.pendingAuths.get(state);
    if (!record && this.storage) {
      try {
        record = await this.storage.get("pending:" + state);
      } catch (err) {
        throw new Error(`DO_STORAGE_GET_FAILED: ${err.message}`);
      }
    }
    if (record) {
      this.pendingAuths.delete(state);
      if (this.storage) {
        try {
          await this.storage.delete("pending:" + state);
        } catch (_) {}
      }
    }
    return record || null;
  }

  /**
   * Atomically register or update an OAuth client configuration in the Durable Object.
   * @param {object} clientRecord
   * @param {string} clientRecord.clientId
   * @param {string} [clientRecord.clientName]
   * @param {string[]} clientRecord.redirectUris
   * @param {string[]} [clientRecord.allowedScopes]
   * @param {string} [clientRecord.tokenEndpointAuthMethod]
   */
  async storeClient(clientRecord) {
    if (this.failClosedMode) {
      throw new Error("SIMULATED_DO_STORAGE_FAILURE: Durable Object storage unavailable");
    }
    if (!clientRecord || !clientRecord.clientId || typeof clientRecord.clientId !== 'string') {
      throw new Error("INVALID_CLIENT_ID: clientId must be a non-empty string");
    }
    if (!Array.isArray(clientRecord.redirectUris) || clientRecord.redirectUris.length === 0) {
      throw new Error("INVALID_REDIRECT_URIS: redirectUris must be a non-empty array");
    }

    const record = {
      clientId: clientRecord.clientId,
      clientName: clientRecord.clientName || clientRecord.clientId,
      redirectUris: clientRecord.redirectUris,
      allowedScopes: clientRecord.allowedScopes || ["diagnostics.read", "issues.read", "offline_access"],
      tokenEndpointAuthMethod: clientRecord.tokenEndpointAuthMethod || "none",
      createdAt: clientRecord.createdAt || Date.now(),
      updatedAt: Date.now()
    };

    this.clients.set(record.clientId, record);
    if (this.storage) {
      try {
        await this.storage.put("client:" + record.clientId, record);
      } catch (err) {
        throw new Error(`DO_STORAGE_PUT_FAILED: ${err.message}`);
      }
    }
    return { ok: true, client: record };
  }

  /**
   * Retrieve a registered OAuth client from Durable Object storage.
   * @param {string} clientId
   * @returns {Promise<object|null>}
   */
  async getClient(clientId) {
    if (this.failClosedMode) {
      throw new Error("SIMULATED_DO_STORAGE_FAILURE: Durable Object storage unavailable");
    }
    let record = this.clients.get(clientId);
    if (!record && this.storage) {
      try {
        record = await this.storage.get("client:" + clientId);
      } catch (err) {
        throw new Error(`DO_STORAGE_GET_FAILED: ${err.message}`);
      }
      if (record) {
        this.clients.set(clientId, record);
      }
    }
    return record || null;
  }

  /**
   * HTTP Dispatch handler for Durable Object (invocable via stub.fetch(request)).
   * @param {Request} request
   * @returns {Promise<Response>}
   */
  async fetch(request) {
    const url = new URL(request.url);
    const pathname = url.pathname;

    try {
      if (pathname === "/store" && request.method === "POST") {
        const body = await request.json();
        const res = await this.storeCode(body.code, body.record);
        return new Response(JSON.stringify(res), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }

      if (pathname === "/redeem" && request.method === "POST") {
        const body = await request.json();
        const res = await this.redeemCode(body);
        return new Response(JSON.stringify(res.body), {
          status: res.status,
          headers: { "Content-Type": "application/json" }
        });
      }

      if (pathname === "/store_refresh" && request.method === "POST") {
        const body = await request.json();
        const res = await this.storeRefreshToken(body.refreshToken, body.record);
        return new Response(JSON.stringify(res), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }

      if (pathname === "/redeem_refresh" && request.method === "POST") {
        const body = await request.json();
        const res = await this.redeemRefreshToken(body);
        return new Response(JSON.stringify(res.body), {
          status: res.status,
          headers: { "Content-Type": "application/json" }
        });
      }

      if (pathname === "/revoke" && request.method === "POST") {
        const body = await request.json();
        const res = await this.revokeToken(body.token);
        return new Response(JSON.stringify(res), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }

      if (pathname === "/is_revoked" && request.method === "POST") {
        const body = await request.json();
        const revoked = await this.isTokenRevoked(body.token);
        return new Response(JSON.stringify({ revoked }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }

      if (pathname === "/store_pending" && request.method === "POST") {
        const body = await request.json();
        const res = await this.storePendingAuth(body.state, body.record);
        return new Response(JSON.stringify(res), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }

      if (pathname === "/consume_pending" && request.method === "POST") {
        const body = await request.json();
        const record = await this.consumePendingAuth(body.state);
        return new Response(JSON.stringify({ record }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }

      if (pathname === "/store_client" && request.method === "POST") {
        const body = await request.json();
        const res = await this.storeClient(body.clientRecord);
        return new Response(JSON.stringify(res), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }

      if (pathname === "/get_client" && request.method === "POST") {
        const body = await request.json();
        const client = await this.getClient(body.clientId);
        return new Response(JSON.stringify({ client }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }

      if (pathname === "/simulate_failure" && request.method === "POST") {
        const body = await request.json();
        this.simulateStorageFailure(body.enable);
        return new Response(JSON.stringify({ ok: true, failClosedMode: this.failClosedMode }), {
          status: 200,
          headers: { "Content-Type": "application/json" }
        });
      }

      return new Response(JSON.stringify({ error: "Not Found" }), {
        status: 404,
        headers: { "Content-Type": "application/json" }
      });
    } catch (err) {
      return new Response(JSON.stringify({
        error: "durable_object_error",
        message: err.message
      }), {
        status: 500,
        headers: { "Content-Type": "application/json" }
      });
    }
  }
}
