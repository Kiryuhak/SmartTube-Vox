import assert from 'node:assert/strict';
import test from 'node:test';
import http from 'node:http';
import { createMcpHttpServer, sanitizePii } from '../src/mcp_http_server.mjs';

function requestRaw(port, path, options = {}) {
  return new Promise((resolve, reject) => {
    const data = options.body !== undefined
      ? (typeof options.body === 'string' ? options.body : JSON.stringify(options.body))
      : null;

    const headers = {
      ...(data !== null ? {
        'Content-Type': 'application/json',
        'Content-Length': Buffer.byteLength(data)
      } : {}),
      ...(options.headers || {})
    };

    const req = http.request({
      hostname: '127.0.0.1',
      port,
      path,
      method: options.method || (data !== null ? 'POST' : 'GET'),
      headers
    }, (res) => {
      let body = '';
      res.on('data', chunk => body += chunk);
      res.on('end', () => {
        let json = null;
        try {
          json = JSON.parse(body);
        } catch (_) {}
        resolve({
          statusCode: res.statusCode,
          headers: res.headers,
          body,
          json
        });
      });
    });

    req.on('error', reject);
    if (data !== null) {
      req.write(data);
    }
    req.end();
  });
}

test('R12 Track 1: Dynamic Protocol Version Negotiation (2026-07-28, 2025-03-26, 2024-11-05)', async (t) => {
  const server = createMcpHttpServer();
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const port = server.address().port;
  t.after(() => server.close());

  // 1. Default to 2026-07-28 when no header or param provided
  const resDefault = await requestRaw(port, '/mcp', {
    method: 'POST',
    body: { jsonrpc: '2.0', id: 1, method: 'initialize', params: {} }
  });
  assert.equal(resDefault.statusCode, 200);
  assert.equal(resDefault.headers['mcp-protocol-version'], '2026-07-28');
  assert.equal(resDefault.json.result.protocolVersion, '2026-07-28');

  // 2. Client requests 2026-07-28 explicitly via header
  const resModern = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'MCP-Protocol-Version': '2026-07-28' },
    body: { jsonrpc: '2.0', id: 2, method: 'initialize', params: { protocolVersion: '2026-07-28' } }
  });
  assert.equal(resModern.statusCode, 200);
  assert.equal(resModern.headers['mcp-protocol-version'], '2026-07-28');
  assert.equal(resModern.json.result.protocolVersion, '2026-07-28');

  // 3. Client requests 2025-03-26 (Streamable HTTP initial)
  const res2025 = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'MCP-Protocol-Version': '2025-03-26' },
    body: { jsonrpc: '2.0', id: 3, method: 'initialize', params: { protocolVersion: '2025-03-26' } }
  });
  assert.equal(res2025.statusCode, 200);
  assert.equal(res2025.headers['mcp-protocol-version'], '2025-03-26');
  assert.equal(res2025.json.result.protocolVersion, '2025-03-26');

  // 4. Backward-compatible fallback for 2024-11-05
  const res2024 = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'MCP-Protocol-Version': '2024-11-05' },
    body: { jsonrpc: '2.0', id: 4, method: 'initialize', params: { protocolVersion: '2024-11-05' } }
  });
  assert.equal(res2024.statusCode, 200);
  assert.equal(res2024.headers['mcp-protocol-version'], '2024-11-05');
  assert.equal(res2024.json.result.protocolVersion, '2024-11-05');

  // 5. Unknown/future version -> fallback to best supported 2026-07-28
  const resUnknown = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'MCP-Protocol-Version': '2030-01-01' },
    body: { jsonrpc: '2.0', id: 5, method: 'initialize', params: { protocolVersion: '2030-01-01' } }
  });
  assert.equal(resUnknown.statusCode, 200);
  assert.equal(resUnknown.headers['mcp-protocol-version'], '2026-07-28');
  assert.equal(resUnknown.json.result.protocolVersion, '2026-07-28');
});

test('R12 Track 1: Session Management (Mcp-Session-Id)', async (t) => {
  const server = createMcpHttpServer();
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const port = server.address().port;
  t.after(() => server.close());

  // Client passes session ID
  const customSessionId = 'chatgpt-session-test-uuid-9999';
  const res = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'Mcp-Session-Id': customSessionId },
    body: { jsonrpc: '2.0', id: 10, method: 'initialize', params: {} }
  });
  assert.equal(res.statusCode, 200);
  assert.equal(res.headers['mcp-session-id'], customSessionId);

  // Client omits session ID -> auto-generated returned
  const resAuto = await requestRaw(port, '/mcp', {
    method: 'POST',
    body: { jsonrpc: '2.0', id: 11, method: 'initialize', params: {} }
  });
  assert.equal(resAuto.statusCode, 200);
  assert.ok(resAuto.headers['mcp-session-id']);
  assert.ok(resAuto.headers['mcp-session-id'].startsWith('vox-mcp-session-'));
});

test('R12 Track 1: CORS Preflight & Streamable HTTP Endpoints', async (t) => {
  const server = createMcpHttpServer();
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const port = server.address().port;
  t.after(() => server.close());

  // 1. OPTIONS /mcp CORS preflight
  const resOptions = await requestRaw(port, '/mcp', { method: 'OPTIONS' });
  assert.equal(resOptions.statusCode, 204);
  assert.equal(resOptions.headers['access-control-allow-origin'], '*');
  assert.ok(resOptions.headers['access-control-allow-methods'].includes('POST'));
  assert.ok(resOptions.headers['access-control-allow-headers'].includes('MCP-Protocol-Version'));
  assert.ok(resOptions.headers['access-control-expose-headers'].includes('Mcp-Session-Id'));

  // 2. OAuth 2.1 Protected Resource Metadata
  const resOauth = await requestRaw(port, '/.well-known/oauth-protected-resource', { method: 'GET' });
  assert.equal(resOauth.statusCode, 200);
  assert.equal(resOauth.json.resource, 'https://vox-diagnostics.internal/mcp');
  assert.ok(Array.isArray(resOauth.json.scopes_supported));
  assert.ok(resOauth.json.scopes_supported.includes('diagnostics.read'));
  assert.ok(resOauth.json.scopes_supported.includes('issues.write'));

  // 3. GET /mcp Health / SSE Endpoint
  const resGetMcp = await requestRaw(port, '/mcp', { method: 'GET' });
  assert.equal(resGetMcp.statusCode, 200);
  assert.equal(resGetMcp.json.status, 'ok');
  assert.equal(resGetMcp.json.service, 'vox-diagnostics-mcp-server');
  assert.ok(Array.isArray(resGetMcp.json.protocolVersions));

  // 4. GET /mcp with SSE accept header
  const resSse = await requestRaw(port, '/mcp', {
    method: 'GET',
    headers: { 'Accept': 'text/event-stream' }
  });
  assert.equal(resSse.statusCode, 200);
  assert.ok(resSse.headers['content-type'].includes('text/event-stream'));
  assert.ok(resSse.body.includes('event: endpoint'));
});

test('R12 Track 1: Notifications (HTTP 204 No Content)', async (t) => {
  const server = createMcpHttpServer();
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const port = server.address().port;
  t.after(() => server.close());

  // 1. Notification without id
  const resNotif = await requestRaw(port, '/mcp', {
    method: 'POST',
    body: { jsonrpc: '2.0', method: 'notifications/initialized', params: {} }
  });
  assert.equal(resNotif.statusCode, 204);
  assert.equal(resNotif.body, '');

  // 2. Notification cancelled
  const resCancelled = await requestRaw(port, '/mcp', {
    method: 'POST',
    body: { jsonrpc: '2.0', method: 'notifications/cancelled', params: { requestId: 42 } }
  });
  assert.equal(resCancelled.statusCode, 204);
});

test('R12 Track 1 & 3: Comprehensive Auth, Scope & Error Code Negative Matrix', async (t) => {
  const server = createMcpHttpServer();
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const port = server.address().port;
  t.after(() => server.close());

  // 1. Missing token -> 401 (-32001)
  const resNoAuth = await requestRaw(port, '/mcp', {
    method: 'POST',
    body: { jsonrpc: '2.0', id: 101, method: 'tools/list', params: {} }
  });
  assert.equal(resNoAuth.statusCode, 401);
  assert.equal(resNoAuth.json.error.code, -32001);
  assert.ok(resNoAuth.headers['www-authenticate'].includes('Bearer'));

  // 2. Revoked token -> 401 (-32001)
  const resRevoked = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'Authorization': 'Bearer bearer-token-revoked' },
    body: { jsonrpc: '2.0', id: 102, method: 'tools/list', params: {} }
  });
  assert.equal(resRevoked.statusCode, 401);
  assert.equal(resRevoked.json.error.code, -32001);

  // 3. Expired token -> 401 (-32001)
  const resExpired = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'Authorization': 'Bearer bearer-token-expired' },
    body: { jsonrpc: '2.0', id: 103, method: 'tools/list', params: {} }
  });
  assert.equal(resExpired.statusCode, 401);
  assert.equal(resExpired.json.error.code, -32001);

  // 4. Wrong audience token -> 403 (-32003)
  const resWrongAud = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'Authorization': 'Bearer bearer-token-wrong-audience' },
    body: { jsonrpc: '2.0', id: 104, method: 'tools/list', params: {} }
  });
  assert.equal(resWrongAud.statusCode, 403);
  assert.equal(resWrongAud.json.error.code, -32003);

  // 5. Token without required scopes -> 403 (-32003)
  const resNoScopes = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'Authorization': 'Bearer bearer-token-no-scopes' },
    body: { jsonrpc: '2.0', id: 105, method: 'tools/call', params: { name: 'vox_list_diagnostics', arguments: {} } }
  });
  assert.equal(resNoScopes.statusCode, 403);
  assert.equal(resNoScopes.json.error.code, -32003);

  // 6. Read-only token calling write tool -> 403 (-32003)
  const resWriteForbidden = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'Authorization': 'Bearer bearer-token-readonly' },
    body: {
      jsonrpc: '2.0',
      id: 106,
      method: 'tools/call',
      params: {
        name: 'vox_update_issue_status',
        arguments: { id: 'ISSUE-121', target_status: 'RESOLVED', expected_revision: 3, reason: 'test' }
      }
    }
  });
  assert.equal(resWriteForbidden.statusCode, 403);
  assert.equal(resWriteForbidden.json.error.code, -32003);

  // 7. Write token without Owner Gate approval -> 403 (-32003, WRITE_GATE_BLOCKED)
  const resOwnerGateBlocked = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'Authorization': 'Bearer bearer-token-write-unapproved' },
    body: {
      jsonrpc: '2.0',
      id: 107,
      method: 'tools/call',
      params: {
        name: 'vox_update_issue_status',
        arguments: { id: 'ISSUE-121', target_status: 'RESOLVED', expected_revision: 3, reason: 'test' }
      }
    }
  });
  assert.equal(resOwnerGateBlocked.statusCode, 403);
  assert.equal(resOwnerGateBlocked.json.error.code, -32003);
  assert.ok(resOwnerGateBlocked.json.error.message.includes('WRITE_GATE_BLOCKED'));

  // 8. Cross-tenant issue access -> 403 (-32003)
  const resCrossTenant = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'Authorization': 'Bearer bearer-token-readonly' },
    body: { jsonrpc: '2.0', id: 108, method: 'tools/call', params: { name: 'vox_get_issue', arguments: { id: 'EXTERNAL-999' } } }
  });
  assert.equal(resCrossTenant.statusCode, 403);
  assert.equal(resCrossTenant.json.error.code, -32003);

  // 9. Nonexistent tool -> 404 (-32601)
  const resToolNotFound = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'Authorization': 'Bearer bearer-token-readonly' },
    body: { jsonrpc: '2.0', id: 109, method: 'tools/call', params: { name: 'vox_nonexistent_tool', arguments: {} } }
  });
  assert.equal(resToolNotFound.statusCode, 404);
  assert.equal(resToolNotFound.json.error.code, -32601);

  // 10. Nonexistent issue -> 404 (-32004)
  const resIssueNotFound = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'Authorization': 'Bearer bearer-token-readonly' },
    body: { jsonrpc: '2.0', id: 110, method: 'tools/call', params: { name: 'vox_get_issue', arguments: { id: 'ISSUE-99999' } } }
  });
  assert.equal(resIssueNotFound.statusCode, 404);
  assert.equal(resIssueNotFound.json.error.code, -32004);

  // 11. Stale CAS revision (with owner approved token) -> 409 (-32009)
  const resCasConflict = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'Authorization': 'Bearer bearer-token-owner-approved' },
    body: {
      jsonrpc: '2.0',
      id: 111,
      method: 'tools/call',
      params: {
        name: 'vox_update_issue_status',
        arguments: { id: 'ISSUE-121', target_status: 'RESOLVED', expected_revision: 999, reason: 'CAS test' }
      }
    }
  });
  assert.equal(resCasConflict.statusCode, 409);
  assert.equal(resCasConflict.json.error.code, -32009);

  // 12. Invalid State Transition -> 422 (-32022)
  const resInvalidTransition = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'Authorization': 'Bearer bearer-token-owner-approved' },
    body: {
      jsonrpc: '2.0',
      id: 112,
      method: 'tools/call',
      params: {
        name: 'vox_update_issue_status',
        arguments: { id: 'ISSUE-121', target_status: 'NEW', expected_revision: 3, reason: 'Invalid transition test' }
      }
    }
  });
  assert.equal(resInvalidTransition.statusCode, 422);
  assert.equal(resInvalidTransition.json.error.code, -32022);

  // 13. Parse error (invalid JSON) -> 400 (-32700)
  const resParseErr = await requestRaw(port, '/mcp', {
    method: 'POST',
    body: '{"invalid": json'
  });
  assert.equal(resParseErr.statusCode, 400);
  assert.equal(resParseErr.json.error.code, -32700);
});

test('R12 Track 3: Canonical Issue Disambiguation (#124 Account Retention, #125 Dashboard 2.0)', async (t) => {
  const server = createMcpHttpServer();
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const port = server.address().port;
  t.after(() => server.close());

  const resList = await requestRaw(port, '/mcp', {
    method: 'POST',
    headers: { 'Authorization': 'Bearer bearer-token-readonly' },
    body: { jsonrpc: '2.0', id: 201, method: 'tools/call', params: { name: 'vox_list_issues', arguments: {} } }
  });
  assert.equal(resList.statusCode, 200);
  const data = JSON.parse(resList.json.result.content[0].text);
  const issue124 = data.items.find(i => i.id === 'ISSUE-124');
  const issue125 = data.items.find(i => i.id === 'ISSUE-125');

  assert.ok(issue124, 'ISSUE-124 must exist');
  assert.equal(issue124.title, 'Account Retention & Settings Persistence across OTA');
  assert.equal(issue124.priority, 'P0');
  assert.equal(issue124.status, 'BLOCKED_OWNER_GATE');

  assert.ok(issue125, 'ISSUE-125 must exist');
  assert.equal(issue125.title, 'Dashboard 2.0 Responsive & ChatGPT MCP Transport');
  assert.equal(issue125.priority, 'P1');
  assert.equal(issue125.status, 'FIXED_PENDING_VERIFICATION');
});

test('R12 Track 3: Deep Recursive PII Redaction', () => {
  const dirtyPayload = {
    authHeader: "Bearer sk-proj-1234567890abcdef1234567890abcdef",
    meta: {
      url: "https://example.internal/api?token=secret123&user=admin",
      nested: [
        {
          log: "Connection from 192.168.1.100 with device_id: dev-android-998877",
          cookie: "sessionid=xyz987; Secure",
          mac: "00:1A:2B:3C:4D:5E"
        }
      ]
    }
  };

  const clean = sanitizePii(dirtyPayload);
  assert.equal(clean.authHeader, "[REDACTED_SECURITY_FIELD]");
  assert.ok(!clean.meta.url.includes("secret123"));
  assert.ok(clean.meta.url.includes("[REDACTED]"));
  assert.ok(clean.meta.nested[0].log.includes("192.168.x.x"));
  assert.ok(clean.meta.nested[0].log.includes("[REDACTED_DEVICE_ID]"));
  assert.equal(clean.meta.nested[0].cookie, "[REDACTED_SECURITY_FIELD]");
  assert.ok(clean.meta.nested[0].mac.includes("[REDACTED_MAC]"));
});
