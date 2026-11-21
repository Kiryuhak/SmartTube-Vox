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
    this.failClosedMode = false; // For failure injection (LR14)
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

    if (token.startsWith("bearer-stag-") && token.includes(".")) {
      try {
        const parts = token.slice("bearer-stag-".length).split(".");
        const parsed = JSON.parse(Buffer.from(parts[0], 'base64url').toString('utf8'));
        if (parsed.tokenNonce) {
          this.revokedTokens.add(`nonce_${parsed.tokenNonce}`);
          if (this.storage) {
            await this.storage.put("revoked_nonce:" + parsed.tokenNonce, now);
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

    if (token.startsWith("bearer-stag-") && token.includes(".")) {
      try {
        const parts = token.slice("bearer-stag-".length).split(".");
        const parsed = JSON.parse(Buffer.from(parts[0], 'base64url').toString('utf8'));
        if (parsed.tokenNonce) {
          if (this.revokedTokens.has(`nonce_${parsed.tokenNonce}`)) return true;
          if (this.storage) {
            const storedNonce = await this.storage.get("revoked_nonce:" + parsed.tokenNonce);
            if (storedNonce !== undefined && storedNonce !== null) {
              this.revokedTokens.add(`nonce_${parsed.tokenNonce}`);
              return true;
            }
          }
        }
      } catch (_) {}
    }

    return false;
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
