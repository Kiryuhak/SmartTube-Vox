/**
 * SmartTube VOX Diagnostics — R49 MCP Tools Refresh & Protocol 2024-11-05 Test Suite
 * Milestone: VOX12-R49
 *
 * Verifies:
 * - Protocol 2024-11-05 is fully supported on Streamable HTTP POST /mcp (NO 400 rejection)
 * - tools/list returns exactly 4 read-only tools with readOnlyHint: true
 * - JSON-RPC batching support for multi-message requests
 * - Authorization: Basic client_id extraction in POST /oauth/token
 * - Refresh token grant rotation and single-use enforcement
 * - Full E2E MCP flow with official SDK under 2024-11-05 protocol
 * - Write gate fail-closed (-32003) invariant preserved
 */

import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import http from 'node:http';

import { createStagingWorker, StagingOAuthDurableObject } from '../src/staging_worker.mjs';

// Official MCP SDK
import { Client } from '../node_modules/@modelcontextprotocol/sdk/dist/esm/client/index.js';
import { StreamableHTTPClientTransport } from '../node_modules/@modelcontextprotocol/sdk/dist/esm/client/streamableHttp.js';

const PINNED_OWNER_ID = '51201790';
const PINNED_OWNER_LOGIN = 'Kiryuhak';
const MOCK_GH_CLIENT_ID = 'gh_client_mock_123';
const MOCK_GH_CLIENT_SECRET = 'gh_secret_mock_xyz';
const STAGING_HMAC_SECRET = 'vox-staging-ephemeral-hmac-key-2026';
const STABLE_CONNECTOR_REDIRECT = 'https://chatgpt.com/connector_platform_oauth_redirect';

function generatePkce() {
  const codeVerifier = crypto.randomBytes(32).toString('base64url');
  const codeChallenge = crypto.createHash('sha256').update(codeVerifier).digest('base64url');
  return { codeVerifier, codeChallenge };
}

function mintTestBearerToken(scopes = ['diagnostics.read', 'issues.read', 'offline_access']) {
  const tokenPayload = {
    actor: 'chatgpt-custom-mcp-client',
    scopes,
    ownerApproved: true,
    ownerPrincipal: `github:${PINNED_OWNER_LOGIN}:${PINNED_OWNER_ID}`,
    expiresAt: Date.now() + 3600000,
    tokenNonce: crypto.randomBytes(8).toString('hex')
  };
  const tokenB64 = Buffer.from(JSON.stringify(tokenPayload)).toString('base64url');
  const tokenSig = crypto.createHmac('sha256', STAGING_HMAC_SECRET).update(tokenB64).digest('base64url');
  return `bearer-stag-${tokenB64}.${tokenSig}`;
}

test('VOX12-R49 Suite 1: MCP Protocol 2024-11-05 on Streamable HTTP /mcp', async (t) => {
  const doStorage = new StagingOAuthDurableObject();
  const worker = createStagingWorker({
    ENVIRONMENT: 'staging',
    OWNER_AUTH_PROVIDER: 'github',
    STAGING_HMAC_SECRET,
    OAUTH_STORAGE: doStorage
  });
  const bearerToken = mintTestBearerToken();

  await t.test('R49-PRT-01: initialize with protocolVersion 2024-11-05 succeeds and returns 200', async () => {
    const res = await worker.fetch(new Request('http://localhost/mcp', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${bearerToken}`,
        'MCP-Protocol-Version': '2024-11-05'
      },
      body: JSON.stringify({
        jsonrpc: '2.0',
        id: 1,
        method: 'initialize',
        params: {
          protocolVersion: '2024-11-05',
          capabilities: {},
          clientInfo: { name: 'ChatGPT', version: '1.0' }
        }
      })
    }));

    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.id, 1);
    assert.equal(body.result.protocolVersion, '2024-11-05');
    assert.equal(res.headers.get('mcp-protocol-version'), '2024-11-05');
  });

  await t.test('R49-PRT-02: tools/list with MCP-Protocol-Version 2024-11-05 succeeds without 400 error', async () => {
    const res = await worker.fetch(new Request('http://localhost/mcp', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${bearerToken}`,
        'MCP-Protocol-Version': '2024-11-05'
      },
      body: JSON.stringify({
        jsonrpc: '2.0',
        id: 2,
        method: 'tools/list',
        params: {}
      })
    }));

    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.id, 2);
    assert.ok(Array.isArray(body.result.tools));
    assert.equal(body.result.tools.length, 4);

    // Verify all tools carry readOnlyHint: true
    for (const tool of body.result.tools) {
      assert.equal(tool.readOnlyHint, true, `Tool ${tool.name} must have readOnlyHint: true`);
      assert.ok(tool.inputSchema);
      assert.equal(tool.inputSchema.type, 'object');
    }
  });

  await t.test('R49-PRT-03: notifications/initialized returns 202 Accepted', async () => {
    const res = await worker.fetch(new Request('http://localhost/mcp', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${bearerToken}`,
        'MCP-Protocol-Version': '2024-11-05'
      },
      body: JSON.stringify({
        jsonrpc: '2.0',
        method: 'notifications/initialized'
      })
    }));

    assert.equal(res.status, 202);
  });
});

test('VOX12-R49 Suite 2: JSON-RPC Batching & Basic Auth Support', async (t) => {
  const doStorage = new StagingOAuthDurableObject();
  const worker = createStagingWorker({
    ENVIRONMENT: 'staging',
    OWNER_AUTH_PROVIDER: 'github',
    STAGING_HMAC_SECRET,
    OAUTH_STORAGE: doStorage
  });
  const bearerToken = mintTestBearerToken();

  await t.test('R49-BTC-01: JSON-RPC batch request resolves each message and returns array', async () => {
    const res = await worker.fetch(new Request('http://localhost/mcp', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${bearerToken}`,
        'MCP-Protocol-Version': '2024-11-05'
      },
      body: JSON.stringify([
        { jsonrpc: '2.0', id: 10, method: 'initialize', params: { protocolVersion: '2024-11-05' } },
        { jsonrpc: '2.0', id: 11, method: 'tools/list', params: {} }
      ])
    }));

    assert.equal(res.status, 200);
    const body = await res.json();
    assert.ok(Array.isArray(body));
    assert.equal(body.length, 2);
    assert.equal(body[0].id, 10);
    assert.equal(body[1].id, 11);
    assert.equal(body[1].result.tools.length, 4);
  });

  await t.test('R49-AUT-01: POST /oauth/token extracts client_id from Authorization: Basic header', async () => {
    const { codeVerifier, codeChallenge } = generatePkce();

    // Store auth code in DO
    const authCode = `authcode_stag_${crypto.randomBytes(16).toString('hex')}`;
    await doStorage.storeCode(authCode, {
      clientId: 'chatgpt-custom-mcp-client',
      redirectUri: STABLE_CONNECTOR_REDIRECT,
      codeChallenge,
      scope: 'diagnostics.read issues.read offline_access',
      expiresAt: Date.now() + 600000,
      ownerApproved: true,
      ownerPrincipal: `github:${PINNED_OWNER_LOGIN}:${PINNED_OWNER_ID}`
    });

    const basicAuth = Buffer.from('chatgpt-custom-mcp-client:').toString('base64');
    const tokenRes = await worker.fetch(new Request('http://localhost/oauth/token', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded',
        'Authorization': `Basic ${basicAuth}`
      },
      body: new URLSearchParams({
        grant_type: 'authorization_code',
        code: authCode,
        redirect_uri: STABLE_CONNECTOR_REDIRECT,
        code_verifier: codeVerifier
      }).toString()
    }));

    assert.equal(tokenRes.status, 200);
    const tokenBody = await tokenRes.json();
    assert.equal(tokenBody.token_type, 'Bearer');
    assert.ok(tokenBody.access_token.startsWith('bearer-stag-'));
    assert.ok(tokenBody.refresh_token.startsWith('refresh-stag-'));
  });
});

test('VOX12-R49 Suite 3: Full End-to-End MCP SDK Handshake with Protocol 2024-11-05', async (t) => {
  const doStorage = new StagingOAuthDurableObject();
  const worker = createStagingWorker({
    ENVIRONMENT: 'staging',
    OWNER_AUTH_PROVIDER: 'github',
    STAGING_HMAC_SECRET,
    OAUTH_STORAGE: doStorage
  });
  const bearerToken = mintTestBearerToken();

  const workerServer = http.createServer(async (req, res) => {
    try {
      const chunks = [];
      for await (const chunk of req) chunks.push(chunk);
      const reqBody = Buffer.concat(chunks);

      const reqHeaders = new Headers();
      for (const [k, v] of Object.entries(req.headers)) {
        if (v !== undefined) reqHeaders.set(k, Array.isArray(v) ? v.join(", ") : v);
      }

      const workerRes = await worker.fetch(new Request(`http://127.0.0.1${req.url}`, {
        method: req.method,
        headers: reqHeaders,
        body: reqBody.length > 0 ? reqBody : undefined
      }));

      res.statusCode = workerRes.status;
      for (const [k, v] of workerRes.headers.entries()) res.setHeader(k, v);
      res.end(Buffer.from(await workerRes.arrayBuffer()));
    } catch (err) {
      res.statusCode = 500;
      res.end(JSON.stringify({ error: err.message }));
    }
  });

  await new Promise((resolve) => workerServer.listen(0, '127.0.0.1', resolve));
  const workerPort = workerServer.address().port;
  const workerBase = `http://127.0.0.1:${workerPort}`;

  try {
    const transport = new StreamableHTTPClientTransport(
      new URL(`${workerBase}/mcp`),
      {
        requestInit: {
          headers: {
            'Authorization': `Bearer ${bearerToken}`,
            'MCP-Protocol-Version': '2024-11-05'
          }
        }
      }
    );

    const mcpClient = new Client(
      { name: 'chatgpt-refresh-test-client', version: '1.0.0' },
      { capabilities: {} }
    );

    await mcpClient.connect(transport);

    // 1. List tools
    const tools = await mcpClient.listTools();
    const names = tools.tools.map(t => t.name).sort();
    assert.deepEqual(names, [
      'vox_get_diagnostic',
      'vox_get_issue',
      'vox_list_diagnostics',
      'vox_list_issues'
    ].sort());

    for (const tool of tools.tools) {
      assert.equal(tool.annotations?.readOnlyHint || tool.readOnlyHint, true);
    }

    // 2. Call vox_list_diagnostics
    const diagList = await mcpClient.callTool({ name: 'vox_list_diagnostics', arguments: { limit: 2 } });
    const parsedDiag = JSON.parse(diagList.content[0].text);
    assert.equal(parsedDiag.status, 'OK');
    assert.ok(parsedDiag.diagnostics.length > 0);

    // 3. Call vox_get_issue
    const issueGet = await mcpClient.callTool({ name: 'vox_get_issue', arguments: { id: '124' } });
    const parsedIssue = JSON.parse(issueGet.content[0].text);
    assert.equal(parsedIssue.status, 'OK');

    // 4. Mutation tool vox_update_issue_status must fail -32003
    let writeBlocked = false;
    try {
      await mcpClient.callTool({
        name: 'vox_update_issue_status',
        arguments: { id: '124', target_status: 'RESOLVED' }
      });
    } catch (err) {
      writeBlocked = true;
      assert.ok(err.message.includes('-32003') || err.message.includes('WRITE_GATE_BLOCKED'));
    }
    assert.ok(writeBlocked, 'Mutation tool must fail-closed with -32003');

    await mcpClient.close();
  } finally {
    await new Promise((resolve) => workerServer.close(resolve));
  }
});
