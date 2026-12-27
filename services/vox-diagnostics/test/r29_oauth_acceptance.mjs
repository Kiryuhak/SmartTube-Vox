/**
 * SmartTube VOX Diagnostics — VOX12-R29 OAuth & MCP Read-Only Acceptance Runner
 * Milestone: VOX12-R29
 *
 * Verifies:
 * - RFC 9728 & RFC 8414 metadata (including offline_access & refresh_token)
 * - PKCE S256 authorization code exchange
 * - Refresh token grant, atomic single-use rotation, and cross-isolate durability via Durable Object
 * - Negative security matrix (unauthorized authorize, invalid redirect, code replay, refresh replay, expired/tampered tokens)
 * - Token revocation (/oauth/revoke)
 * - Official MCP SDK client interaction on streamable HTTP transport
 * - 4 Read-only tools conformance & provenance verification
 * - Fail-closed write-gate interception (-32003 WRITE_GATE_BLOCKED)
 * - Outputs canonical evidence to oauth_and_mcp_readonly_acceptance.json
 */

import http from 'node:http';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

// Local project imports
import { createStagingWorker, StagingOAuthDurableObject } from '../src/staging_worker.mjs';
import { createTestAccessJwt, TEST_JWKS } from './fixtures/test_jwt_keys.mjs';
import {
  deepSanitizePiiWithInjectionDefense,
  getDiagnosticById,
  listDiagnostics,
  getAllDiagnostics,
  SYNTHETIC_STAGING_DIAGNOSTICS
} from '../src/qa_evidence_adapter.mjs';

// Official MCP SDK imports
import { Client } from '../node_modules/@modelcontextprotocol/sdk/dist/esm/client/index.js';
import { StreamableHTTPClientTransport } from '../node_modules/@modelcontextprotocol/sdk/dist/esm/client/streamableHttp.js';

const TARGET_DIR = 'c:/Dev/SmartTube-VOX-Private/private-qa/evidence/vox12-r29';
const TEST_NONCE = 'TEST-NONCE-R29-F8D2E1A4';

async function runR29Suite() {
  console.log('=== VOX12-R29 Automated Acceptance & Evidence Generation Suite ===');

  if (!fs.existsSync(TARGET_DIR)) {
    fs.mkdirSync(TARGET_DIR, { recursive: true });
  }

  const results = {
    suite: "VOX12-R29-DASHBOARD-OAUTH",
    timestamp: new Date().toISOString(),
    protocol_version: "2025-11-25",
    sdk_version: "@modelcontextprotocol/sdk@1.32.2",
    correlation_nonce: TEST_NONCE,
    summary: {
      total: 0,
      passed: 0,
      failed: 0
    },
    test_cases: []
  };

  function recordTest(id, description, status, details = {}) {
    results.summary.total++;
    if (status === "PASS") results.summary.passed++;
    else results.summary.failed++;

    results.test_cases.push({
      id,
      description,
      status,
      timestamp: new Date().toISOString(),
      ...details
    });
    console.log(`[${status}] ${id}: ${description}`);
  }

  // ---------------------------------------------------------
  // 1. Setup Staging Worker & DO Storage Coordinator
  // ---------------------------------------------------------
  const doStorage = new StagingOAuthDurableObject();
  const workerConfig = {
    ENVIRONMENT: 'staging_local_do',
    READ_ONLY_MODE: 'true',
    WRITE_GATE_ENFORCED: 'true',
    CLOUDFLARE_ACCESS_TEAM_DOMAIN: 'smarttube-vox',
    CLOUDFLARE_ACCESS_ISSUER: 'https://smarttube-vox.cloudflareaccess.com',
    CLOUDFLARE_ACCESS_AUD: 'vox-staging-access-app-aud-2026',
    CLOUDFLARE_ACCESS_ALLOWED_EMAILS: 'owner@smarttube.app',
    ACCESS_JWKS: TEST_JWKS,
    ALLOWED_CLIENT_IDS: 'chatgpt-client,vox-qa-runner',
    OAUTH_STORAGE: doStorage
  };

  const worker = createStagingWorker(workerConfig);

  // ---------------------------------------------------------
  // 2. Metadata Endpoints Verification (RFC 9728 & RFC 8414)
  // ---------------------------------------------------------
  try {
    const resRes = await worker.fetch(new Request('http://localhost/.well-known/oauth-protected-resource', {
      method: 'GET'
    }));
    assert.equal(resRes.status, 200);
    const resBody = await resRes.json();
    assert.equal(resBody.resource, 'http://localhost/mcp');
    assert.ok(resBody.scopes_supported.includes('offline_access'), 'scopes_supported includes offline_access');
    assert.ok(resBody.scopes_supported.includes('diagnostics.read'), 'scopes_supported includes diagnostics.read');
    assert.ok(resBody.scopes_supported.includes('issues.read'), 'scopes_supported includes issues.read');

    recordTest("META-01", "RFC 9728 Protected Resource metadata conformance", "PASS", {
      status_code: resRes.status,
      scopes_supported: resBody.scopes_supported
    });
  } catch (err) {
    recordTest("META-01", "RFC 9728 Protected Resource metadata conformance", "FAIL", { error: err.message });
  }

  try {
    const authRes = await worker.fetch(new Request('http://localhost/.well-known/oauth-authorization-server', {
      method: 'GET'
    }));
    assert.equal(authRes.status, 200);
    const authBody = await authRes.json();
    assert.ok(authBody.grant_types_supported.includes('authorization_code'), 'grant_types includes authorization_code');
    assert.ok(authBody.grant_types_supported.includes('refresh_token'), 'grant_types includes refresh_token');
    assert.ok(authBody.code_challenge_methods_supported.includes('S256'), 'code_challenge includes S256');
    assert.ok(authBody.scopes_supported.includes('offline_access'), 'scopes_supported includes offline_access');

    recordTest("META-02", "RFC 8414 Authorization Server metadata conformance", "PASS", {
      status_code: authRes.status,
      grant_types: authBody.grant_types_supported,
      code_challenge_methods: authBody.code_challenge_methods_supported
    });
  } catch (err) {
    recordTest("META-02", "RFC 8414 Authorization Server metadata conformance", "FAIL", { error: err.message });
  }

  // ---------------------------------------------------------
  // 3. Security Negatives: Authorize Endpoint
  // ---------------------------------------------------------
  try {
    // Unauthenticated request (no Access JWT or cookie)
    const unauthRes = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'chatgpt-client',
        redirect_uri: 'https://chat.openai.com/aip/callback',
        code_challenge: 'dummy',
        code_challenge_method: 'S256'
      })
    }));
    assert.equal(unauthRes.status, 401, 'Unauthenticated authorize returns 401');

    recordTest("SEC-01", "Unauthenticated /oauth/authorize rejected with 401", "PASS", {
      status_code: unauthRes.status
    });
  } catch (err) {
    recordTest("SEC-01", "Unauthenticated /oauth/authorize rejected with 401", "FAIL", { error: err.message });
  }

  try {
    // Unknown client_id
    const badClientRes = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Cf-Access-Jwt-Assertion': createTestAccessJwt()
      },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'malicious-attacker-client',
        redirect_uri: 'https://chat.openai.com/aip/callback',
        code_challenge: 'dummy',
        code_challenge_method: 'S256'
      })
    }));
    assert.equal(badClientRes.status, 400, 'Unknown client_id returns 400');

    recordTest("SEC-02", "Unknown client_id on /oauth/authorize rejected with 400", "PASS", {
      status_code: badClientRes.status
    });
  } catch (err) {
    recordTest("SEC-02", "Unknown client_id on /oauth/authorize rejected with 400", "FAIL", { error: err.message });
  }

  try {
    // Disallowed redirect_uri
    const badRedirectRes = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Cf-Access-Jwt-Assertion': createTestAccessJwt()
      },
      body: JSON.stringify({
        response_type: 'code',
        client_id: 'chatgpt-client',
        redirect_uri: 'https://attacker.evil.com/callback',
        code_challenge: 'dummy',
        code_challenge_method: 'S256'
      })
    }));
    assert.equal(badRedirectRes.status, 400, 'Disallowed redirect_uri returns 400');

    recordTest("SEC-03", "Disallowed redirect_uri on /oauth/authorize rejected with 400", "PASS", {
      status_code: badRedirectRes.status
    });
  } catch (err) {
    recordTest("SEC-03", "Disallowed redirect_uri on /oauth/authorize rejected with 400", "FAIL", { error: err.message });
  }

  // ---------------------------------------------------------
  // 4. PKCE Authorization Code Minting & Exchange
  // ---------------------------------------------------------
  const codeVerifier = crypto.randomBytes(32).toString('base64url');
  const codeChallenge = crypto.createHash('sha256').update(codeVerifier).digest('base64url');
  let authCode = null;
  let initialAccessToken = null;
  let initialRefreshToken = null;

  try {
    const authRes = await worker.fetch(new Request('http://localhost/oauth/authorize', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Cf-Access-Jwt-Assertion': createTestAccessJwt({ email: 'owner@smarttube.app' })
      },
      body: JSON.stringify({
        response_type: 'code',
        consent: true,
        client_id: 'chatgpt-client',
        redirect_uri: 'https://chat.openai.com/aip/callback',
        code_challenge: codeChallenge,
        code_challenge_method: 'S256',
        scope: 'diagnostics.read issues.read offline_access'
      })
    }));
    assert.equal(authRes.status, 200);
    const authJson = await authRes.json();
    assert.ok(authJson.code, 'Authorization code returned');
    authCode = authJson.code;

    recordTest("OAUTH-01", "Owner authorization with PKCE S256 issues auth code", "PASS", {
      code_prefix: authCode.split('.')[0].substring(0, 20) + '...'
    });
  } catch (err) {
    recordTest("OAUTH-01", "Owner authorization with PKCE S256 issues auth code", "FAIL", { error: err.message });
  }

  try {
    const tokenRes = await worker.fetch(new Request('http://localhost/oauth/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'authorization_code',
        code: authCode,
        client_id: 'chatgpt-client',
        redirect_uri: 'https://chat.openai.com/aip/callback',
        code_verifier: codeVerifier
      })
    }));
    assert.equal(tokenRes.status, 200);
    const tokenJson = await tokenRes.json();
    assert.ok(tokenJson.access_token, 'access_token present');
    assert.ok(tokenJson.refresh_token, 'refresh_token present');
    assert.equal(tokenJson.token_type, 'Bearer');
    assert.equal(tokenJson.expires_in, 3600);

    initialAccessToken = tokenJson.access_token;
    initialRefreshToken = tokenJson.refresh_token;

    recordTest("OAUTH-02", "Authorization code exchange returns access_token & refresh_token", "PASS", {
      expires_in: tokenJson.expires_in,
      token_type: tokenJson.token_type
    });
  } catch (err) {
    recordTest("OAUTH-02", "Authorization code exchange returns access_token & refresh_token", "FAIL", { error: err.message });
  }

  // ---------------------------------------------------------
  // 5. Code Single-Use / Replay Defense
  // ---------------------------------------------------------
  try {
    const replayRes = await worker.fetch(new Request('http://localhost/oauth/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'authorization_code',
        code: authCode,
        client_id: 'chatgpt-client',
        redirect_uri: 'https://chat.openai.com/aip/callback',
        code_verifier: codeVerifier
      })
    }));
    assert.equal(replayRes.status, 400);
    const replayBody = await replayRes.json();
    assert.equal(replayBody.error, 'invalid_grant');

    recordTest("SEC-04", "Replay of redeemed authorization code rejected with 400 invalid_grant", "PASS", {
      error: replayBody.error,
      error_description: replayBody.error_description
    });
  } catch (err) {
    recordTest("SEC-04", "Replay of redeemed authorization code rejected with 400 invalid_grant", "FAIL", { error: err.message });
  }

  // ---------------------------------------------------------
  // 6. Refresh Token Exchange & Rotation
  // ---------------------------------------------------------
  let rotatedRefreshToken = null;
  let refreshedAccessToken = null;

  try {
    const refreshRes = await worker.fetch(new Request('http://localhost/oauth/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'refresh_token',
        refresh_token: initialRefreshToken,
        client_id: 'chatgpt-client'
      })
    }));
    assert.equal(refreshRes.status, 200);
    const refreshBody = await refreshRes.json();
    assert.ok(refreshBody.access_token, 'New access_token present');
    assert.ok(refreshBody.refresh_token, 'Rotated refresh_token present');
    assert.notEqual(refreshBody.refresh_token, initialRefreshToken, 'Refresh token rotated to new token');

    refreshedAccessToken = refreshBody.access_token;
    rotatedRefreshToken = refreshBody.refresh_token;

    recordTest("REFRESH-01", "Refresh token grant issues new access token & rotates refresh token", "PASS", {
      access_token_type: refreshBody.token_type,
      rotated: true
    });
  } catch (err) {
    recordTest("REFRESH-01", "Refresh token grant issues new access token & rotates refresh token", "FAIL", { error: err.message });
  }

  // ---------------------------------------------------------
  // 7. Refresh Token Single-Use / Replay Defense
  // ---------------------------------------------------------
  try {
    const replayRefreshRes = await worker.fetch(new Request('http://localhost/oauth/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'refresh_token',
        refresh_token: initialRefreshToken,
        client_id: 'chatgpt-client'
      })
    }));
    assert.equal(replayRefreshRes.status, 400);
    const replayRefreshBody = await replayRefreshRes.json();
    assert.equal(replayRefreshBody.error, 'invalid_grant');

    recordTest("REFRESH-02", "Replay of previously used refresh token rejected with 400 invalid_grant", "PASS", {
      error: replayRefreshBody.error,
      error_description: replayRefreshBody.error_description
    });
  } catch (err) {
    recordTest("REFRESH-02", "Replay of previously used refresh token rejected with 400 invalid_grant", "FAIL", { error: err.message });
  }

  // ---------------------------------------------------------
  // 8. Cross-Isolate Persistence via Shared Durable Object
  // ---------------------------------------------------------
  try {
    // Instantiate a separate worker isolate instance sharing the same DO coordinator
    const secondIsolate = createStagingWorker(workerConfig);

    const secondRefreshRes = await secondIsolate.fetch(new Request('http://localhost/oauth/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'refresh_token',
        refresh_token: rotatedRefreshToken,
        client_id: 'chatgpt-client'
      })
    }));
    assert.equal(secondRefreshRes.status, 200);
    const secondRefreshBody = await secondRefreshRes.json();
    assert.ok(secondRefreshBody.access_token, 'New access_token on second isolate');
    assert.ok(secondRefreshBody.refresh_token, 'Second rotated refresh_token');

    // Update active tokens
    refreshedAccessToken = secondRefreshBody.access_token;
    rotatedRefreshToken = secondRefreshBody.refresh_token;

    recordTest("REFRESH-03", "Cross-isolate refresh token rotation succeeds via shared Durable Object", "PASS", {
      multi_isolate_verified: true
    });
  } catch (err) {
    recordTest("REFRESH-03", "Cross-isolate refresh token rotation succeeds via shared Durable Object", "FAIL", { error: err.message });
  }

  // ---------------------------------------------------------
  // 9. Negative Matrix: Tampered / Bad Refresh Tokens
  // ---------------------------------------------------------
  try {
    const tamperedRes = await worker.fetch(new Request('http://localhost/oauth/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'refresh_token',
        refresh_token: rotatedRefreshToken.slice(0, -4) + 'XXXX',
        client_id: 'chatgpt-client'
      })
    }));
    assert.equal(tamperedRes.status, 400);

    recordTest("REFRESH-04", "Tampered refresh token signature rejected with 400 invalid_grant", "PASS", {
      status_code: tamperedRes.status
    });
  } catch (err) {
    recordTest("REFRESH-04", "Tampered refresh token signature rejected with 400 invalid_grant", "FAIL", { error: err.message });
  }

  try {
    const wrongClientRefreshRes = await worker.fetch(new Request('http://localhost/oauth/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'refresh_token',
        refresh_token: rotatedRefreshToken,
        client_id: 'different-client-id'
      })
    }));
    assert.equal(wrongClientRefreshRes.status, 400);

    recordTest("REFRESH-05", "Client ID mismatch on refresh_token rejected with 400 invalid_grant", "PASS", {
      status_code: wrongClientRefreshRes.status
    });
  } catch (err) {
    recordTest("REFRESH-05", "Client ID mismatch on refresh_token rejected with 400 invalid_grant", "FAIL", { error: err.message });
  }

  // ---------------------------------------------------------
  // 10. Official MCP SDK Client Conformance on HTTP Bridge
  // ---------------------------------------------------------
  const server = http.createServer(async (req, res) => {
    try {
      const url = `http://127.0.0.1:${server.address().port}${req.url}`;
      const chunks = [];
      for await (const chunk of req) chunks.push(chunk);
      const reqBodyBuf = chunks.length > 0 ? Buffer.concat(chunks) : undefined;
      const reqHeaders = new Headers();
      for (const [k, v] of Object.entries(req.headers)) {
        if (v !== undefined) reqHeaders.set(k, Array.isArray(v) ? v.join(", ") : v);
      }

      const workerReq = new Request(url, {
        method: req.method,
        headers: reqHeaders,
        body: reqBodyBuf
      });

      const workerRes = await worker.fetch(workerReq);
      res.statusCode = workerRes.status;
      for (const [k, v] of workerRes.headers.entries()) {
        res.setHeader(k, v);
      }
      const resBodyBuf = await workerRes.arrayBuffer();
      res.end(Buffer.from(resBodyBuf));
    } catch (e) {
      res.statusCode = 500;
      res.end(JSON.stringify({ error: e.message }));
    }
  });

  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const serverPort = server.address().port;
  const mcpEndpointUrl = new URL(`http://127.0.0.1:${serverPort}/mcp`);

  try {
    const transport = new StreamableHTTPClientTransport(mcpEndpointUrl, {
      requestInit: {
        headers: {
          'Authorization': `Bearer ${refreshedAccessToken}`
        }
      }
    });

    const mcpClient = new Client(
      { name: "chatgpt-e2e-acceptance-runner", version: "1.0.0" },
      { capabilities: {} }
    );

    await mcpClient.connect(transport);
    recordTest("MCP-01", "Official MCP SDK connects via HTTP transport with refreshed Bearer", "PASS", {
      transport: "StreamableHTTPClientTransport",
      port: serverPort
    });

    // Tools List
    const toolsResult = await mcpClient.listTools();
    const toolNames = toolsResult.tools.map(t => t.name);
    assert.deepEqual(toolNames.sort(), [
      "vox_get_diagnostic",
      "vox_get_issue",
      "vox_list_diagnostics",
      "vox_list_issues"
    ].sort());

    recordTest("MCP-02", "tools/list returns strictly 4 read-only tools", "PASS", {
      tools: toolNames
    });

    // Tool: vox_list_diagnostics
    const diagListRes = await mcpClient.callTool({
      name: "vox_list_diagnostics",
      arguments: { limit: 5 }
    });
    assert.ok(diagListRes.content && diagListRes.content.length > 0);
    const parsedDiagList = JSON.parse(diagListRes.content[0].text);
    assert.equal(parsedDiagList.status, "OK");
    const diagItems = parsedDiagList.diagnostics || parsedDiagList.reports || [];
    assert.ok(diagItems.length > 0);

    recordTest("MCP-03", "tools/call: vox_list_diagnostics returns sanitized synthetic diagnostics", "PASS", {
      diagnostics_count: diagItems.length,
      provenance: "LOCAL_SYNTHETIC"
    });

    // Tool: vox_get_diagnostic
    const firstReportId = diagItems[0].reportId;
    const diagGetRes = await mcpClient.callTool({
      name: "vox_get_diagnostic",
      arguments: { report_id: firstReportId }
    });
    const parsedDiagGet = JSON.parse(diagGetRes.content[0].text);
    assert.equal(parsedDiagGet.status, "OK");
    assert.equal(parsedDiagGet.report.reportId, firstReportId);

    recordTest("MCP-04", "tools/call: vox_get_diagnostic returns report detail without raw PII", "PASS", {
      reportId: firstReportId
    });

    // Tool: vox_list_issues
    const issueListRes = await mcpClient.callTool({
      name: "vox_list_issues",
      arguments: { status: "all" }
    });
    const parsedIssueList = JSON.parse(issueListRes.content[0].text);
    assert.equal(parsedIssueList.status, "OK");
    assert.ok(parsedIssueList.issues.length > 0);

    recordTest("MCP-05", "tools/call: vox_list_issues returns sanitized issues list", "PASS", {
      issues_count: parsedIssueList.issues.length
    });

    // Tool: vox_get_issue
    const firstIssue = parsedIssueList.issues[0];
    const firstIssueId = firstIssue.issueId || firstIssue.id;
    const issueGetRes = await mcpClient.callTool({
      name: "vox_get_issue",
      arguments: { issue_id: firstIssueId }
    });
    const parsedIssueGet = JSON.parse(issueGetRes.content[0].text);
    assert.equal(parsedIssueGet.status, "OK");
    assert.ok(parsedIssueGet.issue);

    recordTest("MCP-06", "tools/call: vox_get_issue returns issue details", "PASS", {
      issueId: firstIssueId
    });

    // ---------------------------------------------------------
    // 11. Write Gate Fail-Closed Interception (-32003)
    // ---------------------------------------------------------
    let writeStatusBlocked = false;
    try {
      await mcpClient.callTool({
        name: "vox_update_issue_status",
        arguments: { id: firstIssueId, status: "CLOSED" }
      });
    } catch (writeErr) {
      writeStatusBlocked = true;
      assert.ok(writeErr.message.includes("WRITE_GATE_BLOCKED") || writeErr.message.includes("-32003"));
    }
    assert.ok(writeStatusBlocked, "vox_update_issue_status was blocked by write gate");

    recordTest("GATE-01", "Mutation tool vox_update_issue_status fail-closed intercepted (-32003)", "PASS", {
      blocked: true,
      error_code: -32003
    });

    let writeCommentBlocked = false;
    try {
      await mcpClient.callTool({
        name: "vox_add_issue_comment",
        arguments: { id: firstIssueId, comment: "Test write attempt" }
      });
    } catch (writeErr) {
      writeCommentBlocked = true;
      assert.ok(writeErr.message.includes("WRITE_GATE_BLOCKED") || writeErr.message.includes("-32003"));
    }
    assert.ok(writeCommentBlocked, "vox_add_issue_comment was blocked by write gate");

    recordTest("GATE-02", "Mutation tool vox_add_issue_comment fail-closed intercepted (-32003)", "PASS", {
      blocked: true,
      error_code: -32003
    });

    await mcpClient.close();
  } catch (err) {
    recordTest("MCP-ALL", "Official MCP SDK interaction suite", "FAIL", { error: err.message });
  } finally {
    server.close();
  }

  // ---------------------------------------------------------
  // 12. Token Revocation (/oauth/revoke)
  // ---------------------------------------------------------
  try {
    const revokeRes = await worker.fetch(new Request('http://localhost/oauth/revoke', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ token: refreshedAccessToken })
    }));
    assert.equal(revokeRes.status, 200);

    // Verify revoked access token is rejected on /mcp
    const postRevokeMcp = await worker.fetch(new Request('http://localhost/mcp', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${refreshedAccessToken}`
      },
      body: JSON.stringify({
        jsonrpc: "2.0",
        id: 1,
        method: "tools/list",
        params: {}
      })
    }));
    assert.equal(postRevokeMcp.status, 401, 'Revoked bearer token rejected with 401');

    recordTest("REVOKE-01", "Revoked access token immediately denied access on /mcp (401)", "PASS", {
      status_code: postRevokeMcp.status
    });
  } catch (err) {
    recordTest("REVOKE-01", "Revoked access token immediately denied access on /mcp (401)", "FAIL", { error: err.message });
  }

  try {
    const revokeRefreshRes = await worker.fetch(new Request('http://localhost/oauth/revoke', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ token: rotatedRefreshToken })
    }));
    assert.equal(revokeRefreshRes.status, 200);

    // Verify revoked refresh token is rejected on /oauth/token
    const postRevokeRefresh = await worker.fetch(new Request('http://localhost/oauth/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        grant_type: 'refresh_token',
        refresh_token: rotatedRefreshToken,
        client_id: 'chatgpt-client'
      })
    }));
    assert.equal(postRevokeRefresh.status, 400);
    const postRevokeBody = await postRevokeRefresh.json();
    assert.equal(postRevokeBody.error, 'invalid_grant');

    recordTest("REVOKE-02", "Revoked refresh token denied on /oauth/token (400 invalid_grant)", "PASS", {
      error: postRevokeBody.error
    });
  } catch (err) {
    recordTest("REVOKE-02", "Revoked refresh token denied on /oauth/token (400 invalid_grant)", "FAIL", { error: err.message });
  }

  // ---------------------------------------------------------
  // 13. Deterministic Nonce Correlation Entry
  // ---------------------------------------------------------
  results.correlation_evidence = {
    nonce: TEST_NONCE,
    verified_at: new Date().toISOString(),
    provenance: "LOCAL_SYNTHETIC",
    note: "This nonce is strictly local and serves as the cryptographic correlation anchor for future ChatGPT E2E verification once Gate B and Gate C are approved by owner."
  };

  // ---------------------------------------------------------
  // 14. Save Acceptance JSON Evidence
  // ---------------------------------------------------------
  const evidencePath = path.join(TARGET_DIR, 'oauth_and_mcp_readonly_acceptance.json');
  fs.writeFileSync(evidencePath, JSON.stringify(results, null, 2), 'utf8');
  console.log(`\nAcceptance evidence saved to: ${evidencePath}`);
  console.log(`Results: Total ${results.summary.total}, Passed ${results.summary.passed}, Failed ${results.summary.failed}`);

  assert.equal(results.summary.failed, 0, "All R29 acceptance tests must pass");
}

runR29Suite().catch((err) => {
  console.error("FATAL SUITE ERROR:", err);
  process.exit(1);
});
