/**
 * SmartTube VOX Diagnostics — Test JWT & JWKS Key Fixtures
 * Milestone: VOX12-R18
 *
 * Provides synthetic RSA-2048 keypairs and JWKS loaded from static_test_keys.json.
 * Both test suites and Wrangler local runtime share identical keys across processes.
 * ZERO production secrets, ZERO personal information.
 */

import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const keysData = JSON.parse(fs.readFileSync(path.join(__dirname, 'static_test_keys.json'), 'utf8'));

export const TEST_KEY_PRIMARY = {
  kid: keysData.primary.kid,
  jwk: keysData.primary.jwk,
  privateKey: crypto.createPrivateKey(keysData.primary.privateKeyPem),
  publicKey: crypto.createPublicKey(keysData.primary.publicKeyPem)
};

export const TEST_KEY_ROTATION = {
  kid: keysData.rotation.kid,
  jwk: keysData.rotation.jwk,
  privateKey: crypto.createPrivateKey(keysData.rotation.privateKeyPem),
  publicKey: crypto.createPublicKey(keysData.rotation.publicKeyPem)
};

export const TEST_KEY_UNTRUSTED = {
  kid: keysData.untrusted.kid,
  jwk: keysData.untrusted.jwk,
  privateKey: crypto.createPrivateKey(keysData.untrusted.privateKeyPem),
  publicKey: crypto.createPublicKey(keysData.untrusted.publicKeyPem)
};

export const TEST_JWKS = keysData.jwks;

export const TEST_ACCESS_CONFIG = {
  teamDomain: 'smarttube-vox',
  expectedIssuer: 'https://smarttube-vox.cloudflareaccess.com',
  expectedAudience: 'vox-staging-access-app-aud-2026',
  otherAppAudience: 'other-access-app-aud-9999',
  allowedOwnerEmail: 'owner@smarttube.app',
  unauthorizedEmail: 'attacker@evil-corp.test',
  clockSkewSeconds: 60
};

/**
 * Creates a synthetic RS256 signed Cloudflare Access JWT for testing.
 */
export function createTestAccessJwt({
  key = TEST_KEY_PRIMARY,
  issuer = TEST_ACCESS_CONFIG.expectedIssuer,
  audience = TEST_ACCESS_CONFIG.expectedAudience,
  email = TEST_ACCESS_CONFIG.allowedOwnerEmail,
  sub = 'owner-identity-sub-12345',
  expiresInSeconds = 3600,
  notBeforeOffsetSeconds = 0,
  customHeader = {},
  customClaims = {},
  tamperSignature = false
} = {}) {
  const now = Math.floor(Date.now() / 1000);

  const header = {
    alg: 'RS256',
    kid: key.kid,
    typ: 'JWT',
    ...customHeader
  };

  const payload = {
    aud: audience,
    email,
    iss: issuer,
    sub,
    type: 'app',
    identity_provider_id: 'idp-synthetic-test',
    iat: now,
    nbf: now + notBeforeOffsetSeconds,
    exp: now + expiresInSeconds,
    ...customClaims
  };

  const headerB64 = Buffer.from(JSON.stringify(header)).toString('base64url');
  const payloadB64 = Buffer.from(JSON.stringify(payload)).toString('base64url');
  const signingInput = `${headerB64}.${payloadB64}`;

  let sigB64;
  if (header.alg === 'none') {
    sigB64 = '';
  } else if (header.alg === 'HS256') {
    sigB64 = crypto.createHmac('sha256', 'symmetric-test-secret').update(signingInput).digest('base64url');
  } else {
    const signer = crypto.createSign('RSA-SHA256');
    signer.update(signingInput);
    sigB64 = Buffer.from(signer.sign(key.privateKey)).toString('base64url');
  }

  if (tamperSignature && sigB64.length > 5) {
    const alteredChar = sigB64[0] === 'A' ? 'B' : 'A';
    sigB64 = alteredChar + sigB64.slice(1);
  }

  return `${signingInput}.${sigB64}`;
}
