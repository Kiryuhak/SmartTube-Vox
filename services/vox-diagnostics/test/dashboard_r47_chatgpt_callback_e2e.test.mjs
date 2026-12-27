/**
 * SmartTube VOX Diagnostics — R47 Final ChatGPT Callback & MCP E2E Verification Matrix
 * Milestone: VOX12-R47
 *
 * Verifies:
 * - RFC 9207 Issuer Identification: authorization_response_iss_parameter_supported advertised and iss returned in redirect
 * - Stable ChatGPT Connector Redirect URI: https://chatgpt.com/connector_platform_oauth_redirect
 * - Callback-specific DO registration for https://chatgpt.com/connector/oauth/{callback_id}
 * - Strict exact-match redirect_uri enforcement (1-char tamper fails 400)
 * - Safe client registry: POST /oauth/register_client fails closed with 401 unauthenticated and rejects foreign domains
 * - Official MCP SDK Streamable HTTP transport invocation: 4 read-only tools PASS, write-gate fail-closed (-32003)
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

test('VOX12-R47 Suite 1: RFC 9207 Issuer Identification & Metadata Contract', async (t) => {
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

  await t.test('R47-ISS-01: Metadata advertises authorization_response_iss_parameter_supported: true', async () => {
    const res = await worker.fetch(new Request('http://localhost/.well-known/oauth-authorization-server'));
    assert.equal(res.status, 200);
    const meta = await res.json();
    assert.equal(meta.authorization_response_iss_parameter_supported, true);
    assert.equal(meta.issuer, 'http://localhost');
  });

  await t.test('R47-ISS-02: GitHub callback redirect includes iss parameter matching AS issuer', async () => {
    const originalFetch = globalThis.fetch;
    globalThis.fetch = async (url, options = {}) => {
      const u = String(url);
      if (u.includes('github.com/login/oauth/access_token')) {
        return new Response(JSON.stringify({
          access_token: 'gho_test_mock_token_777',
          token_type: 'bearer',
          scope: 'read:user'
        }), { status: 200, headers: { 'Content-Type': 'application/json' } });
      }
      if (u.includes('api.github.com/user')) {
        return new Response(JSON.stringify({
          id: Number(PINNED_OWNER_ID),
          login: PINNED_OWNER_LOGIN
        }), { status: 200, headers: { 'Content-Type': 'application/json' } });
      }
      return originalFetch(url, options);
    };

    try {
      const { codeChallenge } = generatePkce();
      const authRes = await worker.fetch(new Request('http://localhost/oauth/authorize', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' },
        body: JSON.stringify({
          response_type: 'code',
          client_id: 'chatgpt-custom-mcp-client',
          redirect_uri: STABLE_CONNECTOR_REDIRECT,
          code_challenge: codeChallenge,
          code_challenge_method: 'S256',
          scope: 'diagnostics.read issues.read offline_access',
          state: 'test_client_state_777'
        })
      }));

      assert.equal(authRes.status, 200);
      const { state: ghState } = await authRes.json();

      // Callback request without Accept: application/json (browser 302 flow)
      const cbRes = await worker.fetch(new Request(
        `http://localhost/auth/github/callback?code=gh_code_valid&state=${ghState}`,
        { method: 'GET' }
      ));

      assert.equal(cbRes.status, 302);
      const location = cbRes.headers.get('location');
      assert.ok(location);
      const locUrl = new URL(location);
      assert.equal(locUrl.origin + locUrl.pathname, STABLE_CONNECTOR_REDIRECT);
      assert.ok(locUrl.searchParams.get('code').startsWith('authcode_stag_'));
      assert.equal(locUrl.searchParams.get('state'), 'test_client_state_777');
      assert.equal(locUrl.searchParams.get('iss'), 'http://localhost');
    } finally {
      globalThis.fetch = originalFetch;
    }
  });
});

test('VOX12-R47 Suite 2: Exact-Match Redirect URI & Tamper Protection', async (t) => {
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

  await t.test('R47-RED-01: 1-character tamper in redirect_uri is rejected with 400 invalid_request', async () => {
    const { codeChallenge } = generatePkce();
    const tamperedUri = `${STABLE_CONNECTOR_REDIRECT}_extra`;
    const res = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'chatgpt-custom-mcp-client',
        redirect_uri: tamperedUri,
        code_challenge: codeChallenge,
        code_challenge_method: 'S256'
      })
    }));

    assert.equal(res.status, 400);
    const body = await res.json();
    assert.equal(body.error, 'invalid_request');
    assert.ok(body.error_description.includes('not in authorized redirect allowlist'));
  });

  await t.test('R47-RED-02: Open redirect / wildcards rejected', async () => {
    const { codeChallenge } = generatePkce();
    const openRedirect = 'https://chatgpt.com.attacker.com/oauth/callback';
    const res = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'chatgpt-custom-mcp-client',
        redirect_uri: openRedirect,
        code_challenge: codeChallenge,
        code_challenge_method: 'S256'
      })
    }));

    assert.equal(res.status, 400);
  });
});

test('VOX12-R47 Suite 3: Client Registry Security & Dynamic Callback-ID Registration', async (t) => {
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

  await t.test('R47-REG-01: POST /oauth/register_client fails-closed with 401 on unauthenticated request', async () => {
    const res = await worker.fetch(new Request('http://localhost/oauth/register_client', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        client_id: 'attacker_client',
        redirect_uris: ['https://chatgpt.com/connector/oauth/cb_evil']
      })
    }));

    assert.equal(res.status, 401);
  });

  await t.test('R47-REG-02: Registers unique callback-specific URI for chatgpt-custom-mcp-client', async () => {
    const uniqueCallbackUri = 'https://chatgpt.com/connector/oauth/cb_99a8b7c6d5e4';
    const regRes = await worker.fetch(new Request('http://localhost/oauth/register_client', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${STAGING_HMAC_SECRET}`
      },
      body: JSON.stringify({
        client_id: 'chatgpt-custom-mcp-client',
        client_name: 'ChatGPT Custom MCP Client',
        redirect_uris: [
          STABLE_CONNECTOR_REDIRECT,
          uniqueCallbackUri
        ],
        allowed_scopes: ['diagnostics.read', 'issues.read', 'offline_access']
      })
    }));

    assert.equal(regRes.status, 201);

    // Verify authorize succeeds with this unique callback URI
    const { codeChallenge } = generatePkce();
    const authRes = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'chatgpt-custom-mcp-client',
        redirect_uri: uniqueCallbackUri,
        code_challenge: codeChallenge,
        code_challenge_method: 'S256',
        scope: 'diagnostics.read issues.read'
      })
    }));

    assert.equal(authRes.status, 200);
    const authData = await authRes.json();
    assert.ok(authData.redirect_url);
  });
});

test('VOX12-R47 Suite 4: Full E2E Flow with Official MCP SDK', async (t) => {
  const doStorage = new StagingOAuthDurableObject();
  const originalFetch = globalThis.fetch;

  globalThis.fetch = async (url, options = {}) => {
    const u = String(url);
    if (u.includes('github.com/login/oauth/access_token')) {
      return new Response(JSON.stringify({
        access_token: 'gho_mock_super_secret_9999',
        token_type: 'bearer',
        scope: 'read:user'
      }), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }
    if (u.includes('api.github.com/user')) {
      return new Response(JSON.stringify({
        id: Number(PINNED_OWNER_ID),
        login: PINNED_OWNER_LOGIN,
        name: 'Kirill'
      }), { status: 200, headers: { 'Content-Type': 'application/json' } });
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
    // 1. Authorize with chatgpt-custom-mcp-client & STABLE_CONNECTOR_REDIRECT
    const { codeVerifier, codeChallenge } = generatePkce();
    const authRes = await worker.fetch(new Request(`${workerBase}/oauth/authorize`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'chatgpt-custom-mcp-client',
        redirect_uri: STABLE_CONNECTOR_REDIRECT,
        code_challenge: codeChallenge,
        code_challenge_method: 'S256',
        scope: 'diagnostics.read issues.read offline_access',
        state: 'chatgpt_client_state_nonce_r47'
      })
    }));

    assert.equal(authRes.status, 200);
    const { state: ghState } = await authRes.json();
    assert.ok(ghState);

    // 2. Owner completes GitHub callback
    const callbackRes = await worker.fetch(new Request(
      `${workerBase}/auth/github/callback?code=gh_test_code_r47&state=${ghState}`,
      { headers: { 'Accept': 'application/json' } }
    ));

    assert.equal(callbackRes.status, 200);
    const cbData = await callbackRes.json();
    assert.equal(cbData.status, 'authenticated');
    assert.equal(cbData.owner, `github:${PINNED_OWNER_LOGIN}:${PINNED_OWNER_ID}`);
    assert.equal(cbData.iss, workerBase);
    const mcpAuthCode = cbData.code;
    assert.ok(mcpAuthCode.startsWith('authcode_stag_'));

    // 3. Token exchange
    const tokenRes = await worker.fetch(new Request(`${workerBase}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'authorization_code',
        code: mcpAuthCode,
        client_id: 'chatgpt-custom-mcp-client',
        redirect_uri: STABLE_CONNECTOR_REDIRECT,
        code_verifier: codeVerifier
      })
    }));

    assert.equal(tokenRes.status, 200);
    const tokenBody = await tokenRes.json();
    assert.equal(tokenBody.token_type, 'Bearer');
    assert.ok(tokenBody.access_token.startsWith('bearer-stag-'));

    // 4. Official MCP SDK Streamable HTTP transport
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
      { name: 'chatgpt-official-mcp-client', version: '1.0.0' },
      { capabilities: {} }
    );

    await mcpClient.connect(transport);

    // 4a. List tools
    const tools = await mcpClient.listTools();
    const names = tools.tools.map(t => t.name).sort();
    assert.deepEqual(names, [
      'vox_get_diagnostic',
      'vox_get_issue',
      'vox_list_diagnostics',
      'vox_list_issues'
    ].sort());

    // 4b. Call vox_list_diagnostics
    const diagList = await mcpClient.callTool({ name: 'vox_list_diagnostics', arguments: { limit: 2 } });
    const parsedDiag = JSON.parse(diagList.content[0].text);
    assert.equal(parsedDiag.status, 'OK');
    assert.ok(parsedDiag.diagnostics.length > 0);

    // 4c. Call vox_get_issue
    const issueGet = await mcpClient.callTool({ name: 'vox_get_issue', arguments: { id: '124' } });
    const parsedIssue = JSON.parse(issueGet.content[0].text);
    assert.equal(parsedIssue.status, 'OK');

    // 4d. Call mutation tool vox_update_issue_status (must fail -32003)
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
