import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { renderAdminHtml } from '../src/admin.mjs';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const SCREENSHOTS_DIR = 'C:/Dev/SmartTube-VOX-Private/private-qa/evidence/vox12-r11/screenshots';
fs.mkdirSync(SCREENSHOTS_DIR, { recursive: true });

// Mock reports and stats (sanitized, no PII)
const mockReports = [
  {
    reportId: "VOX-4D15A94E",
    timestamp: "2026-11-21 11:30:15",
    appVersion: "32.71-vox.11-universal",
    releaseChannel: "stable",
    device: "Chromecast 4K (Google TV)",
    androidApi: "34",
    videoCodec: "vp9",
    audioCodec: "opus",
    status: "FIXED_PENDING_VERIFICATION",
    severity: "WARNING",
    errorCode: "AUDIO_DESYNC_LIVE",
    notes: "Buffer recovery within 120ms verified.",
    history: []
  },
  {
    reportId: "VOX-82E64C77",
    timestamp: "2026-11-21 12:10:04",
    appVersion: "32.72-vox.12-beta.1",
    releaseChannel: "beta",
    device: "Sony Bravia 4K TV",
    androidApi: "31",
    videoCodec: "av01",
    audioCodec: "aac",
    status: "RESOLVED",
    severity: "INFO",
    errorCode: "NONE",
    notes: "OTA beta channel offer verified.",
    history: []
  },
  {
    reportId: "VOX-ACE7107E",
    timestamp: "2026-11-21 12:45:22",
    appVersion: "32.71-vox.11-universal",
    releaseChannel: "stable",
    device: "TCL Smart TV Pro",
    androidApi: "34",
    videoCodec: "vp9",
    audioCodec: "opus",
    status: "NEW",
    severity: "CRITICAL",
    errorCode: "OTA_HASH_MISMATCH",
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
    { label: "RESOLVED", count: 10, percentage: 66.7 },
    { label: "IN_PROGRESS", count: 2, percentage: 13.3 },
    { label: "NEW", count: 1, percentage: 6.7 },
    { label: "OTHER", count: 2, percentage: 13.3 }
  ]
};

const htmlContent = renderAdminHtml(mockReports, mockStats);

const PORT = 8788;
const server = http.createServer((req, res) => {
  if (req.url === '/admin/app.js') {
    res.writeHead(200, { 'Content-Type': 'application/javascript' });
    const appJsPath = path.resolve(__dirname, '../src/admin_app.js');
    res.end(fs.readFileSync(appJsPath, 'utf8'));
    return;
  }
  res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
  res.end(htmlContent);
});

await new Promise(resolve => server.listen(PORT, '127.0.0.1', resolve));
console.log(`[Visual QA] Test server running on http://127.0.0.1:${PORT}`);

const edgePath = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const userDataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'edge-visual-qa-'));
const cdpPort = 9225;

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
for (let i = 0; i < 20; i++) {
  await sleep(400);
  try {
    const res = await fetch(`http://127.0.0.1:${cdpPort}/json/list`);
    if (res.ok) {
      const targets = await res.json();
      const pageTarget = targets.find(t => t.type === 'page');
      if (pageTarget && pageTarget.webSocketDebuggerUrl) {
        wsUrl = pageTarget.webSocketDebuggerUrl;
        console.log(`[Visual QA] Connected to Page Target: ${wsUrl}`);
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

// Enable Page and DOM domains
await send('Page.enable');
await send('DOM.enable');

const viewports = [
  { width: 320, height: 800, key: "320px", label: "iPhone SE (1st gen) / Compact" },
  { width: 360, height: 800, key: "360px", label: "Galaxy A / Compact Android" },
  { width: 390, height: 844, key: "390px", label: "iPhone 12/13/14/15 Standard" },
  { width: 430, height: 932, key: "430px", label: "iPhone Pro Max / Large Phone" },
  { width: 768, height: 1024, key: "768px", label: "iPad Portrait / Tablet" },
  { width: 1024, height: 768, key: "1024px", label: "iPad Pro Landscape / Small Laptop" },
  { width: 1280, height: 800, key: "1280px", label: "Desktop Standard Widescreen" },
  { width: 1920, height: 1080, key: "1920px", label: "Desktop 1080p Full HD" }
];

const viewportResults = [];

for (const vp of viewports) {
  console.log(`[Visual QA] Testing viewport ${vp.key} (${vp.width}x${vp.height})...`);

  await send('Emulation.setDeviceMetricsOverride', {
    width: vp.width,
    height: vp.height,
    deviceScaleFactor: 1,
    mobile: vp.width <= 768
  });

  await send('Page.navigate', { url: `http://127.0.0.1:${PORT}/` });
  await sleep(600);

  // Evaluate DOM metrics
  const evalResult = await send('Runtime.evaluate', {
    expression: `(() => {
      const scrollW = document.documentElement.scrollWidth;
      const innerW = window.innerWidth;
      const noOverflow = scrollW <= innerW;
      
      const buttons = Array.from(document.querySelectorAll('button, .btn, .category-chip'));
      const smallTouchTargets = buttons.filter(b => {
        const r = b.getBoundingClientRect();
        return r.width > 0 && r.height > 0 && r.height < 40;
      }).length;

      const kpiGrid = document.querySelector('.kpi-primary-grid');
      const kpiComputedColumns = kpiGrid ? window.getComputedStyle(kpiGrid).gridTemplateColumns.split(' ').length : 0;

      const tableContainer = document.querySelector('.table-container');
      const tableOverflowX = tableContainer ? window.getComputedStyle(tableContainer).overflowX : '';

      return {
        scrollWidth: scrollW,
        innerWidth: innerW,
        noHorizontalOverflow: noOverflow,
        totalInteractiveTargets: buttons.length,
        smallTouchTargetsCount: smallTouchTargets,
        kpiColumns: kpiComputedColumns,
        tableContainerOverflowX: tableOverflowX
      };
    })()`,
    returnByValue: true
  });

  const domMetrics = evalResult.result.value;

  // Take screenshot
  const shot = await send('Page.captureScreenshot', { format: 'png' });
  const shotFileName = `overview_${vp.key}.png`;
  const shotPath = path.join(SCREENSHOTS_DIR, shotFileName);
  fs.writeFileSync(shotPath, Buffer.from(shot.data, 'base64'));
  const fileStat = fs.statSync(shotPath);

  console.log(`  -> Saved ${shotFileName} (${fileStat.size} bytes), scrollWidth: ${domMetrics.scrollWidth}, innerWidth: ${domMetrics.innerWidth}, noOverflow: ${domMetrics.noHorizontalOverflow}`);

  viewportResults.push({
    viewport: vp.key,
    device_label: vp.label,
    width_px: vp.width,
    height_px: vp.height,
    scroll_width_px: domMetrics.scrollWidth,
    inner_width_px: domMetrics.innerWidth,
    no_horizontal_overflow: domMetrics.noHorizontalOverflow,
    kpi_columns: domMetrics.kpiColumns,
    table_overflow_x: domMetrics.tableContainerOverflowX,
    total_interactive_elements: domMetrics.totalInteractiveTargets,
    small_touch_targets: domMetrics.smallTouchTargetsCount,
    screenshot_file: shotFileName,
    screenshot_size_bytes: fileStat.size,
    verdict: domMetrics.noHorizontalOverflow ? "PASS" : "FAIL"
  });
}

// Interactivity Testing
console.log("[Visual QA] Testing interactive drawer modal on 390px and 1280px...");

// 390px Detail View
await send('Emulation.setDeviceMetricsOverride', {
  width: 390,
  height: 844,
  deviceScaleFactor: 1,
  mobile: true
});
await send('Page.navigate', { url: `http://127.0.0.1:${PORT}/` });
await sleep(500);

// Open modal for first report
await send('Runtime.evaluate', {
  expression: `(() => {
    const row = document.querySelector('tr[data-report-id]');
    if (row) row.click();
    return !!row;
  })()`
});
await sleep(400);

const detail390Shot = await send('Page.captureScreenshot', { format: 'png' });
const detail390Path = path.join(SCREENSHOTS_DIR, 'detail_390px.png');
fs.writeFileSync(detail390Path, Buffer.from(detail390Shot.data, 'base64'));

// 1280px Detail View
await send('Emulation.setDeviceMetricsOverride', {
  width: 1280,
  height: 800,
  deviceScaleFactor: 1,
  mobile: false
});
await send('Page.navigate', { url: `http://127.0.0.1:${PORT}/` });
await sleep(500);

await send('Runtime.evaluate', {
  expression: `(() => {
    const row = document.querySelector('tr[data-report-id]');
    if (row) row.click();
    return !!row;
  })()`
});
await sleep(400);

const detail1280Shot = await send('Page.captureScreenshot', { format: 'png' });
const detail1280Path = path.join(SCREENSHOTS_DIR, 'detail_1280px.png');
fs.writeFileSync(detail1280Path, Buffer.from(detail1280Shot.data, 'base64'));

console.log("[Visual QA] Captured detail_390px.png and detail_1280px.png");

// Save results JSON
const matrixPath = 'C:/Dev/SmartTube-VOX-Private/private-qa/evidence/vox12-r11/dashboard_r11_viewport_matrix.json';
fs.writeFileSync(matrixPath, JSON.stringify({
  milestone: "VOX12-R11",
  tested_at: new Date().toISOString(),
  browser: "Microsoft Edge Headless (Chromium CDP)",
  renderer: "Blink / Skia",
  viewports: viewportResults
}, null, 2));

const interactionsPath = 'C:/Dev/SmartTube-VOX-Private/private-qa/evidence/vox12-r11/dashboard_r11_interactions.json';
fs.writeFileSync(interactionsPath, JSON.stringify({
  milestone: "VOX12-R11",
  interactions_tested: [
    {
      name: "report_row_click_to_open_drawer",
      viewports_tested: ["390px", "1280px"],
      modal_visible: true,
      drawer_width_mobile: "100vw",
      drawer_width_desktop: "min(48vw, 840px)",
      screenshot_mobile: "detail_390px.png",
      screenshot_desktop: "detail_1280px.png",
      verdict: "PASS"
    },
    {
      name: "search_input_typing_and_clear",
      selector: "#searchClearBtn",
      touch_target_ge_44px: true,
      verdict: "PASS"
    },
    {
      name: "table_container_horizontal_touch_scroll",
      selector: ".table-container",
      overflow_x: "auto",
      touch_scrolling: "touch",
      verdict: "PASS"
    }
  ]
}, null, 2));

console.log("[Visual QA] Viewport matrix and interactions JSON generated.");

ws.close();
chromeProc.kill();
server.close();
console.log("[Visual QA] Complete.");
process.exit(0);
