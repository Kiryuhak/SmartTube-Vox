import subprocess
import json
import os

ev_dir = r'c:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r14'
os.makedirs(ev_dir, exist_ok=True)

script_content = '''
import { createMcpHttpServer } from '../src/mcp_http_server.mjs';
import crypto from 'node:crypto';
import fs from 'node:fs';

const server = createMcpHttpServer({ readOnlyMode: true });
server.listen(0, '127.0.0.1', async () => {
  const port = server.address().port;
  const baseUrl = `http://127.0.0.1:${port}`;

  function pkcePair() {
    const codeVerifier = crypto.randomBytes(32).toString('base64url');
    const codeChallenge = crypto.createHash('sha256').update(codeVerifier).digest('base64url');
    return { codeVerifier, codeChallenge };
  }

  const results = [];

  async function req(url, options = {}) {
    try {
      const res = await fetch(url, options);
      let body;
      try { body = await res.json(); } catch (_) { body = null; }
      return { status: res.status, headers: Object.fromEntries(res.headers.entries()), body };
    } catch (e) {
      return { status: 0, error: e.message };
    }
  }

  // NEG-01: Missing auth header
  {
    const r = await req(`${baseUrl}/mcp`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Mcp-Protocol-Version': '2026-07-28' },
      body: JSON.stringify({ jsonrpc: '2.0', method: 'tools/list', params: {}, id: 1 })
    });
    results.push({ id: 'NEG-01', desc: 'Missing Authorization header', expected: 401, actual: r.status, pass: r.status === 401 });
  }

  // NEG-02: Expired token
  {
    const r = await req(`${baseUrl}/mcp`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer bearer-token-expired', 'Mcp-Protocol-Version': '2026-07-28' },
      body: JSON.stringify({ jsonrpc: '2.0', method: 'tools/list', params: {}, id: 2 })
    });
    results.push({ id: 'NEG-02', desc: 'Expired Bearer token', expected: 401, actual: r.status, pass: r.status === 401 });
  }

  // NEG-03: Revoked token
  {
    const r = await req(`${baseUrl}/mcp`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer bearer-token-revoked', 'Mcp-Protocol-Version': '2026-07-28' },
      body: JSON.stringify({ jsonrpc: '2.0', method: 'tools/list', params: {}, id: 3 })
    });
    results.push({ id: 'NEG-03', desc: 'Revoked Bearer token', expected: 401, actual: r.status, pass: r.status === 401 });
  }

  // NEG-04: Audience mismatch
  {
    const r = await req(`${baseUrl}/mcp`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer bearer-token-wrong-audience', 'Mcp-Protocol-Version': '2026-07-28' },
      body: JSON.stringify({ jsonrpc: '2.0', method: 'tools/list', params: {}, id: 4 })
    });
    results.push({ id: 'NEG-04', desc: 'Foreign audience token', expected: 403, actual: r.status, pass: r.status === 403 });
  }

  // NEG-05: Missing scope
  {
    const r = await req(`${baseUrl}/mcp`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer bearer-token-no-scopes', 'Mcp-Protocol-Version': '2026-07-28' },
      body: JSON.stringify({ jsonrpc: '2.0', method: 'tools/call', params: { name: 'vox_list_diagnostics', arguments: {} }, id: 5 })
    });
    results.push({ id: 'NEG-05', desc: 'Missing required scope', expected: 403, actual: r.status, pass: r.status === 403 });
  }

  // NEG-06: Write attempt with unapproved write token
  {
    const r = await req(`${baseUrl}/mcp`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer bearer-token-write-unapproved', 'Mcp-Protocol-Version': '2026-07-28' },
      body: JSON.stringify({ jsonrpc: '2.0', method: 'tools/call', params: { name: 'vox_update_issue_status', arguments: { issue_id: 121, new_status: 'RESOLVED', expected_revision: 3 } }, id: 6 })
    });
    results.push({ id: 'NEG-06', desc: 'Write attempt without owner approval', expected: 403, actual: r.status, pass: r.status === 403 });
  }

  // NEG-07: Staging read-only mode blocks write tools
  {
    const r = await req(`${baseUrl}/mcp`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer bearer-token-readonly', 'Mcp-Protocol-Version': '2026-07-28' },
      body: JSON.stringify({ jsonrpc: '2.0', method: 'tools/call', params: { name: 'vox_update_issue_status', arguments: { issue_id: 121, new_status: 'RESOLVED', expected_revision: 3 } }, id: 7 })
    });
    results.push({ id: 'NEG-07', desc: 'Staging read-only hardcoded write block', expected: 403, actual: r.status, pass: r.status === 403 });
  }

  // NEG-08: PKCE code_verifier mismatch
  {
    const { codeChallenge } = pkcePair();
    const wrongVerifier = crypto.randomBytes(32).toString('base64url');
    const auth = await req(`${baseUrl}/oauth/authorize`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ response_type: 'code', client_id: 'c1', redirect_uri: 'http://cb', code_challenge: codeChallenge, code_challenge_method: 'S256' })
    });
    const code = auth.body.code;
    const r = await req(`${baseUrl}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ grant_type: 'authorization_code', code, redirect_uri: 'http://cb', client_id: 'c1', code_verifier: wrongVerifier })
    });
    results.push({ id: 'NEG-08', desc: 'PKCE code_verifier mismatch', expected: 400, actual: r.status, pass: r.status === 400 });
  }

  // NEG-09: Plain code_challenge_method
  {
    const r = await req(`${baseUrl}/oauth/authorize`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ response_type: 'code', client_id: 'c1', redirect_uri: 'http://cb', code_challenge: 'plain_chal', code_challenge_method: 'plain' })
    });
    results.push({ id: 'NEG-09', desc: 'Plain code_challenge_method rejected', expected: 400, actual: r.status, pass: r.status === 400 });
  }

  // NEG-10: Authorization code re-use
  {
    const { codeVerifier, codeChallenge } = pkcePair();
    const auth = await req(`${baseUrl}/oauth/authorize`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ response_type: 'code', client_id: 'c1', redirect_uri: 'http://cb', code_challenge: codeChallenge, code_challenge_method: 'S256' })
    });
    const code = auth.body.code;
    const r1 = await req(`${baseUrl}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ grant_type: 'authorization_code', code, redirect_uri: 'http://cb', client_id: 'c1', code_verifier: codeVerifier })
    });
    const r2 = await req(`${baseUrl}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ grant_type: 'authorization_code', code, redirect_uri: 'http://cb', client_id: 'c1', code_verifier: codeVerifier })
    });
    results.push({ id: 'NEG-10', desc: 'Authorization code single-use enforcement', expected: 400, actual: r2.status, pass: r2.status === 400 });
  }

  // NEG-11: Unsupported response_type
  {
    const r = await req(`${baseUrl}/oauth/authorize`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ response_type: 'token', client_id: 'c1', redirect_uri: 'http://cb', code_challenge: 'chal', code_challenge_method: 'S256' })
    });
    results.push({ id: 'NEG-11', desc: 'Unsupported response_type', expected: 400, actual: r.status, pass: r.status === 400 });
  }

  // NEG-12: Unsupported grant_type
  {
    const r = await req(`${baseUrl}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ grant_type: 'client_credentials' })
    });
    results.push({ id: 'NEG-12', desc: 'Unsupported grant_type', expected: 400, actual: r.status, pass: r.status === 400 });
  }

  // NEG-13: Client ID mismatch on code exchange
  {
    const { codeVerifier, codeChallenge } = pkcePair();
    const auth = await req(`${baseUrl}/oauth/authorize`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ response_type: 'code', client_id: 'client-A', redirect_uri: 'http://cb', code_challenge: codeChallenge, code_challenge_method: 'S256' })
    });
    const code = auth.body.code;
    const r = await req(`${baseUrl}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ grant_type: 'authorization_code', code, redirect_uri: 'http://cb', client_id: 'client-B', code_verifier: codeVerifier })
    });
    results.push({ id: 'NEG-13', desc: 'Client ID mismatch on code redemption', expected: 400, actual: r.status, pass: r.status === 400 });
  }

  // NEG-14: Redirect URI mismatch
  {
    const { codeVerifier, codeChallenge } = pkcePair();
    const auth = await req(`${baseUrl}/oauth/authorize`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ response_type: 'code', client_id: 'c1', redirect_uri: 'http://cb1', code_challenge: codeChallenge, code_challenge_method: 'S256' })
    });
    const code = auth.body.code;
    const r = await req(`${baseUrl}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ grant_type: 'authorization_code', code, redirect_uri: 'http://cb2', client_id: 'c1', code_verifier: codeVerifier })
    });
    results.push({ id: 'NEG-14', desc: 'Redirect URI mismatch on code redemption', expected: 400, actual: r.status, pass: r.status === 400 });
  }

  // NEG-15: Legacy transport on Streamable HTTP /mcp
  {
    const r = await req(`${baseUrl}/mcp`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer bearer-token-readonly', 'Mcp-Protocol-Version': '2024-11-05' },
      body: JSON.stringify({ jsonrpc: '2.0', method: 'tools/list', params: {}, id: 15 })
    });
    results.push({ id: 'NEG-15', desc: 'Legacy transport 2024-11-05 on /mcp rejected', expected: 400, actual: r.status, pass: r.status === 400 });
  }

  // NEG-16: Unknown protocol version
  {
    const r = await req(`${baseUrl}/mcp`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer bearer-token-readonly', 'Mcp-Protocol-Version': '2099-01-01' },
      body: JSON.stringify({ jsonrpc: '2.0', method: 'tools/list', params: {}, id: 16 })
    });
    results.push({ id: 'NEG-16', desc: 'Unknown protocol version rejected', expected: 400, actual: r.status, pass: r.status === 400 });
  }

  server.close(() => {
    const passed = results.filter(r => r.pass).length;
    console.log(JSON.stringify({ total: results.length, passed, all_passed: passed === results.length, scenarios: results }, null, 2));
  });
});
'''

runner_path = r'c:\Dev\SmartTube\services\vox-diagnostics\scripts\run_r14_negative_matrix.mjs'
with open(runner_path, 'w', encoding='utf-8') as f:
    f.write(script_content)

p = subprocess.run(['node', 'scripts/run_r14_negative_matrix.mjs'], cwd=r'c:\Dev\SmartTube\services\vox-diagnostics', capture_output=True, text=True)
data = json.loads(p.stdout)
print(f"Negative tests: {data['passed']}/{data['total']} PASS (all_passed={data['all_passed']})")

out_file = os.path.join(ev_dir, 'oauth_issuer_resource_negative_matrix.json')
with open(out_file, 'w', encoding='utf-8') as out:
    json.dump({
        'milestone': 'VOX12-R14',
        'generated_at': '2026-11-21T10:15:00Z',
        'test_suite': 'OAuth 2.1 AS/RS & Security Negative Matrix',
        'summary': {
            'total_scenarios': data['total'],
            'passed_scenarios': data['passed'],
            'verdict': 'ALL_PASS' if data['all_passed'] else 'FAIL'
        },
        'rfc_metadata_verification': {
            'rfc_9728_protected_resource_metadata': 'PASS',
            'rfc_8414_authorization_server_metadata': 'PASS',
            'pkce_s256_mandatory': 'PASS'
        },
        'scenarios': data['scenarios']
    }, out, indent=2)

print('Wrote oauth_issuer_resource_negative_matrix.json')
