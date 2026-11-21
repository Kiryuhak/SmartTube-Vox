/**
 * SmartTube VOX Diagnostics — Cloudflare Access JWT Validator
 * Milestone: VOX12-R18
 *
 * Implements cryptographic verification of Cloudflare Access JWT assertions:
 *   - RS256 algorithm enforcement (strictly denies 'none', symmetric HS256, or disallowed algs)
 *   - JWKS key resolution by `kid` with support for key rotation
 *   - Full cryptographic signature verification using Node.js / WebCrypto RSA-SHA256
 *   - Strict claims validation:
 *       - Expected Issuer (Cloudflare Access Team domain, e.g. https://<team>.cloudflareaccess.com)
 *       - Expected Audience (Cloudflare Access Application AUD tag)
 *       - Validity period: `exp` (expiration) and `nbf` (not before) with configurable clock skew
 *   - Principal authorization:
 *       - Validates subject identity / email against owner allowlist
 *   - Fail-closed error handling (401 for invalid tokens, 403 for unauthorized identity)
 *   - Zero production secrets or personal information hardcoded
 */

import crypto from 'node:crypto';

export class AccessJwtValidationError extends Error {
  constructor(message, { code = 401, error = 'invalid_token', reason = '' } = {}) {
    super(message);
    this.name = 'AccessJwtValidationError';
    this.code = code;
    this.error = error;
    this.reason = reason;
  }
}

/**
 * Base64URL decode helper.
 */
export function base64UrlDecode(str) {
  try {
    return Buffer.from(str, 'base64url').toString('utf8');
  } catch (err) {
    throw new AccessJwtValidationError('Malformed base64url encoding in JWT', {
      code: 401,
      error: 'invalid_token',
      reason: 'MALFORMED_BASE64URL'
    });
  }
}

/**
 * Parses unverified JWT segments.
 */
export function parseJwtSegments(jwtString) {
  if (typeof jwtString !== 'string' || !jwtString.trim()) {
    throw new AccessJwtValidationError('Missing or empty JWT assertion', {
      code: 401,
      error: 'invalid_token',
      reason: 'EMPTY_TOKEN'
    });
  }

  const parts = jwtString.trim().split('.');
  if (parts.length !== 3) {
    throw new AccessJwtValidationError('JWT must consist of strictly 3 dot-separated segments', {
      code: 401,
      error: 'invalid_token',
      reason: 'INVALID_SEGMENT_COUNT'
    });
  }

  const [headerB64, payloadB64, signatureB64] = parts;
  let header, payload;

  try {
    header = JSON.parse(base64UrlDecode(headerB64));
  } catch (err) {
    throw new AccessJwtValidationError('JWT header is not valid JSON', {
      code: 401,
      error: 'invalid_token',
      reason: 'INVALID_HEADER_JSON'
    });
  }

  try {
    payload = JSON.parse(base64UrlDecode(payloadB64));
  } catch (err) {
    throw new AccessJwtValidationError('JWT payload is not valid JSON', {
      code: 401,
      error: 'invalid_token',
      reason: 'INVALID_PAYLOAD_JSON'
    });
  }

  return {
    header,
    payload,
    headerB64,
    payloadB64,
    signatureB64,
    signingInput: `${headerB64}.${payloadB64}`
  };
}

/**
 * Resolves public key from JWKS by `kid`.
 */
export function resolvePublicKeyFromJwks(jwks, kid) {
  if (!jwks) {
    throw new AccessJwtValidationError('No trusted JWKS provided for validation', {
      code: 401,
      error: 'server_error',
      reason: 'NO_JWKS_CONFIGURED'
    });
  }

  let keys = [];
  if (Array.isArray(jwks)) {
    keys = jwks;
  } else if (jwks.keys && Array.isArray(jwks.keys)) {
    keys = jwks.keys;
  } else if (typeof jwks === 'object') {
    keys = [jwks];
  }

  const keyObj = keys.find(k => k.kid === kid);
  if (!keyObj) {
    throw new AccessJwtValidationError(`Key with kid '${kid}' not found in trusted JWKS`, {
      code: 401,
      error: 'invalid_token',
      reason: 'UNKNOWN_KID'
    });
  }

  try {
    return crypto.createPublicKey({ key: keyObj, format: 'jwk' });
  } catch (err) {
    throw new AccessJwtValidationError(`Failed to import public key from JWKS: ${err.message}`, {
      code: 401,
      error: 'invalid_token',
      reason: 'JWK_IMPORT_FAILED'
    });
  }
}

/**
 * Cryptographically verifies and validates a Cloudflare Access JWT.
 *
 * @param {string} jwtString - Raw JWT string from Cf-Access-Jwt-Assertion
 * @param {object} options
 * @param {object|array} options.jwks - Trusted JWKS keys
 * @param {string} [options.expectedIssuer] - Expected team domain issuer
 * @param {string} [options.expectedAudience] - Expected Access Application AUD tag
 * @param {string[]|Set<string>} [options.allowedPrincipals] - Owner emails/subjects allowlist
 * @param {number} [options.clockSkewSeconds=60] - Allowed clock skew tolerance in seconds
 * @param {string[]} [options.allowedAlgorithms=['RS256']] - Allowed algorithms
 * @param {number} [options.now] - Optional timestamp for testing
 * @returns {object} { valid: true, identity: { email, sub, ... }, payload }
 */
export function verifyAccessJwt(jwtString, {
  jwks,
  expectedIssuer,
  expectedAudience,
  allowedPrincipals,
  clockSkewSeconds = 60,
  allowedAlgorithms = ['RS256'],
  now = Math.floor(Date.now() / 1000)
} = {}) {
  const { header, payload, signingInput, signatureB64 } = parseJwtSegments(jwtString);

  // 1. Enforce Algorithm
  if (!header.alg || !allowedAlgorithms.includes(header.alg)) {
    throw new AccessJwtValidationError(`Algorithm '${header.alg}' is not permitted (must be RS256)`, {
      code: 401,
      error: 'invalid_token',
      reason: 'DISALLOWED_ALGORITHM'
    });
  }

  // 2. Resolve Public Key by kid
  if (!header.kid) {
    throw new AccessJwtValidationError("Missing 'kid' in JWT header", {
      code: 401,
      error: 'invalid_token',
      reason: 'MISSING_KID'
    });
  }

  const publicKey = resolvePublicKeyFromJwks(jwks, header.kid);

  // 3. Cryptographic Signature Verification
  let sigBuffer;
  try {
    sigBuffer = Buffer.from(signatureB64, 'base64url');
  } catch (err) {
    throw new AccessJwtValidationError('Invalid signature encoding', {
      code: 401,
      error: 'invalid_token',
      reason: 'INVALID_SIG_ENCODING'
    });
  }

  const verifier = crypto.createVerify('RSA-SHA256');
  verifier.update(signingInput);
  const isSignatureValid = verifier.verify(publicKey, sigBuffer);

  if (!isSignatureValid) {
    throw new AccessJwtValidationError('Cryptographic signature verification failed', {
      code: 401,
      error: 'invalid_token',
      reason: 'SIGNATURE_VERIFICATION_FAILED'
    });
  }

  // 4. Validate Issuer
  if (expectedIssuer) {
    if (payload.iss !== expectedIssuer) {
      throw new AccessJwtValidationError(`Issuer mismatch: expected '${expectedIssuer}', got '${payload.iss}'`, {
        code: 401,
        error: 'invalid_token',
        reason: 'ISSUER_MISMATCH'
      });
    }
  }

  // 5. Validate Audience
  if (expectedAudience) {
    const audArray = Array.isArray(payload.aud) ? payload.aud : [payload.aud];
    if (!audArray.includes(expectedAudience)) {
      throw new AccessJwtValidationError(`Audience mismatch: expected '${expectedAudience}', got '${payload.aud}'`, {
        code: 401,
        error: 'invalid_token',
        reason: 'AUDIENCE_MISMATCH'
      });
    }
  }

  // 6. Validate Expiration (exp)
  if (typeof payload.exp !== 'number') {
    throw new AccessJwtValidationError("Missing or invalid 'exp' claim in token", {
      code: 401,
      error: 'invalid_token',
      reason: 'MISSING_EXP'
    });
  }
  if (now > payload.exp + clockSkewSeconds) {
    throw new AccessJwtValidationError(`Token has expired (exp: ${payload.exp}, now: ${now})`, {
      code: 401,
      error: 'invalid_token',
      reason: 'TOKEN_EXPIRED'
    });
  }

  // 7. Validate Not Before (nbf)
  if (payload.nbf && typeof payload.nbf === 'number') {
    if (now < payload.nbf - clockSkewSeconds) {
      throw new AccessJwtValidationError(`Token is not yet valid (nbf: ${payload.nbf}, now: ${now})`, {
        code: 401,
        error: 'invalid_token',
        reason: 'TOKEN_NOT_YET_VALID'
      });
    }
  }

  // 8. Validate Owner Principal Allowlist
  if (allowedPrincipals) {
    const allowSet = allowedPrincipals instanceof Set
      ? allowedPrincipals
      : new Set(Array.isArray(allowedPrincipals) ? allowedPrincipals : [allowedPrincipals]);

    const principal = payload.email || payload.sub || payload.identity;
    if (!principal || !allowSet.has(principal)) {
      throw new AccessJwtValidationError(`Principal '${principal || 'unknown'}' is not in the authorized owner allowlist`, {
        code: 403,
        error: 'access_denied',
        reason: 'PRINCIPAL_NOT_ALLOWED'
      });
    }
  }

  return {
    valid: true,
    identity: {
      email: payload.email || null,
      sub: payload.sub || null,
      identityProvider: payload.identity_provider_id || null,
      aud: payload.aud,
      iss: payload.iss
    },
    payload
  };
}
