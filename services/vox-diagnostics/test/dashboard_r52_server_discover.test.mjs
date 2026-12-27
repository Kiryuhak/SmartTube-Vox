import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { createStagingWorker } from '../src/staging_worker.mjs';

const STAGING_SECRET = 'test-hmac-secret-32-chars-minimum-length-ok';

function mintBearerToken() {
  const payload = {
    sub: 'owner_user_id',
    client_id: 'chatgpt-custom-mcp-client',
    tokenNonce: crypto.randomBytes(8).toString('hex'),
    expiresAt: Date.now() + 3600000,
    scope: 'diagnostics.read issues.read'
  };
  const b64 = Buffer.from(JSON.stringify(payload)).toString('base64url');
  const sig = crypto.createHmac('sha256', STAGING_SECRET).update(b64).digest('base64url');
  return `bearer-stag-${b64}.${sig}`;
}

test('VOX12-R52 Suite 1: MCP 2026-07-28 server/discover Specification Compliance', async (t) => {
  const worker = createStagingWorker({
    ENVIRONMENT: 'staging',
    STAGING_SECRET_SALT: 'test-salt',
    STAGING_HMAC_SECRET: STAGING_SECRET,
    OWNER_AUTH_PROVIDER: 'github',
    GITHUB_CLIENT_ID: 'test-gh-client',
    GITHUB_CLIENT_SECRET: 'test-gh-secret',
    GITHUB_OWNER_ID: '12345678',
    CHATGPT_CLIENT_ID: 'chatgpt-custom-mcp-client',
  });

  const bearerToken = mintBearerToken();

  await t.test('R52-DISC-01: server/discover with 2026-07-28 returns complete discovery metadata', async () => {
    const req = new Request('https://vox-diagnostics-staging.amn2402.workers.dev/mcp', {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        'authorization': `Bearer ${bearerToken}`,
        'mcp-protocol-version': '2026-07-28',
        'mcp-method': 'server/discover'
      },
      body: JSON.stringify({
        jsonrpc: '2.0',
        id: 'disc-1',
        method: 'server/discover',
        params: {
          _meta: {
            'io.modelcontextprotocol/protocolVersion': '2026-07-28'
          }
        }
      })
    });

    const res = await worker.fetch(req);
    assert.equal(res.status, 200);
    assert.equal(res.headers.get('mcp-protocol-version'), '2026-07-28');
    const json = await res.json();
    assert.equal(json.jsonrpc, '2.0');
    assert.equal(json.id, 'disc-1');
    assert.ok(json.result);
    assert.equal(json.result.resultType, 'complete');
    assert.equal(json.result.protocolVersion, '2026-07-28');
    assert.ok(Array.isArray(json.result.supportedVersions));
    assert.ok(json.result.supportedVersions.includes('2026-07-28'));
    assert.ok(json.result.supportedVersions.includes('2024-11-05'));
    assert.ok(json.result._meta?.['io.modelcontextprotocol/serverInfo']);
    assert.ok(json.result.capabilities?.tools);
    assert.equal(json.result.tools?.length, 4);
    assert.ok(json.result.tools.every(t => t.readOnlyHint === true));
  });

  await t.test('R52-DISC-02: Header Mcp-Method fallback when body method is omitted', async () => {
    const req = new Request('https://vox-diagnostics-staging.amn2402.workers.dev/mcp', {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        'authorization': `Bearer ${bearerToken}`,
        'mcp-protocol-version': '2026-07-28',
        'mcp-method': 'server/discover'
      },
      body: JSON.stringify({
        jsonrpc: '2.0',
        id: 'disc-header-only',
        params: {}
      })
    });

    const res = await worker.fetch(req);
    assert.equal(res.status, 200);
    const json = await res.json();
    assert.equal(json.id, 'disc-header-only');
    assert.equal(json.result.resultType, 'complete');
    assert.equal(json.result.protocolVersion, '2026-07-28');
  });

  await t.test('R52-DISC-03: tools/list retains MCP-Protocol-Version and readOnlyHint enforcement', async () => {
    const req = new Request('https://vox-diagnostics-staging.amn2402.workers.dev/mcp', {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        'authorization': `Bearer ${bearerToken}`,
        'mcp-protocol-version': '2026-07-28'
      },
      body: JSON.stringify({
        jsonrpc: '2.0',
        id: 'list-1',
        method: 'tools/list'
      })
    });

    const res = await worker.fetch(req);
    assert.equal(res.status, 200);
    assert.equal(res.headers.get('mcp-protocol-version'), '2026-07-28');
    const json = await res.json();
    assert.equal(json.id, 'list-1');
    assert.equal(json.result.tools.length, 4);
    assert.deepEqual(json.result.tools.map(t => t.name).sort(), [
      'vox_get_diagnostic',
      'vox_get_issue',
      'vox_list_diagnostics',
      'vox_list_issues'
    ].sort());
  });

  await t.test('R52-DISC-04: Mutation tools remain strictly blocked (-32003)', async () => {
    const req = new Request('https://vox-diagnostics-staging.amn2402.workers.dev/mcp', {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        'authorization': `Bearer ${bearerToken}`,
        'mcp-protocol-version': '2026-07-28'
      },
      body: JSON.stringify({
        jsonrpc: '2.0',
        id: 'mut-1',
        method: 'tools/call',
        params: {
          name: 'vox_update_issue_status',
          arguments: { id: 'ISSUE-01', status: 'RESOLVED' }
        }
      })
    });

    const res = await worker.fetch(req);
    assert.equal(res.status, 403);
    const json = await res.json();
    assert.equal(json.error.code, -32003);
    assert.ok(json.error.message.includes('WRITE_GATE_BLOCKED'));
  });
});
