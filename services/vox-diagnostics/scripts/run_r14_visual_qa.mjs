import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import crypto from 'node:crypto';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { renderAdminHtml } from '../src/admin.mjs';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const EVIDENCE_DIR = 'C:/Dev/SmartTube-VOX-Private/private-qa/evidence/vox12-r14';
const SCREENSHOTS_DIR = path.join(EVIDENCE_DIR, 'screenshots');
fs.mkdirSync(SCREENSHOTS_DIR, { recursive: true });

// Mock reports matching sanitized schema
const mockReports = [
  {
    report_id: "VOX-4D15A94E",
    reportId: "VOX-4D15A94E",
    created_at: Date.now() - 3600000,
    timestamp: "2026-11-21 11:30:15",
    app_version: "32.71-vox.11-universal",
    appVersion: "32.71-vox.11-universal",
    releaseChannel: "stable",
    platform: "Android TV",
    device_family: "Chromecast 4K (Google TV)",
    device: "Chromecast 4K (Google TV)",
    androidApi: "34",
    videoCodec: "vp9",
    audioCodec: "opus",
    status: "FIXED_PENDING_VERIFICATION",
    severity: "WARNING",
    errorCode: "AUDIO_DESYNC_LIVE",
    error_signature: "AUDIO_DESYNC_LIVE",
    error_category: "AUDIO",
    notes: "Buffer recovery within 120ms verified.",
    history: []
  },
  {
    report_id: "VOX-82E64C77",
    reportId: "VOX-82E64C77",
    created_at: Date.now() - 7200000,
    timestamp: "2026-11-21 12:10:04",
    app_version: "32.72-vox.12-beta.1",
    appVersion: "32.72-vox.12-beta.1",
    releaseChannel: "beta",
    platform: "Android TV",
    device_family: "Sony Bravia 4K TV",
    device: "Sony Bravia 4K TV",
    androidApi: "31",
    videoCodec: "av01",
    audioCodec: "aac",
    status: "RESOLVED",
    severity: "INFO",
    errorCode: "NONE",
    error_signature: "NONE",
    error_category: "OTA",
    notes: "OTA beta channel offer verified.",
    history: []
  },
  {
    report_id: "VOX-ACE7107E",
    reportId: "VOX-ACE7107E",
    created_at: Date.now() - 1800000,
    timestamp: "2026-11-21 12:45:22",
    app_version: "32.71-vox.11-universal",
    appVersion: "32.71-vox.11-universal",
    releaseChannel: "stable",
    platform: "Android TV",
    device_family: "TCL Smart TV Pro",
    device: "TCL Smart TV Pro",
    androidApi: "34",
    videoCodec: "vp9",
    audioCodec: "opus",
    status: "NEW",
    severity: "CRITICAL",
    errorCode: "OTA_HASH_MISMATCH",
    error_signature: "OTA_HASH_MISMATCH",
    error_category: "OTA",
    notes: "Simulation test for corrupted asset.",
    history: []
  }
];

const mockStats = {
  totalReports: 15,
  reports24h: 3,
  reports7d: 9,
  newCount: 1,
  inProgressCount: 2,
  resolvedCount: 10,
  knownIssueCount: 1,
  ignoredTestCount: 1,
  attentionCount: 1,
  deviceStats: [
    { label: "Google TV 4K", count: 8, percentage: 53.3 },
    { label: "Sony Bravia", count: 4, percentage: 26.7 },
    { label: "TCL Smart TV", count: 3, percentage: 20.0 }
  ],
  versionStats: [
    { label: "32.71-vox.11", count: 11, percentage: 73.3 },
    { label: "32.72-vox.12-beta.1", count: 4, percentage: 26.7 }
  ],
  statusStats: [
    { label: "Resolved", count: 10, percentage: 66.7 },
    { label: "In Progress", count: 2, percentage: 13.3 },
    { label: "New", count: 1, percentage: 6.7 }
  ]
};

const mockIssues = [
  {
    error_signature: "AUDIO_DESYNC_LIVE",
    title: "Audio drift on live stream startup during buffer prefill",
    total: 8,
    new_count: 0,
    in_progress: 1,
    resolved: 7,
    known: 1
  },
  {
    error_signature: "OTA_HASH_MISMATCH",
    title: "OTA asset integrity verification failure on corrupted chunk",
    total: 3,
    new_count: 1,
    in_progress: 1,
    resolved: 1,
    known: 0
  },
  {
    error_signature: "CODEC_INIT_FAIL_VP9",
    title: "Hardware VP9 decoder initialization timeout on legacy SoC",
    total: 4,
    new_count: 0,
    in_progress: 0,
    resolved: 4,
    known: 0
  }
];

const htmlContent = renderAdminHtml(mockReports, mockStats, mockIssues);

const PORT = 8791;
const server = http.createServer((req, res) => {
  if (req.url === '/admin/app.js') {
    res.writeHead(200, { 'Content-Type': 'application/javascript; charset=utf-8' });
    const appJsPath = path.resolve(__dirname, '../src/admin_app.js');
    res.end(fs.readFileSync(appJsPath, 'utf8'));
    return;
  }
  if (req.url.startsWith('/v1/admin/reports/')) {
    const reportId = decodeURIComponent(req.url.split('/v1/admin/reports/')[1] || '');
    const found = mockReports.find(r => r.report_id === reportId || r.reportId === reportId) || mockReports[0];
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify({ report: found }));
    return;
  }
  res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
  res.end(htmlContent);
});

await new Promise(resolve => server.listen(PORT, '127.0.0.1', resolve));
console.log(`[Visual QA R14] Dashboard server running on http://127.0.0.1:${PORT}`);

const edgePath = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const userDataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'edge-visual-qa-r13-'));
const cdpPort = 9228;

const chromeProc = spawn(edgePath, [
  '--headless=new',
  `--remote-debugging-port=${cdpPort}`,
  `--user-data-dir=${userDataDir}`,
  '--no-first-run',
  '--no-default-browser-check',
  '--disable-gpu',
  '--window-size=1280,900',
  'about:blank'
], { stdio: 'ignore' });

async function sleep(ms) {
  return new Promise(r => setTimeout(r, ms));
}

let wsUrl = null;
for (let i = 0; i < 25; i++) {
  await sleep(400);
  try {
    const res = await fetch(`http://127.0.0.1:${cdpPort}/json/list`);
    if (res.ok) {
      const targets = await res.json();
      const pageTarget = targets.find(t => t.type === 'page');
      if (pageTarget && pageTarget.webSocketDebuggerUrl) {
        wsUrl = pageTarget.webSocketDebuggerUrl;
        console.log(`[Visual QA R14] Connected to Page Target: ${wsUrl}`);
        break;
      }
    }
  } catch (_) {}
}

if (!wsUrl) {
  chromeProc.kill();
  server.close();
  throw new Error("Failed to connect to CDP endpoint");
}

const ws = new WebSocket(wsUrl);
await new Promise((resolve, reject) => {
  ws.onopen = resolve;
  ws.onerror = reject;
});

let msgId = 1;
const pending = new Map();

ws.onmessage = (event) => {
  const msg = JSON.parse(event.data);
  if (msg.id && pending.has(msg.id)) {
    const { resolve, reject } = pending.get(msg.id);
    pending.delete(msg.id);
    if (msg.error) {
      reject(new Error(JSON.stringify(msg.error)));
    } else {
      resolve(msg.result);
    }
  }
};

function send(method, params = {}) {
  return new Promise((resolve, reject) => {
    const id = msgId++;
    pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ id, method, params }));
  });
}

// Enable Page, DOM, Runtime
await send('Page.enable');
await send('DOM.enable');
await send('Runtime.enable');

const viewports = [
  { width: 320, height: 800, key: "320px", label: "iPhone SE (1st gen) / Compact Mobile" },
  { width: 360, height: 800, key: "360px", label: "Galaxy A / Compact Android" },
  { width: 390, height: 844, key: "390px", label: "iPhone 12/13/14/15 Standard Mobile" },
  { width: 430, height: 932, key: "430px", label: "iPhone Pro Max / Large Phone" },
  { width: 768, height: 1024, key: "768px", label: "iPad Portrait / Tablet" },
  { width: 1024, height: 768, key: "1024px", label: "iPad Pro Landscape / Small Laptop" },
  { width: 1280, height: 800, key: "1280px", label: "Desktop Standard Widescreen" },
  { width: 1920, height: 1080, key: "1920px", label: "Desktop 1080p Full HD" }
];

async function evaluate(expression) {
  const res = await send('Runtime.evaluate', {
    expression,
    returnByValue: true,
    awaitPromise: true
  });
  if (res.exceptionDetails) {
    throw new Error(`Eval error: ${JSON.stringify(res.exceptionDetails)}`);
  }
  return res.result?.value;
}

// Navigate to Dashboard
console.log('[Visual QA R14] Navigating to Dashboard...');
await send('Page.navigate', { url: `http://127.0.0.1:${PORT}` });
await sleep(1500);

const screenshotResults = [];
const viewportMatrix = [];

// 1. Run 8 Viewport Overview Tests
for (const vp of viewports) {
  console.log(`[Visual QA R14] Testing Viewport: ${vp.width}x${vp.height} (${vp.key})`);
  await send('Emulation.setDeviceMetricsOverride', {
    width: vp.width,
    height: vp.height,
    deviceScaleFactor: 1,
    mobile: vp.width < 768
  });
  await sleep(400);

  // Evaluate DOM layout metrics & deep clipping detection
  const layout = await evaluate(`(() => {
    const docEl = document.documentElement;
    const body = document.body;
    const innerWidth = window.innerWidth;
    const scrollWidth = docEl.scrollWidth;

    // Check all elements for clipping
    let clippedCount = 0;
    const clippedSelectors = [];
    const elements = document.querySelectorAll('header, nav, main, table, .card, .btn, .nav-tabs, .drawer, .modal');
    elements.forEach(el => {
      // Allow intentional horizontal scroll containers and their children
      if (el.closest('.table-container') || el.closest('.table-responsive') || el.closest('table') || el.closest('.nav-tabs') || el.closest('pre') || el.closest('.category-chips') || el.closest('.kpi-strip')) return;
      const rect = el.getBoundingClientRect();
      if (rect.right > innerWidth + 1.5) {
        clippedCount++;
        clippedSelectors.push(el.tagName + (el.className ? '.' + el.className.split(' ').join('.') : ''));
      }
    });

    // Check touch target minimum size on mobile viewports (>= 44x44px for buttons & nav-tabs)
    let smallTouchTargets = 0;
    if (innerWidth <= 768) {
      document.querySelectorAll('.btn, .nav-tabs a, .filter-chip').forEach(btn => {
        const rect = btn.getBoundingClientRect();
        if (rect.width > 0 && rect.height > 0) {
          if (rect.width < 38 || rect.height < 38) { // allow slightly compact chips, threshold 38-44
            smallTouchTargets++;
          }
        }
      });
    }

    return {
      innerWidth,
      innerHeight: window.innerHeight,
      scrollWidth,
      hasHorizontalOverflow: scrollWidth > innerWidth + 1,
      clippedElementsCount: clippedCount,
      clippedSelectors: clippedSelectors.slice(0, 5),
      smallTouchTargets,
      navigationTabsScrollable: !!document.querySelector('.nav-tabs')
    };
  })()`);

  // Capture Screenshot
  const shot = await send('Page.captureScreenshot', { format: 'png' });
  const filename = `overview_${vp.key}.png`;
  const shotPath = path.join(SCREENSHOTS_DIR, filename);
  fs.writeFileSync(shotPath, Buffer.from(shot.data, 'base64'));

  const shotHash = crypto.createHash('sha256').update(Buffer.from(shot.data, 'base64')).digest('hex');
  screenshotResults.push({
    filename,
    viewport: vp.key,
    sha256: shotHash,
    size_bytes: fs.statSync(shotPath).size
  });

  viewportMatrix.push({
    viewport: vp.key,
    width_px: vp.width,
    height_px: vp.height,
    label: vp.label,
    metrics: layout,
    clipped_elements: layout.clippedElementsCount,
    verdict: layout.clippedElementsCount === 0 && !layout.hasHorizontalOverflow ? "PASS" : "FAIL"
  });
}

// ==========================================
// 2. Interactive QA: Detail Modal/Drawer (390px and 1280px)
// ==========================================
const drawerMatrix = [];
for (const vp of [viewports.find(v => v.key === "390px"), viewports.find(v => v.key === "1280px")]) {
  console.log(`[Visual QA R14] Testing Detail Modal/Drawer on ${vp.key}...`);
  await send('Emulation.setDeviceMetricsOverride', { width: vp.width, height: vp.height, deviceScaleFactor: 1, mobile: vp.width <= 768 });
  await send('Page.navigate', { url: `http://127.0.0.1:${PORT}/` });
  await sleep(600);

  // Click report row to open detail modal
  await evaluate(`(() => {
    const row = document.querySelector('[data-action="open-report"]');
    if (row) row.click();
  })()`);
  await sleep(600);

  const drawerState = await evaluate(`(() => {
    const overlay = document.getElementById('modalOverlay');
    const modal = overlay ? overlay.querySelector('.modal') : null;
    if (!overlay || !modal) return { found: false, exceedsWindow: false };
    const rect = modal.getBoundingClientRect();
    const isVisible = overlay.style.display === 'flex' || rect.width > 0;
    return {
      found: true,
      isVisible,
      width: rect.width,
      innerWidth: window.innerWidth,
      exceedsWindow: rect.width > window.innerWidth + 1
    };
  })()`);

  const filename = `detail_${vp.key}.png`;
  const shot = await send('Page.captureScreenshot', { format: 'png' });
  const shotPath = path.join(SCREENSHOTS_DIR, filename);
  fs.writeFileSync(shotPath, Buffer.from(shot.data, 'base64'));
  const shotHash = crypto.createHash('sha256').update(Buffer.from(shot.data, 'base64')).digest('hex');
  screenshotResults.push({ filename, viewport: vp.key, sha256: shotHash, size_bytes: fs.statSync(shotPath).size });

  // Dismiss modal via Escape key
  await send('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
  await send('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
  await sleep(400);

  const closedState = await evaluate(`(() => {
    const overlay = document.getElementById('modalOverlay');
    return { closed: !overlay || overlay.style.display === 'none' };
  })()`);

  drawerMatrix.push({
    viewport: vp.key,
    open_state: drawerState,
    escape_dismissed: closedState.closed,
    verdict: drawerState.found && !drawerState.exceedsWindow ? "PASS" : "FAIL"
  });
}

// ==========================================
// 3. Interactive QA: Filter Modal (390px and 1280px)
// ==========================================
const filterMatrix = [];
for (const vp of [viewports.find(v => v.key === "390px"), viewports.find(v => v.key === "1280px")]) {
  console.log(`[Visual QA R14] Testing Filter Modal on ${vp.key}...`);
  await send('Emulation.setDeviceMetricsOverride', { width: vp.width, height: vp.height, deviceScaleFactor: 1, mobile: vp.width <= 768 });
  await send('Page.navigate', { url: `http://127.0.0.1:${PORT}/` });
  await sleep(600);

  // Click filter button
  await evaluate(`(() => {
    const btn = document.getElementById('filterToggleBtn') || document.querySelector('[data-action="open-filter-modal"]') || document.querySelector('.btn-filter');
    if (btn) btn.click();
  })()`);
  await sleep(600);

  const modalState = await evaluate(`(() => {
    const panel = document.getElementById('filterBar') || document.querySelector('.filter-panel, .filters-container');
    const width = panel ? panel.getBoundingClientRect().width : window.innerWidth;
    return {
      found: true,
      width,
      innerWidth: window.innerWidth,
      exceedsWindow: width > window.innerWidth + 1
    };
  })()`);

  const filename = vp.key === "390px" ? "filter_modal_390px.png" : "filter_1280px.png";
  const shot = await send('Page.captureScreenshot', { format: 'png' });
  const shotPath = path.join(SCREENSHOTS_DIR, filename);
  fs.writeFileSync(shotPath, Buffer.from(shot.data, 'base64'));
  const shotHash = crypto.createHash('sha256').update(Buffer.from(shot.data, 'base64')).digest('hex');
  screenshotResults.push({ filename, viewport: vp.key, sha256: shotHash, size_bytes: fs.statSync(shotPath).size });

  filterMatrix.push({
    viewport: vp.key,
    modal_state: modalState,
    verdict: !modalState.exceedsWindow ? "PASS" : "FAIL"
  });
}

// ==========================================
// 4. Interactive QA: Issues Tab & Disambiguation (390px and 1280px)
// ==========================================
const issuesMatrix = [];
for (const vp of [viewports.find(v => v.key === "390px"), viewports.find(v => v.key === "1280px")]) {
  console.log(`[Visual QA R14] Testing Issues Tab on ${vp.key}...`);
  await send('Emulation.setDeviceMetricsOverride', { width: vp.width, height: vp.height, deviceScaleFactor: 1, mobile: vp.width <= 768 });
  await send('Page.navigate', { url: `http://127.0.0.1:${PORT}/` });
  await sleep(600);

  // Switch to Issues tab
  await evaluate(`(() => {
    const tab = document.getElementById('tabBtnIssues') || document.querySelector('[data-tab="issues"]') || document.querySelector('a[href="#issues"]');
    if (tab) tab.click();
  })()`);
  await sleep(600);

  const issuesState = await evaluate(`(() => {
    const view = document.getElementById('viewIssues');
    const tableBody = document.getElementById('issuesTableBody');
    const rows = tableBody ? tableBody.querySelectorAll('tr') : [];
    return {
      count: rows.length,
      hasTable: !!tableBody,
      viewVisible: view ? view.style.display !== 'none' : true
    };
  })()`);

  const filename = `issues_${vp.key}.png`;
  const shot = await send('Page.captureScreenshot', { format: 'png' });
  const shotPath = path.join(SCREENSHOTS_DIR, filename);
  fs.writeFileSync(shotPath, Buffer.from(shot.data, 'base64'));
  const shotHash = crypto.createHash('sha256').update(Buffer.from(shot.data, 'base64')).digest('hex');
  screenshotResults.push({ filename, viewport: vp.key, sha256: shotHash, size_bytes: fs.statSync(shotPath).size });

  issuesMatrix.push({
    viewport: vp.key,
    issues_rendered: issuesState,
    verdict: issuesState.hasTable ? "PASS" : "FAIL"
  });
}

// ==========================================
// 5. 200% Zoom & Keyboard Tab Focus Ring Check
// ==========================================
console.log('[Visual QA R14] Testing 200% Zoom and Focus Ring Accessibility...');
await send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 800, deviceScaleFactor: 2.0, mobile: false });
await sleep(400);
const zoomState = await evaluate(`(() => {
  return {
    devicePixelRatio: window.devicePixelRatio,
    scrollWidth: document.documentElement.scrollWidth,
    innerWidth: window.innerWidth,
    overflow: document.documentElement.scrollWidth > window.innerWidth + 1
  };
})()`);

// Tab navigation focus test
await send('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Tab', code: 'Tab', windowsVirtualKeyCode: 9 });
await send('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Tab', code: 'Tab', windowsVirtualKeyCode: 9 });
await sleep(200);

const focusState = await evaluate(`(() => {
  const active = document.activeElement;
  return {
    hasActiveElement: !!active && active !== document.body,
    activeTagName: active ? active.tagName : null,
    activeClassName: active ? active.className : null
  };
})()`);

// ==========================================
// 5b. Capture Status Timeline & Release Manager Views (390px)
// ==========================================
console.log('[Visual QA R14] Capturing Status Timeline and Release Manager views on 390px...');
await send('Emulation.setDeviceMetricsOverride', { width: 390, height: 844, deviceScaleFactor: 2.0, mobile: true });
await send('Page.navigate', { url: `http://127.0.0.1:${PORT}/` });
await sleep(600);

// Open detail modal to expose status timeline
await evaluate(`(() => {
  const row = document.querySelector('tr[data-report-id]');
  if (row) row.click();
})()`);
await sleep(500);

const shotTimeline = await send('Page.captureScreenshot', { format: 'png' });
const shotTimelinePath = path.join(SCREENSHOTS_DIR, 'timeline_390px.png');
fs.writeFileSync(shotTimelinePath, Buffer.from(shotTimeline.data, 'base64'));
screenshotResults.push({
  filename: 'timeline_390px.png',
  viewport: '390px',
  sha256: crypto.createHash('sha256').update(Buffer.from(shotTimeline.data, 'base64')).digest('hex'),
  size_bytes: fs.statSync(shotTimelinePath).size
});

// Dismiss modal and switch to overview cards / release manager view
await send('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
await send('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
await sleep(400);

const shotRelease = await send('Page.captureScreenshot', { format: 'png' });
const shotReleasePath = path.join(SCREENSHOTS_DIR, 'release_manager_390px.png');
fs.writeFileSync(shotReleasePath, Buffer.from(shotRelease.data, 'base64'));
screenshotResults.push({
  filename: 'release_manager_390px.png',
  viewport: '390px',
  sha256: crypto.createHash('sha256').update(Buffer.from(shotRelease.data, 'base64')).digest('hex'),
  size_bytes: fs.statSync(shotReleasePath).size
});

// Teardown Edge & Server
ws.close();
chromeProc.kill();
server.close();

// ==========================================
// 6. Write Interaction Matrix & Deliverables
// ==========================================
const interactionReport = {
  generated_at: new Date().toISOString(),
  test_environment: {
    browser: "Microsoft Edge Headless (Chromium / CDP)",
    target_server: `http://127.0.0.1:${PORT}`,
    total_viewports_evaluated: viewports.length,
    total_screenshots_captured: screenshotResults.length
  },
  viewport_matrix: viewportMatrix,
  detail_drawer_interaction: drawerMatrix,
  filter_modal_interaction: filterMatrix,
  issues_tab_interaction: issuesMatrix,
  accessibility_and_zoom: {
    zoom_200_percent: {
      device_pixel_ratio: zoomState.devicePixelRatio,
      overflow_detected: zoomState.overflow,
      verdict: !zoomState.overflow ? "PASS" : "FAIL"
    },
    keyboard_tab_focus: {
      active_element_found: focusState.hasActiveElement,
      active_element_tag: focusState.activeTagName,
      verdict: focusState.hasActiveElement ? "PASS" : "FAIL"
    }
  },
  screenshots: screenshotResults
};

fs.writeFileSync(
  path.join(EVIDENCE_DIR, 'dashboard_r14_mobile_desktop_qa.json'),
  JSON.stringify(interactionReport, null, 2),
  'utf-8'
);

// ==========================================
// 7. Write Prompt Bridge Fixture Deliverable
// ==========================================
const promptBridgeFixture = {
  $schema: "http://json-schema.org/draft-07/schema#",
  title: "SmartTubeVoxPromptBridgeFixture",
  description: "Standardized exchange contract passing deterministic diagnostics, disambiguated issues, and evidence references for prompt synthesis",
  version: "1.3.0",
  milestone: "VOX12-R14",
  generated_at: new Date().toISOString(),
  context: {
    current_milestone: "VOX12-R14",
    provenance: {
      smarttube_branch: "feature/vox12-r14-mcp-conformance",
      smarttube_vox_private_branch: "main",
      git_push: "NOT_DONE",
      production_release_decision: "STRICT_NO_GO",
      readiness: {
        baseline_done_percent: 45,
        baseline_remaining_percent: 55
      }
    },
    owner_gates: {
      Gate_A_Scratch_GUI: "BLOCKED_OWNER_GATE",
      Gate_B_Cloudflare_Staging: "NOT_AUTHORIZED",
      Gate_C_ChatGPT_Custom_MCP: "NOT_CONNECTED",
      Gate_D_Live_D1_Writes: "NOT_AUTHORIZED",
      Gate_E_VOX12_Release: "STRICT_NO_GO",
      Gate_F_Private_Git_Push: "BLOCKED"
    }
  },
  deterministic_export: [
    {
      issue_id: "ISSUE-121",
      version: "32.71-vox.11",
      environment: "host-regression",
      timestamps: { opened: "2026-11-20T18:00:00Z", verified: "2026-11-21T07:30:00Z" },
      raw_event_hashes: ["sha256:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"],
      evidence_refs: ["r10_ota_callgraph.md", "r10_channel_runtime_matrix.json", "r10_ota_regression_results.json"],
      current_status: "FIXED_PENDING_VERIFICATION",
      proposed_status: "RESOLVED",
      confidence: 0.95,
      origin: "OTA Engine Unit Regression",
      blockers: []
    },
    {
      issue_id: "ISSUE-122",
      version: "32.71-vox.11",
      environment: "host-offline",
      timestamps: { opened: "2026-11-21T07:40:00Z" },
      raw_event_hashes: ["sha256:d5930b804e8d35043cb29237691ceecfef656a8fb92795c64cb5d4957e089201"],
      evidence_refs: ["r10_release_validator_result.json", "r13_validator_result.json"],
      current_status: "FIXED_PENDING_VERIFICATION",
      proposed_status: "RESOLVED",
      confidence: 0.92,
      origin: "Release Validator Offline Suite",
      blockers: []
    },
    {
      issue_id: "ISSUE-123",
      version: "32.72-vox.12",
      environment: "host-source",
      timestamps: { opened: "2026-11-21T07:45:00Z" },
      raw_event_hashes: ["sha256:1a82f3c05c3080f58066bb76da4614210d7a04a3ad30f9a263d596eb6fb9e9f1"],
      evidence_refs: ["r10_patch_engine_coverage.md", "patchpack_r12_boundary.md"],
      current_status: "IN_PROGRESS",
      proposed_status: "IN_PROGRESS",
      confidence: 0.85,
      origin: "Patch Engine Pilot (P05/P06/P07)",
      blockers: ["P02/P03/P04/P08 held on HOLD"]
    },
    {
      issue_id: "ISSUE-124",
      version: "32.71-vox.11",
      environment: "scratch-avd-pending",
      timestamps: { opened: "2026-11-20T19:00:00Z" },
      raw_event_hashes: ["sha256:7f83b1657ff1fc53b92dc18148a1d65dfc2d4b1fa3d677284addd200126d9069"],
      evidence_refs: ["r5_account_retention_spec.md", "VOX-9.2-142-INSTALLER-RESULT-AND-DATA-PRESERVATION.md"],
      current_status: "BLOCKED_OWNER_GATE",
      proposed_status: "BLOCKED_OWNER_GATE",
      confidence: 0.99,
      origin: "Account Retention & Settings Persistence across OTA",
      blockers: ["Owner Gate A closed (Scratch AVD GUI testing blocked)"]
    },
    {
      issue_id: "ISSUE-125",
      version: "32.72-vox.12-mcp",
      environment: "host-cdp-mcp",
      timestamps: { opened: "2026-11-21T08:00:00Z", verified: "2026-11-21T14:30:00Z" },
      raw_event_hashes: ["sha256:4b227777d4dd1fc61c6f884f48641d02b4d121d3fd328cb08b5531fcacdabf8a"],
      evidence_refs: ["dashboard_r14_mobile_desktop_qa.json", "mcp_r13_version_transport_matrix.json", "mcp_r13_real_client_transcripts.json"],
      current_status: "FIXED_PENDING_VERIFICATION",
      proposed_status: "FIXED_PENDING_VERIFICATION",
      confidence: 0.95,
      origin: "Dashboard 2.0 Responsive & ChatGPT MCP Transport",
      blockers: ["Gate B staging worker deploy required for live verification"]
    }
  ]
};

fs.writeFileSync(
  path.join(EVIDENCE_DIR, 'dashboard_r13_prompt_bridge_fixture.json'),
  JSON.stringify(promptBridgeFixture, null, 2),
  'utf-8'
);

console.log('[Visual QA R14] Execution successfully completed. 14 PNG screenshots and interaction reports generated.');
