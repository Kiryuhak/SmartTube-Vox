/**
 * SmartTube VOX Diagnostics — R46 ChatGPT OAuth Client Registration & MCP Verification Matrix
 * Milestone: VOX12-R46
 *
 * Verifies:
 * - Scope hygiene: issues.propose stripped from OAuth metadata and rejected at /oauth/authorize (400 invalid_scope)
 * - Option A Pre-Registered Clients: chatgpt-custom-mcp-client and vox-chatgpt-mcp-staging supported out-of-the-box
 * - Allowed Redirect URIs include stable ChatGPT connector URI: https://chatgpt.com/connector_platform_oauth_redirect
 * - Durable Object Client Registry: storeClient / getClient persistence and isolation
 * - Authenticated Client Registration: POST /oauth/register_client (fails 401 unauthenticated, validates domains, stores in DO)
 * - Exact-match redirect_uri enforcement (no open redirects)
 * - Official MCP SDK Streamable HTTP invocation of read-only tools and write-gate rejection (-32003)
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

function generatePkce() {
  const codeVerifier = crypto.randomBytes(32).toString('base64url');
  const codeChallenge = crypto.createHash('sha256').update(codeVerifier).digest('base64url');
  return { codeVerifier, codeChallenge };
}

test('VOX12-R46 Suite 1: Metadata & Scope Hygiene Matrix', async (t) => {
  const doStorage = new StagingOAuthDurableObject();
  const worker = createStagingWorker({
    ENVIRONMENT: 'staging',
    OWNER_AUTH_PROVIDER: 'github',
    GITHUB_OAUTH_CLIENT_ID: MOCK_GH_CLIENT_ID,
    GITHUB_OAUTH_CLIENT_SECRET: MOCK_GH_CLIENT_SECRET,
    OWNER_GITHUB_USER_ID: PINNED_OWNER_ID,
    OWNER_GITHUB_LOGIN: PINNED_OWNER_LOGIN,
    STAGING_HMAC_SECRET,
    OAUTH_STORAGE: doStorage
  });

  await t.test('R46-REG-01: /.well-known/oauth-authorization-server does NOT advertise issues.propose', async () => {
    const res = await worker.fetch(new Request('http://localhost/.well-known/oauth-authorization-server'));
    assert.equal(res.status, 200);
    const meta = await res.json();
    assert.ok(Array.isArray(meta.scopes_supported));
    assert.ok(!meta.scopes_supported.includes('issues.propose'), 'Must NOT include issues.propose in pilot');
    assert.ok(meta.scopes_supported.includes('diagnostics.read'));
    assert.ok(meta.scopes_supported.includes('issues.read'));
    assert.ok(meta.scopes_supported.includes('offline_access'));
  });

  await t.test('R46-REG-02: /.well-known/oauth-protected-resource does NOT advertise issues.propose', async () => {
    const res = await worker.fetch(new Request('http://localhost/.well-known/oauth-protected-resource'));
    assert.equal(res.status, 200);
    const meta = await res.json();
    assert.ok(Array.isArray(meta.scopes_supported));
    assert.ok(!meta.scopes_supported.includes('issues.propose'), 'Must NOT include issues.propose in pilot');
    assert.equal(meta.resource, 'http://localhost/mcp');
  });

  await t.test('R46-REG-03: /oauth/authorize rejects issues.propose with 400 invalid_scope', async () => {
    const { codeChallenge } = generatePkce();
    const res = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'chatgpt-custom-mcp-client',
        redirect_uri: 'https://chatgpt.com/connector_platform_oauth_redirect',
        code_challenge: codeChallenge,
        code_challenge_method: 'S256',
        scope: 'diagnostics.read issues.read issues.propose'
      })
    }));

    assert.equal(res.status, 400);
    const body = await res.json();
    assert.equal(body.error, 'invalid_scope');
    assert.ok(body.error_description.includes('issues.propose'));
  });
});

test('VOX12-R46 Suite 2: Option A Pre-Registered Clients & Connector Redirect Matrix', async (t) => {
  const doStorage = new StagingOAuthDurableObject();
  const worker = createStagingWorker({
    ENVIRONMENT: 'staging',
    OWNER_AUTH_PROVIDER: 'github',
    GITHUB_OAUTH_CLIENT_ID: MOCK_GH_CLIENT_ID,
    GITHUB_OAUTH_CLIENT_SECRET: MOCK_GH_CLIENT_SECRET,
    OWNER_GITHUB_USER_ID: PINNED_OWNER_ID,
    OWNER_GITHUB_LOGIN: PINNED_OWNER_LOGIN,
    STAGING_HMAC_SECRET,
    OAUTH_STORAGE: doStorage
  });

  await t.test('R46-REG-04: chatgpt-custom-mcp-client with stable connector redirect redirects to GitHub', async () => {
    const { codeChallenge } = generatePkce();
    const res = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'chatgpt-custom-mcp-client',
        redirect_uri: 'https://chatgpt.com/connector_platform_oauth_redirect',
        code_challenge: codeChallenge,
        code_challenge_method: 'S256',
        scope: 'diagnostics.read issues.read offline_access',
        state: 'client_state_123'
      })
    }));

    assert.equal(res.status, 200);
    const body = await res.json();
    assert.ok(body.redirect_url);
    const ghUrl = new URL(body.redirect_url);
    assert.equal(ghUrl.origin, 'https://github.com');
    assert.equal(ghUrl.pathname, '/login/oauth/authorize');
    assert.equal(ghUrl.searchParams.get('client_id'), MOCK_GH_CLIENT_ID);
    assert.ok(ghUrl.searchParams.get('state').startsWith('gh_st_'));
  });

  await t.test('R46-REG-05: vox-chatgpt-mcp-staging client with stable connector redirect succeeds', async () => {
    const { codeChallenge } = generatePkce();
    const res = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'vox-chatgpt-mcp-staging',
        redirect_uri: 'https://chatgpt.com/connector_platform_oauth_redirect',
        code_challenge: codeChallenge,
        code_challenge_method: 'S256',
        scope: 'diagnostics.read issues.read'
      })
    }));

    assert.equal(res.status, 200);
    const body = await res.json();
    assert.ok(body.redirect_url);
  });

  await t.test('R46-REG-06: Pre-registered client fails if redirect_uri is unauthorized domain', async () => {
    const { codeChallenge } = generatePkce();
    const res = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'chatgpt-custom-mcp-client',
        redirect_uri: 'https://attacker.com/evil/callback',
        code_challenge: codeChallenge,
        code_challenge_method: 'S256'
      })
    }));

    assert.equal(res.status, 400);
    const body = await res.json();
    assert.equal(body.error, 'invalid_request');
    assert.ok(body.error_description.includes('authorized redirect allowlist'));
  });
});

test('VOX12-R46 Suite 3: Durable Object Client Registration Matrix', async (t) => {
  const doStorage = new StagingOAuthDurableObject();
  const worker = createStagingWorker({
    ENVIRONMENT: 'staging',
    OWNER_AUTH_PROVIDER: 'github',
    GITHUB_OAUTH_CLIENT_ID: MOCK_GH_CLIENT_ID,
    GITHUB_OAUTH_CLIENT_SECRET: MOCK_GH_CLIENT_SECRET,
    OWNER_GITHUB_USER_ID: PINNED_OWNER_ID,
    OWNER_GITHUB_LOGIN: PINNED_OWNER_LOGIN,
    STAGING_HMAC_SECRET,
    OAUTH_STORAGE: doStorage
  });

  await t.test('R46-REG-07: POST /oauth/register_client without admin credentials fails 401', async () => {
    const res = await worker.fetch(new Request('http://localhost/oauth/register_client', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        client_id: 'new_client_attempt',
        redirect_uris: ['https://chatgpt.com/connector/oauth/cb_123']
      })
    }));

    assert.equal(res.status, 401);
    const body = await res.json();
    assert.equal(body.error, 'unauthorized');
  });

  await t.test('R46-REG-08: POST /oauth/register_client rejects invalid redirect domains', async () => {
    const res = await worker.fetch(new Request('http://localhost/oauth/register_client', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'x-staging-admin-secret': STAGING_HMAC_SECRET
      },
      body: JSON.stringify({
        client_id: 'evil_client',
        redirect_uris: ['https://malicious.org/callback']
      })
    }));

    assert.equal(res.status, 400);
    const body = await res.json();
    assert.equal(body.error, 'invalid_request');
    assert.ok(body.error_description.includes('not authorized'));
  });

  await t.test('R46-REG-09: Successfully registers custom ChatGPT connector callback in DO', async () => {
    const customCallbackUri = 'https://chatgpt.com/connector/oauth/cb_unique_998877';
    const regRes = await worker.fetch(new Request('http://localhost/oauth/register_client', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${STAGING_HMAC_SECRET}`
      },
      body: JSON.stringify({
        client_id: 'chatgpt-custom-cb-998877',
        client_name: 'ChatGPT Dynamic Callback Client',
        redirect_uris: [customCallbackUri],
        allowed_scopes: ['diagnostics.read', 'issues.read', 'offline_access']
      })
    }));

    assert.equal(regRes.status, 201);
    const regBody = await regRes.json();
    assert.equal(regBody.status, 'registered');
    assert.equal(regBody.client.clientId, 'chatgpt-custom-cb-998877');

    // Authorize using newly registered client and exact callback URI
    const { codeChallenge } = generatePkce();
    const authRes = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'chatgpt-custom-cb-998877',
        redirect_uri: customCallbackUri,
        code_challenge: codeChallenge,
        code_challenge_method: 'S256',
        scope: 'diagnostics.read issues.read'
      })
    }));

    assert.equal(authRes.status, 200);
    const authBody = await authRes.json();
    assert.ok(authBody.redirect_url);
  });
});

test('VOX12-R46 Suite 4: Full E2E Flow with Official MCP SDK', async (t) => {
  const doStorage = new StagingOAuthDurableObject();
  const originalFetch = globalThis.fetch;

  let ghTokenExchangeCalled = false;
  let ghUserApiCalled = false;

  globalThis.fetch = async (url, options = {}) => {
    const urlStr = String(url);
    if (urlStr.includes('github.com/login/oauth/access_token')) {
      ghTokenExchangeCalled = true;
      return new Response(JSON.stringify({
        access_token: 'gho_mock_access_token_super_secret_999',
        token_type: 'bearer',
        scope: 'read:user'
      }), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }

    if (urlStr.includes('api.github.com/user')) {
      ghUserApiCalled = true;
      return new Response(JSON.stringify({
        id: Number(PINNED_OWNER_ID),
        login: PINNED_OWNER_LOGIN,
        name: 'Kirill',
        type: 'User'
      }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' }
      });
    }

    return originalFetch(url, options);
  };

  t.after(() => {
    globalThis.fetch = originalFetch;
  });

  const worker = createStagingWorker({
    ENVIRONMENT: 'staging',
    OWNER_AUTH_PROVIDER: 'github',
    GITHUB_OAUTH_CLIENT_ID: MOCK_GH_CLIENT_ID,
    GITHUB_OAUTH_CLIENT_SECRET: MOCK_GH_CLIENT_SECRET,
    OWNER_GITHUB_USER_ID: PINNED_OWNER_ID,
    OWNER_GITHUB_LOGIN: PINNED_OWNER_LOGIN,
    STAGING_HMAC_SECRET,
    OAUTH_STORAGE: doStorage
  });

  const workerServer = http.createServer(async (req, res) => {
    try {
      const url = new URL(req.url, `http://${req.headers.host || 'localhost'}`);
      const headers = new Headers();
      for (const [key, val] of Object.entries(req.headers)) {
        if (Array.isArray(val)) {
          for (const v of val) headers.append(key, v);
        } else if (val !== undefined) {
          headers.set(key, val);
        }
      }

      let body = null;
      if (req.method !== 'GET' && req.method !== 'HEAD') {
        const chunks = [];
        for await (const chunk of req) chunks.push(chunk);
        body = Buffer.concat(chunks);
      }

      const workerReq = new Request(url.toString(), {
        method: req.method,
        headers,
        body
      });

      const workerRes = await worker.fetch(workerReq);
      res.writeHead(workerRes.status, Object.fromEntries(workerRes.headers.entries()));
      const respBuf = Buffer.from(await workerRes.arrayBuffer());
      res.end(respBuf);
    } catch (err) {
      res.writeHead(500, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ error: err.message }));
    }
  });

  await new Promise((resolve) => workerServer.listen(0, '127.0.0.1', resolve));
  const workerPort = workerServer.address().port;
  const workerBase = `http://127.0.0.1:${workerPort}`;

  try {
    // 1. Authorize with chatgpt-custom-mcp-client & connector_platform_oauth_redirect
    const { codeVerifier, codeChallenge } = generatePkce();
    const authRes = await worker.fetch(new Request(`${workerBase}/oauth/authorize`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'chatgpt-custom-mcp-client',
        redirect_uri: 'https://chatgpt.com/connector_platform_oauth_redirect',
        code_challenge: codeChallenge,
        code_challenge_method: 'S256',
        scope: 'diagnostics.read issues.read offline_access',
        state: 'chatgpt_client_state_nonce_abc'
      })
    }));

    assert.equal(authRes.status, 200);
    const { state: ghState } = await authRes.json();
    assert.ok(ghState);

    // 2. Owner completes GitHub authentication callback
    const callbackRes = await worker.fetch(new Request(
      `${workerBase}/auth/github/callback?code=gh_test_code_123&state=${ghState}`,
      { headers: { 'Accept': 'application/json' } }
    ));

    assert.equal(callbackRes.status, 200);
    const cbData = await callbackRes.json();
    assert.equal(cbData.status, 'authenticated');
    assert.equal(cbData.owner, `github:${PINNED_OWNER_LOGIN}:${PINNED_OWNER_ID}`);
    const mcpAuthCode = cbData.code;
    assert.ok(mcpAuthCode.startsWith('authcode_stag_'));

    // 3. ChatGPT exchanges authorization code for MCP tokens
    const tokenRes = await worker.fetch(new Request(`${workerBase}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'authorization_code',
        code: mcpAuthCode,
        client_id: 'chatgpt-custom-mcp-client',
        redirect_uri: 'https://chatgpt.com/connector_platform_oauth_redirect',
        code_verifier: codeVerifier
      })
    }));

    assert.equal(tokenRes.status, 200);
    const tokenBody = await tokenRes.json();
    assert.equal(tokenBody.token_type, 'Bearer');
    assert.ok(tokenBody.access_token.startsWith('bearer-stag-'));
    assert.ok(tokenBody.refresh_token.startsWith('refresh-stag-'));
    assert.equal(tokenBody.scope, 'diagnostics.read issues.read offline_access');

    // 4. Official MCP SDK client invocation over Streamable HTTP transport
    const transport = new StreamableHTTPClientTransport(
      new URL(`${workerBase}/mcp`),
      {
        requestInit: {
          headers: {
            'Authorization': `Bearer ${tokenBody.access_token}`
          }
        }
      }
    );

    const mcpClient = new Client(
      { name: 'chatgpt-test-client', version: '1.0.0' },
      { capabilities: {} }
    );

    await mcpClient.connect(transport);

    // 4a. Verify listTools returns exactly 4 read-only tools
    const toolsResult = await mcpClient.listTools();
    const toolNames = toolsResult.tools.map((t) => t.name);
    assert.deepEqual(toolNames.sort(), [
      'vox_get_diagnostic',
      'vox_get_issue',
      'vox_list_diagnostics',
      'vox_list_issues'
    ].sort());

    // 4b. Call vox_list_diagnostics
    const diagListResult = await mcpClient.callTool({
      name: 'vox_list_diagnostics',
      arguments: { limit: 2 }
    });
    const parsedDiag = JSON.parse(diagListResult.content[0].text);
    assert.equal(parsedDiag.status, 'OK');
    assert.ok(parsedDiag.diagnostics.length > 0);

    // 4c. Call vox_get_issue
    const issueResult = await mcpClient.callTool({
      name: 'vox_get_issue',
      arguments: { id: '124' }
    });
    const parsedIssue = JSON.parse(issueResult.content[0].text);
    assert.equal(parsedIssue.status, 'OK');

    // 4d. Write gate enforcement: vox_update_issue_status must be rejected fail-closed with -32003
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
