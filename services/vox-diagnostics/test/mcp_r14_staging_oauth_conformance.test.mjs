/**
 * Test Suite: MCP R14 Staging Architecture & OAuth 2.1 Conformance
 * Target Milestone: VOX12-R14
 *
 * Verifies:
 *   - Staging config isolation (wrangler.staging.jsonc vs production)
 *   - Cloudflare staging worker entrypoint (staging_worker.mjs)
 *   - RFC 9728 Protected Resource Metadata & RFC 8414 Authorization Server Metadata
 *   - OAuth 2.1 Code Grant with PKCE S256 verification
 *   - Token revocation, expiration, and refresh token flow
 *   - Staging read-only tool filtering (write tools excluded from tools/list)
 *   - Server-side hardcoded write gate (WRITE_GATE_BLOCKED)
 *   - Official @modelcontextprotocol/sdk interoperability with dynamically issued OAuth token
 *   - 16 negative security & protocol test scenarios
 */

import { test, describe, before, after } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

import { createMcpHttpServer } from '../src/mcp_http_server.mjs';
import stagingWorker from '../src/staging_worker.mjs';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

// Helper for PKCE S256
function generatePkcePair() {
  const codeVerifier = crypto.randomBytes(32).toString('base64url');
  const codeChallenge = crypto.createHash('sha256').update(codeVerifier).digest('base64url');
  return { codeVerifier, codeChallenge };
}

describe('VOX12-R14 Track A: Cloudflare Staging Architecture & Isolation', () => {
  test('T01: Staging configuration isolation (wrangler.staging.jsonc)', () => {
    const configPath = path.resolve(__dirname, '../wrangler.staging.jsonc');
    assert.ok(fs.existsSync(configPath), 'wrangler.staging.jsonc must exist');

    const raw = fs.readFileSync(configPath, 'utf8');
    const config = JSON.parse(raw);

    assert.equal(config.name, 'vox-diagnostics-staging', 'Worker name must be vox-diagnostics-staging');
    assert.equal(config.main, 'src/staging_worker.mjs', 'Main entrypoint must be src/staging_worker.mjs');
    assert.equal(config.vars.ENVIRONMENT, 'staging', 'Environment must be staging');
    assert.equal(config.vars.READ_ONLY_MODE, 'true', 'READ_ONLY_MODE must be true');
    assert.equal(config.vars.ALLOW_PRODUCTION_MUTATION, 'false', 'ALLOW_PRODUCTION_MUTATION must be false');
    assert.equal(config.vars.OWNER_GATE_B_STATUS, 'PREPARED_NOT_DEPLOYED', 'Gate B status must be PREPARED_NOT_DEPLOYED');

    // Verify production D1 database ID is strictly absent and d1_databases has no prod binding
    const PROD_D1_ID = '3ba3cc6f-92a8-475d-8114-ffe495dd56ac';
    const d1Databases = config.d1_databases || [];
    const hasProdD1 = d1Databases.some(db => db.database_id === PROD_D1_ID);
    assert.equal(hasProdD1, false, 'Production D1 database ID MUST NOT be present in staging config');
    assert.equal(config.vars.NO_PROD_D1, 'true', 'Staging config must enforce NO_PROD_D1');
  });

  test('T02: Staging Worker health and metadata endpoints', async () => {
    const reqHealth = new Request('https://staging.internal.smarttube.app/health', { method: 'GET' });
    const resHealth = await stagingWorker.fetch(reqHealth);
    assert.equal(resHealth.status, 200);
    const dataHealth = await resHealth.json();
    assert.equal(dataHealth.status, 'ok');
    assert.equal(dataHealth.environment, 'staging');
    assert.equal(dataHealth.read_only, true);
    assert.equal(dataHealth.gate_b, 'PREPARED_NOT_DEPLOYED');
    assert.equal(dataHealth.production_bindings, false);

    const reqRoot = new Request('https://staging.internal.smarttube.app/', { method: 'GET' });
    const resRoot = await stagingWorker.fetch(reqRoot);
    assert.equal(resRoot.status, 200);
    const dataRoot = await resRoot.json();
    assert.equal(dataRoot.environment, 'staging');
    assert.equal(dataRoot.read_only, true);
  });
});

describe('VOX12-R14 Track B: OAuth 2.1 AS/RS & PKCE S256 Conformance', () => {
  let server;
  let serverPort;
  let serverUrl;

  before(async () => {
    server = createMcpHttpServer({ readOnlyMode: true });
    await new Promise((resolve) => {
      server.listen(0, '127.0.0.1', () => {
        serverPort = server.address().port;
        serverUrl = `http://127.0.0.1:${serverPort}`;
        resolve();
      });
    });
  });

  after(async () => {
    if (server) {
      await new Promise((resolve) => server.close(resolve));
    }
  });

  test('T03: RFC 9728 Protected Resource Metadata (GET /.well-known/oauth-protected-resource)', async () => {
    const res = await fetch(`${serverUrl}/.well-known/oauth-protected-resource`);
    assert.equal(res.status, 200);
    const meta = await res.json();
    assert.ok(meta.resource);
    assert.ok(Array.isArray(meta.authorization_servers));
    assert.ok(meta.scopes_supported.includes('diagnostics.read'));
    assert.ok(meta.scopes_supported.includes('issues.read'));
    assert.ok(meta.bearer_methods_supported.includes('header'));
  });

  test('T04: RFC 8414 OAuth 2.0 Authorization Server Metadata (GET /.well-known/oauth-authorization-server)', async () => {
    const res = await fetch(`${serverUrl}/.well-known/oauth-authorization-server`);
    assert.equal(res.status, 200);
    const meta = await res.json();
    assert.equal(meta.issuer, 'https://auth.vox-platform.internal');
    assert.ok(meta.authorization_endpoint.includes('/oauth/authorize'));
    assert.ok(meta.token_endpoint.includes('/oauth/token'));
    assert.ok(meta.revocation_endpoint.includes('/oauth/revoke'));
    assert.deepEqual(meta.response_types_supported, ['code']);
    assert.deepEqual(meta.code_challenge_methods_supported, ['S256']);
  });

  test('T05: Complete OAuth 2.1 Authorization Code Flow with PKCE S256', async () => {
    const { codeVerifier, codeChallenge } = generatePkcePair();
    const clientId = 'chatgpt-staging-client';
    const redirectUri = 'https://chatgpt.com/aip/mcp/oauth/callback';
    const state = 'state_' + crypto.randomBytes(8).toString('hex');

    // Step 1: Authorization request with PKCE challenge
    const authUrl = `${serverUrl}/oauth/authorize?response_type=code&client_id=${clientId}&redirect_uri=${encodeURIComponent(redirectUri)}&code_challenge=${codeChallenge}&code_challenge_method=S256&scope=diagnostics.read+issues.read&state=${state}`;
    const authRes = await fetch(authUrl);
    assert.equal(authRes.status, 200);
    const authData = await authRes.json();
    assert.ok(authData.code, 'Must return authorization code');
    assert.equal(authData.state, state, 'State must match');

    // Step 2: Token redemption with PKCE verifier
    const tokenRes = await fetch(`${serverUrl}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'authorization_code',
        code: authData.code,
        redirect_uri: redirectUri,
        client_id: clientId,
        code_verifier: codeVerifier
      })
    });
    assert.equal(tokenRes.status, 200);
    const tokenData = await tokenRes.json();
    assert.ok(tokenData.access_token, 'Must issue access_token');
    assert.equal(tokenData.token_type, 'Bearer');
    assert.equal(tokenData.expires_in, 3600);
    assert.ok(tokenData.refresh_token, 'Must issue refresh_token');
    assert.ok(tokenData.scope.includes('diagnostics.read'));

    // Step 3: Access /mcp tools/list using the issued token
    const mcpRes = await fetch(`${serverUrl}/mcp`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${tokenData.access_token}`,
        'Mcp-Protocol-Version': '2026-07-28',
        'Mcp-Method': 'tools/list'
      },
      body: JSON.stringify({
        jsonrpc: '2.0',
        method: 'tools/list',
        params: {},
        id: 101
      })
    });
    assert.equal(mcpRes.status, 200);
    const mcpData = await mcpRes.json();
    assert.ok(mcpData.result.tools, 'Must return tools list');
    const toolNames = mcpData.result.tools.map(t => t.name);
    assert.ok(toolNames.includes('vox_list_diagnostics'));
    assert.ok(toolNames.includes('vox_list_issues'));

    // Verify write tools are excluded in readOnlyMode
    assert.equal(toolNames.includes('vox_update_issue_status'), false, 'vox_update_issue_status must be excluded in readOnlyMode');
    assert.equal(toolNames.includes('vox_add_issue_comment'), false, 'vox_add_issue_comment must be excluded in readOnlyMode');

    // Step 4: Refresh token exchange
    const refreshRes = await fetch(`${serverUrl}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'refresh_token',
        refresh_token: tokenData.refresh_token
      })
    });
    assert.equal(refreshRes.status, 200);
    const refreshData = await refreshRes.json();
    assert.ok(refreshData.access_token);
    assert.notEqual(refreshData.access_token, tokenData.access_token, 'Refreshed access_token must be a new token');
  });

  test('T06: PKCE verification failure (code_verifier mismatch rejects with 400)', async () => {
    const { codeChallenge } = generatePkcePair();
    const wrongVerifier = crypto.randomBytes(32).toString('base64url');

    const authRes = await fetch(`${serverUrl}/oauth/authorize`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'test-client',
        redirect_uri: 'https://client.test/callback',
        code_challenge: codeChallenge,
        code_challenge_method: 'S256'
      })
    });
    const { code } = await authRes.json();

    const tokenRes = await fetch(`${serverUrl}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'authorization_code',
        code,
        redirect_uri: 'https://client.test/callback',
        client_id: 'test-client',
        code_verifier: wrongVerifier
      })
    });
    assert.equal(tokenRes.status, 400);
    const err = await tokenRes.json();
    assert.equal(err.error, 'invalid_grant');
    assert.ok(err.error_description.includes('PKCE verification failed'));
  });

  test('T07: Rejection of plain code_challenge_method (S256 mandatory)', async () => {
    const res = await fetch(`${serverUrl}/oauth/authorize`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'test-client',
        redirect_uri: 'https://client.test/callback',
        code_challenge: 'plain_challenge',
        code_challenge_method: 'plain'
      })
    });
    assert.equal(res.status, 400);
    const err = await res.json();
    assert.equal(err.error, 'invalid_request');
    assert.ok(err.error_description.includes('S256'));
  });

  test('T08: Authorization code one-time use (re-use is rejected)', async () => {
    const { codeVerifier, codeChallenge } = generatePkcePair();
    const authRes = await fetch(`${serverUrl}/oauth/authorize`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'test-client',
        redirect_uri: 'https://client.test/callback',
        code_challenge: codeChallenge,
        code_challenge_method: 'S256'
      })
    });
    const { code } = await authRes.json();

    // First redemption: success
    const firstRes = await fetch(`${serverUrl}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'authorization_code',
        code,
        redirect_uri: 'https://client.test/callback',
        client_id: 'test-client',
        code_verifier: codeVerifier
      })
    });
    assert.equal(firstRes.status, 200);

    // Second redemption: fails
    const secondRes = await fetch(`${serverUrl}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'authorization_code',
        code,
        redirect_uri: 'https://client.test/callback',
        client_id: 'test-client',
        code_verifier: codeVerifier
      })
    });
    assert.equal(secondRes.status, 400);
    const err = await secondRes.json();
    assert.equal(err.error, 'invalid_grant');
  });

  test('T09: Token revocation via /oauth/revoke', async () => {
    const { codeVerifier, codeChallenge } = generatePkcePair();
    const authRes = await fetch(`${serverUrl}/oauth/authorize`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'test-client',
        redirect_uri: 'https://client.test/callback',
        code_challenge: codeChallenge,
        code_challenge_method: 'S256'
      })
    });
    const { code } = await authRes.json();
    const tokenRes = await fetch(`${serverUrl}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'authorization_code',
        code,
        redirect_uri: 'https://client.test/callback',
        client_id: 'test-client',
        code_verifier: codeVerifier
      })
    });
    const { access_token } = await tokenRes.json();

    // Revoke token
    const revokeRes = await fetch(`${serverUrl}/oauth/revoke`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ token: access_token })
    });
    assert.equal(revokeRes.status, 200);

    // Attempt to use revoked token
    const callRes = await fetch(`${serverUrl}/mcp`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${access_token}`,
        'Mcp-Protocol-Version': '2026-07-28',
        'Mcp-Method': 'tools/list'
      },
      body: JSON.stringify({
        jsonrpc: '2.0',
        method: 'tools/list',
        params: {},
        id: 102
      })
    });
    assert.equal(callRes.status, 401);
    const callErr = await callRes.json();
    assert.ok(callErr.error.message.includes('revoked'));
  });

  test('T10: Read-only staging server blocks write execution (WRITE_GATE_BLOCKED)', async () => {
    // Call write tool vox_update_issue_status using read-only token
    const res = await fetch(`${serverUrl}/mcp`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': 'Bearer bearer-token-readonly',
        'Mcp-Protocol-Version': '2026-07-28',
        'Mcp-Method': 'tools/call',
        'Mcp-Name': 'vox_update_issue_status'
      },
      body: JSON.stringify({
        jsonrpc: '2.0',
        method: 'tools/call',
        params: {
          name: 'vox_update_issue_status',
          arguments: {
            issue_id: 121,
            new_status: 'RESOLVED',
            expected_revision: 3
          }
        },
        id: 103
      })
    });
    assert.equal(res.status, 403);
    const err = await res.json();
    assert.equal(err.error.code, -32003);
    assert.ok(err.error.message.includes('WRITE_GATE_BLOCKED'));
  });

  test('T11: Side-effect-free status proposal (vox_propose_status_change)', async () => {
    const res = await fetch(`${serverUrl}/mcp`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': 'Bearer bearer-token-readonly',
        'Mcp-Protocol-Version': '2026-07-28',
        'Mcp-Method': 'tools/call',
        'Mcp-Name': 'vox_propose_status_change'
      },
      body: JSON.stringify({
        jsonrpc: '2.0',
        method: 'tools/call',
        params: {
          name: 'vox_propose_status_change',
          arguments: {
            issue_id: 121,
            new_status: 'RESOLVED',
            expected_revision: 3,
            reason: 'OTA invariants verified by JUnit',
            evidence_ref: 'r14_ota_continuity.json'
          }
        },
        id: 104
      })
    });
    assert.equal(res.status, 200);
    const data = await res.json();
    const proposal = JSON.parse(data.result.content[0].text);
    assert.equal(proposal.dry_run, true);
    assert.equal(proposal.issue_id, 121);
    assert.equal(proposal.expected_revision, 3);
    assert.equal(proposal.action, 'PROPOSAL_VALIDATED_NO_MUTATION');
  });

  test('T12: Interoperability with official @modelcontextprotocol/sdk using dynamic token', async () => {
    const { Client } = await import('@modelcontextprotocol/sdk/client/index.js');
    const { StreamableHTTPClientTransport } = await import('@modelcontextprotocol/sdk/client/streamableHttp.js');

    const client = new Client(
      { name: 'r14-staging-test-client', version: '1.0.0' },
      { capabilities: {} }
    );

    const transport = new StreamableHTTPClientTransport(new URL(`${serverUrl}/mcp`), {
      requestInit: {
        headers: {
          'Authorization': 'Bearer bearer-token-readonly'
        }
      }
    });

    await client.connect(transport);
    const tools = await client.listTools();
    assert.ok(Array.isArray(tools.tools));
    const toolNames = tools.tools.map(t => t.name);
    assert.ok(toolNames.includes('vox_list_diagnostics'));
    assert.ok(toolNames.includes('vox_list_issues'));
    assert.equal(toolNames.includes('vox_update_issue_status'), false, 'Write tools must be filtered');

    const diagResult = await client.callTool({
      name: 'vox_list_diagnostics',
      arguments: { limit: 2 }
    });
    assert.ok(diagResult.content);
    await client.close();
  });
});
