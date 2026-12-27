/**
 * SmartTube VOX Diagnostics — R45 GitHub OAuth Owner-Login & MCP Contract Test Matrix
 * Milestone: VOX12-R45
 *
 * Verifies:
 * - Cardless GitHub OAuth Owner Authentication Gateway
 * - Fail-closed handling when GitHub credentials/owner ID are missing
 * - S256 PKCE & Client/Redirect Allowlist Validation
 * - Single-use anti-replay of GitHub callback state
 * - Strict verification of pinned numeric GitHub user ID (51201790 / Kiryuhak)
 * - Complete isolation: GitHub token discarded, never leaked to MCP/ChatGPT
 * - ChatGPT OAuth 2.1 authorization code grant, code replay protection, refresh rotation
 * - Strictly 4 read-only tools exposed via MCP; write tools blocked with -32003 WRITE_GATE_BLOCKED
 * - Cloudflare Access compatibility preserved when OWNER_AUTH_PROVIDER !== 'github'
 */

import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import http from 'node:http';

import { createStagingWorker, StagingOAuthDurableObject } from '../src/staging_worker.mjs';
import { TEST_JWKS, createTestAccessJwt } from './fixtures/test_jwt_keys.mjs';

// Official MCP SDK
import { Client } from '../node_modules/@modelcontextprotocol/sdk/dist/esm/client/index.js';
import { StreamableHTTPClientTransport } from '../node_modules/@modelcontextprotocol/sdk/dist/esm/client/streamableHttp.js';

const PINNED_OWNER_ID = '51201790';
const PINNED_OWNER_LOGIN = 'Kiryuhak';
const MOCK_GH_CLIENT_ID = 'gh_client_mock_123';
const MOCK_GH_CLIENT_SECRET = 'gh_secret_mock_xyz';
const CHATGPT_CLIENT_ID = 'chatgpt-custom-mcp-client';
const CHATGPT_REDIRECT_URI = 'https://chat.openai.com/aip/callback';

function generatePkce() {
  const codeVerifier = crypto.randomBytes(32).toString('base64url');
  const codeChallenge = crypto.createHash('sha256').update(codeVerifier).digest('base64url');
  return { codeVerifier, codeChallenge };
}

test('VOX12-R45 Track A: GitHub OAuth Negative Security Matrix', async (t) => {
  const doStorage = new StagingOAuthDurableObject();

  // Test 1: Missing GitHub OAuth config fails closed with 500
  await t.test('GH-SEC-01: Missing GitHub credentials fails closed with 500', async () => {
    const worker = createStagingWorker({
      ENVIRONMENT: 'staging',
      OWNER_AUTH_PROVIDER: 'github',
      OAUTH_STORAGE: doStorage
      // GITHUB_OAUTH_CLIENT_ID, GITHUB_OAUTH_CLIENT_SECRET, OWNER_GITHUB_USER_ID missing
    });

    const { codeChallenge } = generatePkce();
    const res = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: CHATGPT_CLIENT_ID,
        redirect_uri: CHATGPT_REDIRECT_URI,
        code_challenge: codeChallenge,
        code_challenge_method: 'S256'
      })
    }));

    assert.equal(res.status, 500);
    const body = await res.json();
    assert.equal(body.error, 'server_error');
    assert.ok(body.error_description.includes('not properly configured'));
  });

  // Test 2: Untrusted client_id rejected with 400
  await t.test('GH-SEC-02: Untrusted client_id rejected with 400', async () => {
    const worker = createStagingWorker({
      ENVIRONMENT: 'staging',
      OWNER_AUTH_PROVIDER: 'github',
      GITHUB_OAUTH_CLIENT_ID: MOCK_GH_CLIENT_ID,
      GITHUB_OAUTH_CLIENT_SECRET: MOCK_GH_CLIENT_SECRET,
      OWNER_GITHUB_USER_ID: PINNED_OWNER_ID,
      OAUTH_STORAGE: doStorage
    });

    const { codeChallenge } = generatePkce();
    const res = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'untrusted_malicious_client',
        redirect_uri: CHATGPT_REDIRECT_URI,
        code_challenge: codeChallenge,
        code_challenge_method: 'S256'
      })
    }));

    assert.equal(res.status, 400);
    const body = await res.json();
    assert.equal(body.error, 'invalid_request');
  });

  // Test 3: Disallowed redirect_uri rejected with 400
  await t.test('GH-SEC-03: Disallowed redirect_uri rejected with 400', async () => {
    const worker = createStagingWorker({
      ENVIRONMENT: 'staging',
      OWNER_AUTH_PROVIDER: 'github',
      GITHUB_OAUTH_CLIENT_ID: MOCK_GH_CLIENT_ID,
      GITHUB_OAUTH_CLIENT_SECRET: MOCK_GH_CLIENT_SECRET,
      OWNER_GITHUB_USER_ID: PINNED_OWNER_ID,
      OAUTH_STORAGE: doStorage
    });

    const { codeChallenge } = generatePkce();
    const res = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: CHATGPT_CLIENT_ID,
        redirect_uri: 'https://attacker.example.com/steal_code',
        code_challenge: codeChallenge,
        code_challenge_method: 'S256'
      })
    }));

    assert.equal(res.status, 400);
    const body = await res.json();
    assert.equal(body.error, 'invalid_request');
  });

  // Test 4: Missing PKCE code_challenge rejected with 400
  await t.test('GH-SEC-04: Missing code_challenge rejected with 400', async () => {
    const worker = createStagingWorker({
      ENVIRONMENT: 'staging',
      OWNER_AUTH_PROVIDER: 'github',
      GITHUB_OAUTH_CLIENT_ID: MOCK_GH_CLIENT_ID,
      GITHUB_OAUTH_CLIENT_SECRET: MOCK_GH_CLIENT_SECRET,
      OWNER_GITHUB_USER_ID: PINNED_OWNER_ID,
      OAUTH_STORAGE: doStorage
    });

    const res = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: CHATGPT_CLIENT_ID,
        redirect_uri: CHATGPT_REDIRECT_URI
      })
    }));

    assert.equal(res.status, 400);
  });

  // Test 5: Forged/tampered state rejected on callback
  await t.test('GH-SEC-05: Forged state parameter rejected with 400 on callback', async () => {
    const worker = createStagingWorker({
      ENVIRONMENT: 'staging',
      OWNER_AUTH_PROVIDER: 'github',
      GITHUB_OAUTH_CLIENT_ID: MOCK_GH_CLIENT_ID,
      GITHUB_OAUTH_CLIENT_SECRET: MOCK_GH_CLIENT_SECRET,
      OWNER_GITHUB_USER_ID: PINNED_OWNER_ID,
      OAUTH_STORAGE: doStorage
    });

    const res = await worker.fetch(new Request('http://localhost/auth/github/callback?code=mock_code&state=forged_state_tampered', {
      method: 'GET'
    }));

    assert.equal(res.status, 400);
    const body = await res.json();
    assert.equal(body.error, 'invalid_request');
  });

  // Test 6: Unknown state (not in DO storage) rejected with 400
  await t.test('GH-SEC-06: Unknown/expired state rejected with 400 invalid_grant', async () => {
    const worker = createStagingWorker({
      ENVIRONMENT: 'staging',
      OWNER_AUTH_PROVIDER: 'github',
      GITHUB_OAUTH_CLIENT_ID: MOCK_GH_CLIENT_ID,
      GITHUB_OAUTH_CLIENT_SECRET: MOCK_GH_CLIENT_SECRET,
      OWNER_GITHUB_USER_ID: PINNED_OWNER_ID,
      OAUTH_STORAGE: doStorage
    });

    const res = await worker.fetch(new Request('http://localhost/auth/github/callback?code=mock_code&state=gh_st_random_unknown_9999', {
      method: 'GET'
    }));

    assert.equal(res.status, 400);
    const body = await res.json();
    assert.equal(body.error, 'invalid_grant');
  });

  // Test 7: Cloudflare Access fallback when OWNER_AUTH_PROVIDER is not github
  await t.test('GH-SEC-07: Legacy Access 401 preserved when OWNER_AUTH_PROVIDER is cloudflare_access', async () => {
    const worker = createStagingWorker({
      ENVIRONMENT: 'staging',
      OWNER_AUTH_PROVIDER: 'cloudflare_access',
      OAUTH_STORAGE: doStorage
    });

    const { codeChallenge } = generatePkce();
    const res = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: CHATGPT_CLIENT_ID,
        redirect_uri: CHATGPT_REDIRECT_URI,
        code_challenge: codeChallenge,
        code_challenge_method: 'S256'
      })
    }));

    assert.equal(res.status, 401);
    const body = await res.json();
    assert.equal(body.error, 'unauthorized_client');
  });
});

test('VOX12-R45 Track B: GitHub Owner Authorization Flow & MCP SDK E2E', async (t) => {
  const doStorage = new StagingOAuthDurableObject();

  // We set up a worker with mocked global fetch for GitHub endpoints
  const originalFetch = globalThis.fetch;
  let mockGitHubUser = { id: 51201790, login: 'Kiryuhak', name: 'Kirill' };
  let mockGitHubToken = 'gho_mock_access_token_super_secret_999';
  let ghTokenExchangeCalled = false;
  let ghUserApiCalled = false;

  globalThis.fetch = async (url, options = {}) => {
    const urlStr = String(url);
    if (urlStr.includes('github.com/login/oauth/access_token')) {
      ghTokenExchangeCalled = true;
      return new Response(JSON.stringify({
        access_token: mockGitHubToken,
        token_type: 'bearer',
        scope: 'read:user'
      }), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }

    if (urlStr.includes('api.github.com/user')) {
      ghUserApiCalled = true;
      return new Response(JSON.stringify(mockGitHubUser), {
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
    ALLOWED_CLIENT_IDS: `${CHATGPT_CLIENT_ID},staging_dashboard_client`,
    ALLOWED_REDIRECT_URIS: CHATGPT_REDIRECT_URI,
    OAUTH_STORAGE: doStorage
  });

  let issuedGithubState = null;
  const { codeVerifier, codeChallenge } = generatePkce();

  // Step 1: Initial request to /oauth/authorize -> 302 Redirect to GitHub
  await t.test('E2E-01: /oauth/authorize redirects browser to GitHub OAuth URL', async () => {
    const res = await worker.fetch(new Request('http://localhost/oauth/authorize?response_type=code&client_id=' + CHATGPT_CLIENT_ID + '&redirect_uri=' + encodeURIComponent(CHATGPT_REDIRECT_URI) + '&code_challenge=' + codeChallenge + '&code_challenge_method=S256&state=chatgpt_client_state_abc', {
      method: 'GET'
    }));

    assert.equal(res.status, 302);
    const location = res.headers.get('location');
    assert.ok(location);
    const locUrl = new URL(location);
    assert.equal(locUrl.hostname, 'github.com');
    assert.equal(locUrl.pathname, '/login/oauth/authorize');
    assert.equal(locUrl.searchParams.get('client_id'), MOCK_GH_CLIENT_ID);
    assert.equal(locUrl.searchParams.get('redirect_uri'), 'http://localhost/auth/github/callback');
    assert.equal(locUrl.searchParams.get('scope'), 'read:user');

    issuedGithubState = locUrl.searchParams.get('state');
    assert.ok(issuedGithubState);
    assert.ok(issuedGithubState.startsWith('gh_st_'));
  });

  // Step 2: Negative check — Unauthorized GitHub user ID (e.g. attacker ID 99999999)
  await t.test('E2E-02: Unauthorized GitHub user ID rejected with 403 access_denied', async () => {
    // Temporarily set unauthorized user
    mockGitHubUser = { id: 99999999, login: 'attacker', name: 'Mallory' };

    // Duplicate state to test rejection
    const { codeChallenge: cc2 } = generatePkce();
    const initRes = await worker.fetch(new Request('http://localhost/oauth/authorize?response_type=code&client_id=' + CHATGPT_CLIENT_ID + '&redirect_uri=' + encodeURIComponent(CHATGPT_REDIRECT_URI) + '&code_challenge=' + cc2 + '&code_challenge_method=S256&state=state2', {
      method: 'GET'
    }));
    const loc2 = new URL(initRes.headers.get('location'));
    const attackerState = loc2.searchParams.get('state');

    const cbRes = await worker.fetch(new Request(`http://localhost/auth/github/callback?code=mock_code_attacker&state=${attackerState}`, {
      method: 'GET'
    }));

    assert.equal(cbRes.status, 403);
    const body = await cbRes.json();
    assert.equal(body.error, 'access_denied');
    assert.ok(body.error_description.includes('does not match authorized owner id'));

    // Restore legitimate owner
    mockGitHubUser = { id: 51201790, login: 'Kiryuhak', name: 'Kirill' };
  });

  // Step 3: Legitimate owner callback -> issues ChatGPT code and redirects to ChatGPT redirect_uri
  let mcpAuthCode = null;
  await t.test('E2E-03: Legitimate owner completes GitHub callback -> 302 to ChatGPT with code', async () => {
    ghTokenExchangeCalled = false;
    ghUserApiCalled = false;

    const cbRes = await worker.fetch(new Request(`http://localhost/auth/github/callback?code=valid_gh_code_123&state=${issuedGithubState}`, {
      method: 'GET'
    }));

    assert.equal(cbRes.status, 302);
    assert.ok(ghTokenExchangeCalled, 'Server-to-server token exchange called');
    assert.ok(ghUserApiCalled, 'GitHub user profile queried');

    const targetRedirect = cbRes.headers.get('location');
    assert.ok(targetRedirect);
    const targetUrl = new URL(targetRedirect);
    assert.equal(targetUrl.origin + targetUrl.pathname, CHATGPT_REDIRECT_URI);
    assert.equal(targetUrl.searchParams.get('state'), 'chatgpt_client_state_abc');

    mcpAuthCode = targetUrl.searchParams.get('code');
    assert.ok(mcpAuthCode);
    assert.ok(mcpAuthCode.startsWith('authcode_stag_'));
  });

  // Step 4: State Anti-Replay check — second call with same state fails
  await t.test('E2E-04: Replay of consumed GitHub state rejected with 400 invalid_grant', async () => {
    const replayRes = await worker.fetch(new Request(`http://localhost/auth/github/callback?code=valid_gh_code_123&state=${issuedGithubState}`, {
      method: 'GET'
    }));

    assert.equal(replayRes.status, 400);
    const body = await replayRes.json();
    assert.equal(body.error, 'invalid_grant');
  });

  // Step 5: ChatGPT backend exchanges MCP auth code for Bearer & Refresh tokens
  let mcpAccessToken = null;
  let mcpRefreshToken = null;
  await t.test('E2E-05: /oauth/token exchanges code for MCP Bearer & Refresh token', async () => {
    const tokenRes = await worker.fetch(new Request('http://localhost/oauth/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'authorization_code',
        code: mcpAuthCode,
        client_id: CHATGPT_CLIENT_ID,
        redirect_uri: CHATGPT_REDIRECT_URI,
        code_verifier: codeVerifier
      })
    }));

    assert.equal(tokenRes.status, 200);
    const tokenJson = await tokenRes.json();
    assert.ok(tokenJson.access_token);
    assert.ok(tokenJson.refresh_token);
    assert.equal(tokenJson.token_type, 'Bearer');

    // Crucial security invariant: GitHub token is NOT returned or leaked
    assert.notEqual(tokenJson.access_token, mockGitHubToken);
    assert.notEqual(tokenJson.refresh_token, mockGitHubToken);
    assert.ok(!JSON.stringify(tokenJson).includes('gho_'));

    mcpAccessToken = tokenJson.access_token;
    mcpRefreshToken = tokenJson.refresh_token;
  });

  // Step 6: Code anti-replay — repeat exchange rejected with 400 invalid_grant
  await t.test('E2E-06: Replay of redeemed MCP auth code rejected with 400', async () => {
    const replayRes = await worker.fetch(new Request('http://localhost/oauth/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'authorization_code',
        code: mcpAuthCode,
        client_id: CHATGPT_CLIENT_ID,
        redirect_uri: CHATGPT_REDIRECT_URI,
        code_verifier: codeVerifier
      })
    }));

    assert.equal(replayRes.status, 400);
    const body = await replayRes.json();
    assert.equal(body.error, 'invalid_grant');
  });

  // Step 7: Refresh token rotation in DO
  await t.test('E2E-07: Refresh token rotation succeeds and revokes old refresh token', async () => {
    const refreshRes = await worker.fetch(new Request('http://localhost/oauth/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'refresh_token',
        refresh_token: mcpRefreshToken,
        client_id: CHATGPT_CLIENT_ID
      })
    }));

    assert.equal(refreshRes.status, 200);
    const refreshJson = await refreshRes.json();
    assert.ok(refreshJson.access_token);
    assert.ok(refreshJson.refresh_token);
    assert.notEqual(refreshJson.refresh_token, mcpRefreshToken);

    // Old refresh token must be revoked
    const replayedRefresh = await worker.fetch(new Request('http://localhost/oauth/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'refresh_token',
        refresh_token: mcpRefreshToken,
        client_id: CHATGPT_CLIENT_ID
      })
    }));
    assert.equal(replayedRefresh.status, 400);

    mcpAccessToken = refreshJson.access_token;
  });

  // Step 8: Official MCP SDK connects and exercises the 4 tools
  await t.test('E2E-08: Official MCP SDK Client connects via Streamable HTTP with MCP Bearer', async () => {
    // HTTP bridge server for official MCP SDK
    const server = http.createServer(async (req, res) => {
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

    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    const port = server.address().port;
    const mcpUrl = new URL(`http://127.0.0.1:${port}/mcp`);

    try {
      const transport = new StreamableHTTPClientTransport(mcpUrl, {
        requestInit: {
          headers: {
            'Authorization': `Bearer ${mcpAccessToken}`
          }
        }
      });

      const client = new Client(
        { name: "chatgpt-official-mcp-client", version: "1.0.0" },
        { capabilities: {} }
      );

      await client.connect(transport);

      // 1. tools/list: Strictly 4 read-only tools
      const tools = await client.listTools();
      const names = tools.tools.map(t => t.name).sort();
      assert.deepEqual(names, [
        "vox_get_diagnostic",
        "vox_get_issue",
        "vox_list_diagnostics",
        "vox_list_issues"
      ].sort());

      // 2. vox_list_diagnostics
      const diagList = await client.callTool({ name: "vox_list_diagnostics", arguments: { limit: 2 } });
      const parsedDiag = JSON.parse(diagList.content[0].text);
      assert.equal(parsedDiag.status, "OK");
      assert.ok(parsedDiag.diagnostics.length > 0);

      // 3. vox_get_diagnostic
      const firstId = parsedDiag.diagnostics[0].reportId;
      const diagGet = await client.callTool({ name: "vox_get_diagnostic", arguments: { report_id: firstId } });
      const parsedGet = JSON.parse(diagGet.content[0].text);
      assert.equal(parsedGet.status, "OK");
      assert.equal(parsedGet.report.reportId, firstId);

      // 4. vox_list_issues
      const issuesList = await client.callTool({ name: "vox_list_issues", arguments: {} });
      const parsedIssues = JSON.parse(issuesList.content[0].text);
      assert.equal(parsedIssues.status, "OK");
      assert.ok(parsedIssues.issues.length > 0);

      // 5. vox_get_issue
      const issueGet = await client.callTool({ name: "vox_get_issue", arguments: { id: "124" } });
      const parsedIssue = JSON.parse(issueGet.content[0].text);
      assert.equal(parsedIssue.status, "OK");

      // 6. Mutation tool blocked (-32003)
      let writeBlocked = false;
      try {
        await client.callTool({
          name: "vox_update_issue_status",
          arguments: { id: "124", target_status: "RESOLVED" }
        });
      } catch (err) {
        writeBlocked = true;
        assert.ok(err.message.includes('-32003') || err.message.includes('WRITE_GATE_BLOCKED'));
      }
      assert.ok(writeBlocked, 'Mutation tool must fail-closed with -32003');

      await client.close();
    } finally {
      server.close();
    }
  });
});
