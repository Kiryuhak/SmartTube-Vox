import test from 'node:test';
import assert from 'node:assert/strict';
import { createStagingWorker } from '../src/staging_worker.mjs';

test('VOX12-R51 Suite 1: OpenID Discovery & Telemetry Endpoints', async (t) => {
  const worker = createStagingWorker({
    ENVIRONMENT: 'staging',
    STAGING_SECRET_SALT: 'test-salt',
    STAGING_HMAC_SECRET: 'test-hmac-secret-32-chars-minimum-length-ok',
    OWNER_AUTH_PROVIDER: 'github',
    GITHUB_CLIENT_ID: 'test-gh-client',
    GITHUB_CLIENT_SECRET: 'test-gh-secret',
    GITHUB_OWNER_ID: '12345678',
    CHATGPT_CLIENT_ID: 'chatgpt-custom-mcp-client',
  });

  await t.test('R51-OID-01: /.well-known/openid-configuration returns RFC 8414 metadata', async () => {
    const req = new Request('https://vox-diagnostics-staging.amn2402.workers.dev/.well-known/openid-configuration', {
      method: 'GET'
    });
    const res = await worker.fetch(req);
    assert.equal(res.status, 200);
    assert.ok(res.headers.get('content-type').includes('application/json'));
    const json = await res.json();
    assert.equal(json.issuer, 'https://vox-diagnostics-staging.amn2402.workers.dev');
    assert.equal(json.authorization_endpoint, 'https://vox-diagnostics-staging.amn2402.workers.dev/oauth/authorize');
    assert.equal(json.token_endpoint, 'https://vox-diagnostics-staging.amn2402.workers.dev/oauth/token');
  });

  await t.test('R51-OID-02: /.well-known/oauth-authorization-server returns identical metadata', async () => {
    const req = new Request('https://vox-diagnostics-staging.amn2402.workers.dev/.well-known/oauth-authorization-server', {
      method: 'GET'
    });
    const res = await worker.fetch(req);
    assert.equal(res.status, 200);
    const json = await res.json();
    assert.equal(json.issuer, 'https://vox-diagnostics-staging.amn2402.workers.dev');
  });

  await t.test('R51-REF-01: /oauth/token accepts camelCase refreshToken', async () => {
    // Generate valid refresh token first via standard code exchange or mocked token
    const tokenReq = new Request('https://vox-diagnostics-staging.amn2402.workers.dev/oauth/token', {
      method: 'POST',
      headers: {
        'content-type': 'application/json'
      },
      body: JSON.stringify({
        grant_type: 'refresh_token',
        refreshToken: 'invalid-nonexistent-token',
        client_id: 'chatgpt-custom-mcp-client'
      })
    });
    const res = await worker.fetch(tokenReq);
    // Should get 400 invalid_grant, not "Missing refresh_token"
    assert.equal(res.status, 400);
    const json = await res.json();
    assert.equal(json.error, 'invalid_grant');
    assert.notEqual(json.error_description, 'Missing refresh_token');
  });
});
