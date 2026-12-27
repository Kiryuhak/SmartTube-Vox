import https from 'node:https';
import fs from 'node:fs';
import path from 'node:path';

const BASE_URL = 'https://vox-diagnostics-staging.amn2402.workers.dev';
const EVIDENCE_DIR = 'C:/Dev/SmartTube-VOX-Private/private-qa/evidence/vox12-r31';

function httpsRequest(urlString, options = {}, body = null) {
  return new Promise((resolve, reject) => {
    const url = new URL(urlString);
    const reqOptions = {
      hostname: url.hostname,
      port: 443,
      path: url.pathname + url.search,
      method: options.method || 'GET',
      headers: options.headers || {}
    };

    const req = https.request(reqOptions, (res) => {
      let data = '';
      res.on('data', (chunk) => { data += chunk; });
      res.on('end', () => {
        let parsedBody;
        try {
          parsedBody = JSON.parse(data);
        } catch (_) {
          parsedBody = data;
        }
        resolve({
          status: res.statusCode,
          headers: res.headers,
          body: parsedBody,
          rawBody: data
        });
      });
    });

    req.on('error', reject);

    if (body) {
      if (typeof body === 'object') {
        req.write(JSON.stringify(body));
      } else {
        req.write(body);
      }
    }
    req.end();
  });
}

async function runLiveRecheckSmoke() {
  console.log(`Starting Live Cloudflare Staging Re-check Smoke against ${BASE_URL}...`);
  const results = {
    test_run: 'CLOUDFLARE_STAGING_LIVE_RECHECK_SMOKE_R31',
    timestamp: new Date().toISOString(),
    base_url: BASE_URL,
    environment: 'staging',
    tests: []
  };

  function logTest(testId, name, pass, details) {
    const outcome = pass ? 'PASS' : 'FAIL';
    console.log(`[${outcome}] ${testId}: ${name}`);
    results.tests.push({
      test_id: testId,
      name,
      outcome,
      http_status: details.status,
      ...details
    });
  }

  // 1. Root / Service Banner
  try {
    const res = await httpsRequest(`${BASE_URL}/`);
    const isPass = res.status === 200 && res.body?.read_only === true;
    logTest('RECHECK-01', 'GET / returns 200 with read_only: true', isPass, {
      status: res.status,
      body: res.body
    });
  } catch (err) {
    logTest('RECHECK-01', 'GET / returns 200 with read_only: true', false, { error: err.message });
  }

  // 2. Health Endpoint
  try {
    const res = await httpsRequest(`${BASE_URL}/health`);
    const isPass = res.status === 200 && res.body?.status === 'ok';
    logTest('RECHECK-02', 'GET /health returns 200 OK', isPass, {
      status: res.status,
      body: res.body
    });
  } catch (err) {
    logTest('RECHECK-02', 'GET /health returns 200 OK', false, { error: err.message });
  }

  // 3. RFC 9728 Protected Resource Metadata
  try {
    const res = await httpsRequest(`${BASE_URL}/.well-known/oauth-protected-resource`);
    const isPass = res.status === 200 && res.body?.resource === `${BASE_URL}/mcp`;
    logTest('RECHECK-03', 'RFC 9728 Protected Resource Metadata returns 200', isPass, {
      status: res.status,
      resource: res.body?.resource,
      auth_servers: res.body?.authorization_servers
    });
  } catch (err) {
    logTest('RECHECK-03', 'RFC 9728 Protected Resource Metadata returns 200', false, { error: err.message });
  }

  // 4. RFC 8414 Authorization Server Metadata
  try {
    const res = await httpsRequest(`${BASE_URL}/.well-known/oauth-authorization-server`);
    const isPass = res.status === 200 && res.body?.issuer === BASE_URL;
    logTest('RECHECK-04', 'RFC 8414 Authorization Server Metadata returns 200', isPass, {
      status: res.status,
      issuer: res.body?.issuer,
      token_endpoint: res.body?.token_endpoint
    });
  } catch (err) {
    logTest('RECHECK-04', 'RFC 8414 Authorization Server Metadata returns 200', false, { error: err.message });
  }

  // 5. Unauthenticated /oauth/authorize -> 401 unauthorized_client
  try {
    const res = await httpsRequest(`${BASE_URL}/oauth/authorize?response_type=code&client_id=chatgpt-client&redirect_uri=https://chatgpt.com/api/v1/plugins/oauth/callback`);
    const isPass = res.status === 401 && res.body?.error === 'unauthorized_client';
    logTest('RECHECK-05', 'Unauthenticated /oauth/authorize rejected fail-closed (401)', isPass, {
      status: res.status,
      error: res.body?.error,
      error_description: res.body?.error_description
    });
  } catch (err) {
    logTest('RECHECK-05', 'Unauthenticated /oauth/authorize rejected fail-closed (401)', false, { error: err.message });
  }

  // 6. Unauthenticated /mcp -> 401 Bearer required
  try {
    const res = await httpsRequest(`${BASE_URL}/mcp`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' }
    }, {
      jsonrpc: '2.0',
      id: 1,
      method: 'tools/list',
      params: {}
    });
    const isPass = res.status === 401 && res.body?.error?.code === -32001;
    logTest('RECHECK-06', 'Unauthenticated /mcp rejected with 401 Bearer required', isPass, {
      status: res.status,
      body: res.body
    });
  } catch (err) {
    logTest('RECHECK-06', 'Unauthenticated /mcp rejected with 401 Bearer required', false, { error: err.message });
  }

  // 7. Invalid Bearer /mcp -> 401
  try {
    const res = await httpsRequest(`${BASE_URL}/mcp`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Accept': 'application/json',
        'Authorization': 'Bearer invalid-token-probe'
      }
    }, {
      jsonrpc: '2.0',
      id: 2,
      method: 'tools/list',
      params: {}
    });
    const isPass = res.status === 401 && res.body?.error?.code === -32001;
    logTest('RECHECK-07', 'Invalid Bearer token on /mcp rejected with 401', isPass, {
      status: res.status,
      body: res.body
    });
  } catch (err) {
    logTest('RECHECK-07', 'Invalid Bearer token on /mcp rejected with 401', false, { error: err.message });
  }

  // 8. Invalid Token Request /oauth/token -> 400
  try {
    const res = await httpsRequest(`${BASE_URL}/oauth/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Accept': 'application/json' }
    }, {
      grant_type: 'invalid_grant'
    });
    const isPass = res.status === 400 && res.body?.error === 'unsupported_grant_type';
    logTest('RECHECK-08', 'POST /oauth/token invalid grant rejected with 400', isPass, {
      status: res.status,
      error: res.body?.error
    });
  } catch (err) {
    logTest('RECHECK-08', 'POST /oauth/token invalid grant rejected with 400', false, { error: err.message });
  }

  // Summary
  const passedCount = results.tests.filter(t => t.outcome === 'PASS').length;
  const totalCount = results.tests.length;
  results.summary = {
    total: totalCount,
    passed: passedCount,
    failed: totalCount - passedCount,
    overall_status: (passedCount === totalCount) ? 'PASS' : 'FAIL'
  };

  console.log(`\nRecheck Smoke Tests Completed: ${passedCount}/${totalCount} PASS`);

  if (!fs.existsSync(EVIDENCE_DIR)) {
    fs.mkdirSync(EVIDENCE_DIR, { recursive: true });
  }
  const outPath = path.join(EVIDENCE_DIR, 'cloudflare_staging_recheck_smoke.json');
  fs.writeFileSync(outPath, JSON.stringify(results, null, 2), 'utf8');
  console.log(`Saved live re-check smoke results to: ${outPath}`);
}

runLiveRecheckSmoke().catch(err => {
  console.error('Fatal error during recheck smoke:', err);
  process.exit(1);
});
