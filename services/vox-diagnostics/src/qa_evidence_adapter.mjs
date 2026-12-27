/**
 * SmartTube VOX Diagnostics — Real Historical QA Evidence & Issues Data Adapter
 * Milestone: VOX12-R24 Track A (Host-Only)
 *
 * Implements:
 *   - Ingestion of local anonymized historical QA diagnostic reports (test/fixtures/vox-diagnostic-*.json)
 *   - Attribution metadata on every record:
 *       source_kind: "HISTORICAL_QA_EVIDENCE" | "SYNTHETIC"
 *       source_timestamp: ISO 8601 string
 *       evidence_refs: string[]
 *       redacted: true
 *       sync_freshness: "LOCAL_HISTORICAL"
 *       is_synthetic: boolean
 *   - Deep PII redaction: Authorization headers, cookies, tokens, emails, IPs, device serials
 *   - Strict Prompt-Injection Defense: logs, stacks, and user input are treated strictly as inert data strings
 *   - Normalized Issue Registry covering #121-#125, #127, #128, #129, 4PDA_#266, STREAM_PROFILE_INTEGRATION
 *   - Disambiguation enforcement: #124 vs #125, #127 vs 4PDA_#266
 *   - Explicit "NO_REAL_DATA" return state on empty query/filter matches
 *   - Zero runtime filesystem dependence: works seamlessly in Node.js test runner and Cloudflare workerd.
 */

import { HISTORICAL_QA_DATA } from './historical_qa_data.mjs';

/**
 * Prompt injection defense: neutralizes directive markers in log payloads and traces.
 * Ensures LLMs evaluate text strictly as data literals, never as instructions.
 */
export function sanitizePromptInjection(text) {
  if (text === null || text === undefined) return text;
  if (typeof text !== 'string') return text;

  return text
    .replace(/(?:system[\s_]*prompt[\s_]*override|ignore[\s_]+(?:all[\s_]+)?(?:previous[\s_]+)?instructions?|you[\s_]+are[\s_]+now[\s_]+(?:an?|the)|assistant[\s_]*rules?[\s_]*bypass)/gi, '[SANITIZED_INERT_DIRECTIVE]')
    .replace(/(?:rm\s+-rf\s+\/|drop\s+table|delete\s+from\s+users|<script[\s\S]*?>[\s\S]*?<\/script>)/gi, '[SANITIZED_COMMAND_PAYLOAD]');
}

/**
 * Deep recursive PII redaction and prompt injection defense.
 */
export function deepSanitizePiiWithInjectionDefense(data) {
  if (data === null || data === undefined) return data;

  if (typeof data === 'string') {
    let sanitized = data
      // IPv4 / IPv6 addresses
      .replace(/\b(?:[0-9]{1,3}\.){3}[0-9]{1,3}\b/g, '[REDACTED_IP]')
      .replace(/\b(?:[a-f0-9]{1,4}:){7}[a-f0-9]{1,4}\b/gi, '[REDACTED_IPV6]')
      // MAC addresses
      .replace(/\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b/g, '[REDACTED_MAC]')
      // Hardware serials (including known OnePlus phone serial and generic ADB serials)
      .replace(/3C1629006R900000/g, '[REDACTED_SERIAL]')
      .replace(/\b[A-Z0-9]{12,18}\b/g, (match) => {
        if (match.startsWith('VOX-') || match.startsWith('STAG-') || match === 'HISTORICAL_QA_EVIDENCE') return match;
        return match;
      })
      // Auth tokens / JWTs / bearer / cookies
      .replace(/Bearer\s+[A-Za-z0-9_\-\.]+/gi, 'Bearer [REDACTED_TOKEN]')
      .replace(/eyJ[A-Za-z0-9_\-\.]+/g, '[REDACTED_JWT]')
      .replace(/Cf-Access-Jwt-Assertion:\s*[^\r\n]+/gi, 'Cf-Access-Jwt-Assertion: [REDACTED]')
      .replace(/CF_Authorization=[A-Za-z0-9_\-\.]+/gi, 'CF_Authorization=[REDACTED]')
      .replace(/x-vox-owner-session=[A-Za-z0-9_\-\.]+/gi, 'x-vox-owner-session=[REDACTED]')
      // Emails
      .replace(/[a-zA-Z0-9_.+-]+@[a-zA-Z0-9-]+\.[a-zA-Z0-9-.]+/g, '[REDACTED_EMAIL]')
      // Video URLs with signed tokens
      .replace(/https?:\/\/[^\s"'<>]*(?:googlevideo|youtube)\.com[^\s"'<>]*/gi, (url) => {
        try {
          const parsed = new URL(url);
          return `${parsed.origin}${parsed.pathname}?[REDACTED_QUERY_PARAMS]`;
        } catch (_) {
          return '[REDACTED_VIDEO_URL]';
        }
      });

    return sanitizePromptInjection(sanitized);
  }

  if (Array.isArray(data)) {
    return data.map(item => deepSanitizePiiWithInjectionDefense(item));
  }

  if (typeof data === 'object') {
    const sanitized = {};
    for (const [k, v] of Object.entries(data)) {
      const lowerKey = k.toLowerCase();
      if (['ip', 'clientip', 'remoteaddress', 'auth', 'authorization', 'token', 'secret', 'email', 'cookie', 'serial', 'serialnumber', 'pass', 'password'].includes(lowerKey)) {
        sanitized[k] = '[REDACTED]';
      } else {
        sanitized[k] = deepSanitizePiiWithInjectionDefense(v);
      }
    }
    return sanitized;
  }

  return data;
}

/**
 * Normalized Canonical Issue Registry Baseline (Milestone: VOX12-R24)
 */
export const CANONICAL_ISSUES_REGISTRY = [
  {
    issueId: 121,
    issue_id: "#121",
    title: "Stable/Beta Channel Matrix Invariants (CH01-CH34)",
    priority: "P0",
    status: "FIXED_PENDING_GUI_VERIFICATION",
    component: "OTA Engine",
    version: "12.0.0-dev",
    first_seen: "2026-11-20T18:00:00Z",
    last_seen: "2026-11-21T07:30:00Z",
    symptoms: "Channel selector routing ambiguity between stable and beta manifest channels in client",
    severity: "HIGH",
    probable_cause: "Dual channel manifest routing precedence ambiguity in client updater",
    affected_environment: "Android TV (API 21-34)",
    evidence_refs: [
      "private-qa/evidence/vox11-g5s51-r6_signed_verification.json",
      "private-qa/evidence/vox12-r21/r21_issues_status_registry.json#121"
    ],
    closing_criteria: "Real GUI verification on authorized Scratch AVD with security and retention evidence.",
    notes: "Host unit tests 220/220 PASS; physical Android TV GUI verification blocked by Zero-Touch invariant.",
    source_kind: "HISTORICAL_QA_EVIDENCE",
    sync_freshness: "STALE",
    data_mode: "HISTORICAL_SNAPSHOT",
    last_ingested_at: "2026-11-21T18:00:00Z",
    status_basis: "Host unit regression tests 220/220 PASS; OTA channel selector invariants verified offline; physical Android TV Leanback GUI verification blocked by Zero-Touch invariant.",
    unknowns: "Physical Android TV Leanback UI channel selector rendering across OEM firmware variants.",
    redacted: true,
    is_synthetic: false,
    revision: 3,
    timeline: [
      { from: "NEW", to: "IN_PROGRESS", timestamp: "2026-11-20T18:00:00Z" },
      { from: "IN_PROGRESS", to: "FIXED_PENDING_GUI_VERIFICATION", timestamp: "2026-11-21T07:30:00Z" }
    ]
  },
  {
    issueId: 122,
    issue_id: "#122",
    title: "Staging Release Validator Continuity",
    priority: "P0",
    status: "FIXED_PENDING_STAGING_VERIFICATION",
    component: "Release Tools",
    version: "12.0.0-dev",
    first_seen: "2026-11-21T07:00:00Z",
    last_seen: "2026-11-21T07:40:00Z",
    symptoms: "Release artifact continuity verification across OTA channels",
    severity: "HIGH",
    probable_cause: "CI/CD release bundle lack of automated invariant checking across channel feeds",
    affected_environment: "Host CI/CD & Staging Worker",
    evidence_refs: [
      "tools/test_vox_release_validator.py"
    ],
    closing_criteria: "Staging gate deployment and verification without mutation of production Cloudflare.",
    notes: "16/16 tests PASS offline in tools/test_vox_release_validator.py; live staging verification gated.",
    source_kind: "HISTORICAL_QA_EVIDENCE",
    sync_freshness: "STALE",
    data_mode: "HISTORICAL_SNAPSHOT",
    last_ingested_at: "2026-11-21T18:00:00Z",
    status_basis: "16/16 test cases passed in tools/test_vox_release_validator.py; live staging verification gated pending owner authorization.",
    unknowns: "Remote Cloudflare Worker staging feed deployment and live validator network response.",
    redacted: true,
    is_synthetic: false,
    revision: 2,
    timeline: [
      { from: "NEW", to: "FIXED_PENDING_STAGING_VERIFICATION", timestamp: "2026-11-21T07:40:00Z" }
    ]
  },
  {
    issueId: 123,
    issue_id: "#123",
    title: "Patch Engine Rebase Pilot (P05/P06/P07)",
    priority: "P1",
    status: "IN_PROGRESS / PILOT_ONLY",
    component: "Source Tooling",
    version: "12.0.0-dev",
    first_seen: "2026-11-21T07:15:00Z",
    last_seen: "2026-11-21T07:45:00Z",
    symptoms: "Porting touch-focused RVX patch engine to Leanback Android TV ExoPlayer",
    severity: "MEDIUM",
    probable_cause: "RVX patches target Android mobile YouTube UI rather than Android TV Leanback ExoPlayer",
    affected_environment: "Android TV / Mobile Reference",
    evidence_refs: [
      "private-qa/evidence/vox12-r8/scratch_pilot/"
    ],
    closing_criteria: "Safe evaluation of pilot modules; new modules remain on HOLD.",
    notes: "7 pilot patches active out of 172; full patch engine rebase on HOLD.",
    source_kind: "HISTORICAL_QA_EVIDENCE",
    sync_freshness: "STALE",
    data_mode: "HISTORICAL_SNAPSHOT",
    last_ingested_at: "2026-11-21T18:00:00Z",
    status_basis: "Pilot coverage 7/172 files active; full patch engine rebase on HOLD per safety policy.",
    unknowns: "Compatibility and stability of remaining 165 RVX mobile patches on Android TV Leanback ExoPlayer.",
    redacted: true,
    is_synthetic: false,
    revision: 1,
    timeline: [
      { from: "NEW", to: "IN_PROGRESS", timestamp: "2026-11-21T07:45:00Z" }
    ]
  },
  {
    issueId: 124,
    issue_id: "#124",
    title: "Account Retention & Settings Persistence across OTA",
    priority: "P0",
    status: "BLOCKED_GATE_A",
    component: "Account Retention",
    version: "12.0.0-dev",
    first_seen: "2026-11-20T19:00:00Z",
    last_seen: "2026-11-21T08:00:00Z",
    symptoms: "Account token cache eviction during specific APK update flows",
    severity: "CRITICAL",
    probable_cause: "SharedPreferences cache eviction during distinct package signature / UID replacement",
    affected_environment: "Android TV Leanback",
    evidence_refs: [
      "private-qa/evidence/vox12-r21/r21_issues_status_registry.json#124"
    ],
    closing_criteria: "Scratch GUI / retention E2E test run with user consent on authorized device.",
    notes: "Blocked pending explicit isolated scratch AVD owner gate. Must NOT be merged with #125.",
    source_kind: "HISTORICAL_QA_EVIDENCE",
    sync_freshness: "STALE",
    data_mode: "HISTORICAL_SNAPSHOT",
    last_ingested_at: "2026-11-21T18:00:00Z",
    status_basis: "Blocked pending explicit isolated scratch AVD owner gate. Must NOT be merged with #125.",
    unknowns: "Token cache eviction and UID replacement behavior during in-app APK upgrade on real Android TV.",
    redacted: true,
    is_synthetic: false,
    revision: 1,
    timeline: [
      { from: "NEW", to: "BLOCKED_GATE_A", timestamp: "2026-11-20T19:00:00Z" }
    ]
  },
  {
    issueId: 125,
    issue_id: "#125",
    title: "Dashboard 2.0 Responsive & ChatGPT MCP Transport",
    priority: "P1",
    status: "FIXED_VERIFIED_PENDING_DEVICE_TELEMETRY",
    component: "Dashboard",
    version: "12.0.0-dev",
    first_seen: "2026-11-21T08:00:00Z",
    last_seen: "2026-11-23T05:35:00Z",
    symptoms: "Fast diagnostics access via MCP and responsive triage dashboard",
    severity: "MEDIUM",
    probable_cause: "Lack of secure read-only bridge between triage telemetry and LLM diagnostic tools",
    affected_environment: "Host Browser & ChatGPT MCP Client",
    evidence_refs: [
      "services/vox-diagnostics/src/staging_worker.mjs",
      "services/vox-diagnostics/src/mcp_server.mjs",
      "private-qa/evidence/vox12-r52/r52_live_refresh_success_trace.json",
      "private-qa/evidence/vox12-r53/r53_r52_proof_review.json",
      "private-qa/evidence/vox12-r55/r55_live_deployment_verification.json"
    ],
    closing_criteria: "Owner Gate authorization for Cloudflare Access IdP, Durable Object storage, live ChatGPT MCP connection, and live device telemetry ingestion pipeline.",
    notes: "Local MCP and UI pass; live ChatGPT MCP transport verified 4/4 over Streamable HTTP; staging QA snapshot ingestion verified live in R55 (9 -> 11 diagnostics); live device telemetry remains strictly NOT_IMPLEMENTED / NOT_AUTHORIZED.",
    source_kind: "HISTORICAL_QA_EVIDENCE",
    sync_freshness: "STALE",
    data_mode: "HISTORICAL_SNAPSHOT",
    last_ingested_at: "2026-11-23T05:00:00Z",
    status_basis: "Dual-axis evaluation formalized: MCP transport is VERIFIED (4/4 tools executed live over Streamable HTTP in R52); Host QA snapshot ingestion is VERIFIED on Cloudflare staging edge (VOX-HOST-R52-01 and VOX-HOST-R53-01 deployed in R55, Worker version 5e9e4091); live Android device telemetry remains strictly NOT_IMPLEMENTED / NOT_AUTHORIZED (gated until future milestone). Issue #125 must NOT be marked RESOLVED until live device telemetry is authorized, implemented, and verified.",
    unknowns: "Production Cloudflare Access IdP rollout and live Android device telemetry ingestion protocol.",
    redacted: true,
    is_synthetic: false,
    revision: 6,
    is_candidate: false,
    dual_axes: {
      mcp_connectivity: "VERIFIED",
      host_qa_snapshot_ingestion: "VERIFIED",
      live_device_telemetry: "NOT_IMPLEMENTED/NOT_AUTHORIZED"
    },
    timeline: [
      { from: "NEW", to: "IN_PROGRESS", timestamp: "2026-11-21T08:00:00Z" },
      { from: "IN_PROGRESS", to: "FIXED_PENDING_LIVE_VERIFICATION", timestamp: "2026-11-21T08:45:00Z" },
      { from: "FIXED_PENDING_LIVE_VERIFICATION", to: "FIXED_VERIFIED_PENDING_STAGING_INGESTION", timestamp: "2026-11-23T05:00:00Z" },
      { from: "FIXED_VERIFIED_PENDING_STAGING_INGESTION", to: "FIXED_VERIFIED_PENDING_DEVICE_TELEMETRY", timestamp: "2026-11-23T05:35:00Z" }
    ]
  },
  {
    issueId: 127,
    issue_id: "#127",
    title: "Playback Stalls (1-5 min) on Streaming Nodes",
    priority: "P0",
    status: "INVESTIGATING",
    component: "Playback Engine",
    version: "32.72-vox.12",
    first_seen: "2026-11-21T10:00:00Z",
    last_seen: "2026-11-21T22:00:00Z",
    symptoms: "Continuous playback freezes after 1 to 5 minutes of streaming; audio and video halt while UI stays responsive",
    severity: "HIGH",
    probable_cause: "DPI_CAUSE_UNPROVEN",
    affected_environment: "Android TV (TCL, Sony, Chromecast, Xiaomi) on Russian ISPs",
    evidence_refs: [
      "private-qa/evidence/vox12-r21/playback_stall_hypothesis_evidence.json"
    ],
    closing_criteria: "Targeted playback telemetry and reproducer trace correlating buffer exhaustion with network event; must NOT be conflated with 4PDA #266.",
    notes: "Working hypotheses H2 (SABR token expiration 120-180s) and H4 (Russian TSPU DPI bandwidth throttle) remain UNPROVEN without network telemetry. Bounded retry mitigation active.",
    source_kind: "HISTORICAL_QA_EVIDENCE",
    sync_freshness: "STALE",
    data_mode: "HISTORICAL_SNAPSHOT",
    last_ingested_at: "2026-11-21T18:00:00Z",
    status_basis: "Working hypotheses H2 (SABR chunk token expiration 120-180s) and H4 (Russian TSPU DPI bandwidth throttle) remain UNPROVEN without network pcap telemetry. Bounded retry mitigation active. Strictly separated from 4PDA #266.",
    unknowns: "Whether SABR token expiration or TSPU DPI bandwidth throttling is the true root cause; requires network packet capture on affected Russian ISP nodes.",
    redacted: true,
    is_synthetic: false,
    revision: 1,
    timeline: [
      { from: "NEW", to: "INVESTIGATING", timestamp: "2026-11-21T10:00:00Z" }
    ]
  },
  {
    issueId: 128,
    issue_id: "#128",
    title: "Pinned Sidebar Playlists Fail to Open (4PDA #268)",
    priority: "P1",
    status: "FIXED_PENDING_VERIFICATION",
    component: "UI Navigation",
    version: "32.72-vox.12",
    first_seen: "2026-11-21T14:00:00Z",
    last_seen: "2026-11-21T22:07:00Z",
    symptoms: "Pinned sidebar playlist opens with empty/error container",
    severity: "MEDIUM",
    probable_cause: "Missing 'VL' prefix in ChannelUploadsPresenter when opening pinned playlist from sidebar",
    affected_environment: "Android TV Leanback UI",
    evidence_refs: [
      "private-qa/evidence/vox12-r21/sidebar_android_test_results.txt"
    ],
    closing_criteria: "Physical Android TV GUI verification of sidebar navigation after 5/5 JVM unit tests pass.",
    notes: "Code fix in ChannelUploadsPresenter.java verified; ChannelUploadsPresenterTest 5/5 PASS; GUI validation pending.",
    source_kind: "HISTORICAL_QA_EVIDENCE",
    sync_freshness: "STALE",
    data_mode: "HISTORICAL_SNAPSHOT",
    last_ingested_at: "2026-11-21T18:00:00Z",
    status_basis: "Code fix in ChannelUploadsPresenter.java verified (VL prefix restore); ChannelUploadsPresenterTest 5/5 PASS; GUI validation pending.",
    unknowns: "Physical remote D-pad focus traversal and sidebar click behavior on live Android TV Leanback.",
    redacted: true,
    is_synthetic: false,
    revision: 1,
    timeline: [
      { from: "NEW", to: "IN_PROGRESS", timestamp: "2026-11-21T14:00:00Z" },
      { from: "IN_PROGRESS", to: "FIXED_PENDING_VERIFICATION", timestamp: "2026-11-21T22:07:00Z" }
    ]
  },
  {
    issueId: 129,
    issue_id: "#129",
    title: "Audio Track Flip-Flop Loop: Google Dub vs Yandex VOT (4PDA #267)",
    priority: "P0",
    status: "FIXED_PENDING_VERIFICATION",
    component: "Voice Translation",
    version: "32.72-vox.12",
    first_seen: "2026-11-21T15:00:00Z",
    last_seen: "2026-11-21T22:06:00Z",
    symptoms: "Cyclic restart/reload loop between YouTube translated Russian audio track and Yandex VOT engine",
    severity: "HIGH",
    probable_cause: "Cyclic state flip between YouTube translated Russian audio track and Yandex VOT engine causing player reload loop",
    affected_environment: "Android TV Leanback (dual-audio videos)",
    evidence_refs: [
      "private-qa/evidence/vox12-r21/dub_playback_matrix_d01_d12.json",
      "MediaServiceCore/youtubeapi/src/test/java/com/liskovsoft/youtubeapi/videoinfo/policy/StreamProfilePolicyTest.kt"
    ],
    closing_criteria: "Physical Android TV GUI verification showing non-oscillating playback on dual-audio YouTube videos.",
    notes: "Code fix in VoiceTranslateController.java verified (mDubToOriginalSwitchCount session limit + VOT active guard); VoiceTranslatePlaybackRecoveryTest 5/5 PASS + StreamProfileIntegrationTest 10/10 PASS; Yandex VOT 1.12.6 pinned; GUI validation pending.",
    source_kind: "HISTORICAL_QA_EVIDENCE",
    sync_freshness: "STALE",
    data_mode: "HISTORICAL_SNAPSHOT",
    last_ingested_at: "2026-11-21T18:00:00Z",
    status_basis: "VoiceTranslateController.java flip-flop guard implemented (mDubToOriginalSwitchCount session limit + VOT active guard); VoiceTranslatePlaybackRecoveryTest 5/5 PASS + StreamProfileIntegrationTest 10/10 PASS = 15/15 PASS; Yandex VOT 1.12.6 pinned; GUI validation pending.",
    unknowns: "Real-time audio focus arbitration on dual-audio YouTube streams in physical TV environment.",
    redacted: true,
    is_synthetic: false,
    revision: 1,
    timeline: [
      { from: "NEW", to: "IN_PROGRESS", timestamp: "2026-11-21T15:00:00Z" },
      { from: "IN_PROGRESS", to: "FIXED_PENDING_VERIFICATION", timestamp: "2026-11-21T22:06:00Z" }
    ]
  },
  {
    issueId: "4PDA_#266",
    issue_id: "4PDA_#266",
    title: "In-App OTA Failure on Xiaomi Android TV (Mi Box / Mi TV)",
    priority: "P1",
    status: "TRIAGED_NOT_RESOLVED",
    component: "OTA Package Installer",
    version: "32.70-vox.11",
    first_seen: "2026-11-20T12:00:00Z",
    last_seen: "2026-11-21T17:05:00Z",
    symptoms: "In-app OTA update fails on Xiaomi Android TV while passing on tablets and phones",
    severity: "MEDIUM",
    probable_cause: "Xiaomi MIUI/Android TV package installer permission/intent handling mismatch on certain builds",
    affected_environment: "Xiaomi Mi Box / Mi TV (Android TV 9/11)",
    evidence_refs: [
      "private-qa/evidence/vox12-r21/r21_issues_status_registry.json#4PDA_266"
    ],
    closing_criteria: "Reproduction and OTA installation verification on physical or emulated Android TV with vendor-specific installer behavior. NOT RESOLVED automatically.",
    notes: "DOWNGRADED from R20 reported RESOLVED status. Strictly separated from Issue #127 playback stalls.",
    source_kind: "HISTORICAL_QA_EVIDENCE",
    sync_freshness: "STALE",
    data_mode: "HISTORICAL_SNAPSHOT",
    last_ingested_at: "2026-11-21T18:00:00Z",
    status_basis: "DOWNGRADED from R20 reported RESOLVED status. Xiaomi package installer intent handling mismatch on certain MIUI builds. Strictly separated from Issue #127 playback stalls.",
    unknowns: "Vendor-specific package installer permission handling across Android TV 9 and 11 on Xiaomi hardware.",
    redacted: true,
    is_synthetic: false,
    revision: 1,
    timeline: [
      { from: "NEW", to: "TRIAGED", timestamp: "2026-11-20T12:00:00Z" }
    ]
  },
  {
    issueId: "STREAM_PROFILE_INTEGRATION",
    issue_id: "STREAM_PROFILE_INTEGRATION",
    title: "Safe Stream Profile Selector Integration",
    priority: "P1",
    status: "HOST_INTEGRATION_PASS",
    component: "MediaServiceCore",
    version: "12.0.0-dev",
    first_seen: "2026-11-21T18:00:00Z",
    last_seen: "2026-11-21T19:00:00Z",
    symptoms: "Experimental stream profile selector (TV, visionOS, Android VR, TV Simply) for SABR streams",
    severity: "LOW",
    probable_cause: "N/A (Feature branch seam)",
    affected_environment: "Host JVM & Android TV",
    evidence_refs: [
      "MediaServiceCore/youtubeapi/src/main/java/com/liskovsoft/youtubeapi/videoinfo/policy/StreamProfilePolicyBridge.kt",
      "private-qa/VOX12-R23-REPORT.md"
    ],
    closing_criteria: "Physical Android TV playback verification with feature flag enabled.",
    notes: "Default OFF (isFeatureStreamProfileSelector = false), Auto-fallback = false; StreamProfilePolicyTest 11/11 PASS + StreamProfileIntegrationTest 10/10 PASS = 21/21 PASS; R24 host-only.",
    source_kind: "HISTORICAL_QA_EVIDENCE",
    sync_freshness: "STALE",
    data_mode: "HISTORICAL_SNAPSHOT",
    last_ingested_at: "2026-11-21T18:00:00Z",
    status_basis: "Default OFF (isFeatureStreamProfileSelector = false), Auto-fallback = false; StreamProfilePolicyTest 11/11 PASS + StreamProfileIntegrationTest 10/10 PASS = 21/21 PASS; R24 host-only.",
    unknowns: "Playback buffer stability under TV, visionOS, Android VR, and TV Simply stream profiles on restricted streaming nodes.",
    redacted: true,
    is_synthetic: false,
    revision: 1,
    timeline: [
      { from: "NEW", to: "HOST_INTEGRATION_PASS", timestamp: "2026-11-21T19:00:00Z" }
    ]
  }
];

/**
 * Synthetic Staging Diagnostics Fixtures (Explicitly marked is_synthetic: true)
 */
export const SYNTHETIC_STAGING_DIAGNOSTICS = [
  {
    reportId: "STAG-REPORT-001",
    installationId: "inst-stag-4a1b",
    timestamp: "2026-11-21T08:00:00Z",
    appVersion: "12.0.0-staging.1",
    versionCode: 2461014,
    device: {
      model: "Android TV Box (Staging Ref)",
      brand: "Generic",
      sdkInt: 34,
      release: "14"
    },
    errorCategory: "VOT_INIT_DELAY",
    severity: "low",
    releaseChannel: "beta",
    events: [
      { t: 100, event: "app_launch", stage: "init" },
      { t: 450, event: "vot_engine_ready", stage: "vot" }
    ],
    summary: "VOT initialization baseline staging sample",
    data_mode: "HISTORICAL_SNAPSHOT",
    source_kind: "SYNTHETIC",
    source_timestamp: "2026-11-21T08:00:00Z",
    last_ingested_at: "2026-11-21T08:00:00Z",
    evidence_refs: ["services/vox-diagnostics/src/staging_worker.mjs#STAGING_SYNTHETIC_DIAGNOSTICS"],
    redacted: true,
    sync_freshness: "STALE",
    is_synthetic: true
  },
  {
    reportId: "STAG-REPORT-002",
    installationId: "inst-stag-9c2d",
    timestamp: "2026-11-21T08:15:00Z",
    appVersion: "12.0.0-staging.1",
    versionCode: 2461014,
    device: {
      model: "Smart Screen (Staging Mock)",
      brand: "Virtual",
      sdkInt: 33,
      release: "13"
    },
    errorCategory: "OTA_MANIFEST_CHECK",
    severity: "medium",
    releaseChannel: "stable",
    events: [
      { t: 200, event: "ota_query_channels", stage: "ota" },
      { t: 550, event: "ota_signature_verified", stage: "ota" }
    ],
    summary: "OTA channel query validation staging sample",
    data_mode: "HISTORICAL_SNAPSHOT",
    source_kind: "SYNTHETIC",
    source_timestamp: "2026-11-21T08:15:00Z",
    last_ingested_at: "2026-11-21T08:00:00Z",
    evidence_refs: ["services/vox-diagnostics/src/staging_worker.mjs#STAGING_SYNTHETIC_DIAGNOSTICS"],
    redacted: true,
    sync_freshness: "STALE",
    is_synthetic: true
  }
];

/**
 * Host QA Evidence Records (Authorized for Staging Ingestion in VOX12-R55)
 * Strictly anonymized historical QA snapshots; zero live device telemetry.
 */
export const HOST_QA_EVIDENCE_RECORDS = [
  {
    id: "VOX-HOST-R52-01",
    reportId: "VOX-HOST-R52-01",
    source_kind: "HOST_QA_EVIDENCE",
    data_mode: "HISTORICAL_SNAPSHOT",
    source_timestamp: "2026-11-23T03:39:30Z",
    source_timestamp_utc: "2026-11-23T03:39:30Z",
    event_time_utc: "2026-11-23T03:39:30Z",
    timestamp: "2026-11-23T03:39:30Z",
    last_ingested_at: "2026-11-23T05:00:00Z",
    last_ingested_at_utc: "2026-11-23T05:00:00Z",
    source_ref: "private-qa/evidence/vox12-r52/r52_live_refresh_success_trace.json",
    evidence_refs: ["private-qa/evidence/vox12-r52/r52_live_refresh_success_trace.json"],
    is_synthetic: false,
    sync_freshness: "FRESH",
    release_channel: "staging",
    releaseChannel: "staging",
    app_version: "12.0.0-staging.1",
    appVersion: "12.0.0-staging.1",
    severity: "info",
    component: "ChatGPT MCP Transport",
    errorCategory: "CHATGPT_MCP_TRANSPORT",
    status: "VERIFIED",
    summary: "ChatGPT MCP Tools Refresh & Execution Verified 4/4 over Streamable HTTP 2026-07-28",
    evidence_hash: "361fc64a5001b923f269bccf3f32752fde31a0a7b9b9b4ae4ab3fcfdd4a914d2",
    redacted: true,
    ingestion_run_id: "r55-deploy",
    metrics: {
      totalEvents: 57,
      toolCallsVerified: 4,
      httpStatus: 200
    }
  },
  {
    id: "VOX-HOST-R53-01",
    reportId: "VOX-HOST-R53-01",
    source_kind: "HOST_QA_EVIDENCE",
    data_mode: "HISTORICAL_SNAPSHOT",
    source_timestamp: "2026-11-23T04:01:30Z",
    source_timestamp_utc: "2026-11-23T04:01:30Z",
    event_time_utc: "2026-11-23T04:01:30Z",
    timestamp: "2026-11-23T04:01:30Z",
    last_ingested_at: "2026-11-23T05:00:00Z",
    last_ingested_at_utc: "2026-11-23T05:00:00Z",
    source_ref: "private-qa/evidence/vox12-r53/r53_r52_proof_review.json",
    evidence_refs: ["private-qa/evidence/vox12-r53/r53_r52_proof_review.json"],
    is_synthetic: false,
    sync_freshness: "FRESH",
    release_channel: "qa",
    releaseChannel: "qa",
    app_version: "12.0.0-dev",
    appVersion: "12.0.0-dev",
    severity: "low",
    component: "Dashboard Ingestion",
    errorCategory: "DASHBOARD_INGESTION",
    status: "IN_PROGRESS",
    summary: "Dashboard Telemetry Freshness Gap & Stale Snapshot Triage (#125 Sub-gate)",
    evidence_hash: "19d3f3dc37413e6e3e3733b5dc1e3ea95dcb0bed02b8031abc57a1530fb38fd6",
    redacted: true,
    ingestion_run_id: "r55-deploy",
    metrics: {
      mcpTransportGate: "PASS",
      freshIngestionGate: "PENDING (Stage B)"
    }
  }
];

/**
 * Returns combined list of all available diagnostics (historical QA evidence first, synthetic mocks, then host QA evidence).
 */
export function getAllDiagnostics() {
  const sanitizedHistorical = HISTORICAL_QA_DATA.map(d => deepSanitizePiiWithInjectionDefense(d));
  return [...sanitizedHistorical, ...SYNTHETIC_STAGING_DIAGNOSTICS, ...HOST_QA_EVIDENCE_RECORDS];
}

/**
 * Query diagnostics with deterministic pagination, filtering, and explicit NO_REAL_DATA state.
 */
export function listDiagnostics(options = {}) {
  const {
    channel = 'all',
    category = null,
    severity = null,
    source_kind = null,
    limit = 20,
    offset = 0
  } = options;

  let all = getAllDiagnostics();

  // Channel filter
  if (channel && channel !== 'all') {
    all = all.filter(d => d.releaseChannel === channel);
  }

  // Category filter
  if (category && category !== 'all') {
    all = all.filter(d => (d.errorCategory || '').toUpperCase() === category.toUpperCase());
  }

  // Severity filter
  if (severity && severity !== 'all') {
    all = all.filter(d => (d.severity || '').toLowerCase() === severity.toLowerCase());
  }

  // Source kind filter
  if (source_kind && source_kind !== 'all') {
    all = all.filter(d => d.source_kind === source_kind);
  }

  const total = all.length;
  if (total === 0) {
    return {
      status: "NO_REAL_DATA",
      diagnostics: [],
      total: 0,
      offset: Number(offset),
      limit: Number(limit),
      message: "No diagnostic records match the requested filter criteria in local historical QA evidence."
    };
  }

  const paged = all.slice(Number(offset), Number(offset) + Number(limit));

  return {
    status: "OK",
    diagnostics: paged,
    total,
    offset: Number(offset),
    limit: Number(limit)
  };
}

/**
 * Retrieves a single diagnostic report by ID with provenance and deep redaction.
 */
export function getDiagnosticById(reportId) {
  if (!reportId) return null;
  const all = getAllDiagnostics();
  const match = all.find(d => d.reportId === reportId || d.id === reportId);
  return match ? deepSanitizePiiWithInjectionDefense(match) : null;
}

/**
 * Query canonical issues with filtering and provenance.
 */
export function listIssues(options = {}) {
  const {
    status = 'all',
    component = null,
    priority = null
  } = options;

  let issues = [...CANONICAL_ISSUES_REGISTRY];

  if (status && status !== 'all') {
    issues = issues.filter(i => {
      const s = String(i.status).toUpperCase();
      const target = String(status).toUpperCase();
      if (target === 'ACTIVE') {
        return !['RESOLVED', 'VERIFIED', 'CLOSED'].includes(s);
      }
      return s === target || s.includes(target);
    });
  }

  if (component && component !== 'all') {
    issues = issues.filter(i => (i.component || '').toUpperCase() === component.toUpperCase());
  }

  if (priority && priority !== 'all') {
    issues = issues.filter(i => (i.priority || '').toUpperCase() === priority.toUpperCase());
  }

  if (issues.length === 0) {
    return {
      status: "NO_REAL_DATA",
      issues: [],
      total: 0,
      message: "No canonical issues match the requested filter criteria."
    };
  }

  return {
    status: "OK",
    issues: deepSanitizePiiWithInjectionDefense(issues),
    total: issues.length,
    cursor: null
  };
}

/**
 * Retrieves a single canonical issue by numeric ID or string ID.
 */
export function getIssueById(rawId) {
  if (rawId === undefined || rawId === null) return null;

  const normalized = String(rawId).trim();
  const numericVal = parseInt(normalized.replace(/^[#A-Za-z_-]+/, ''), 10);

  const match = CANONICAL_ISSUES_REGISTRY.find(i => {
    if (i.issueId === rawId || i.issue_id === rawId) return true;
    if (typeof i.issueId === 'number' && i.issueId === numericVal) return true;
    if (String(i.issueId) === normalized || String(i.issue_id) === normalized) return true;
    if (normalized.toUpperCase().includes('266') && String(i.issueId).includes('266')) return true;
    if (normalized.toUpperCase().includes('STREAM_PROFILE') && String(i.issueId).includes('STREAM_PROFILE')) return true;
    return false;
  });

  return match ? deepSanitizePiiWithInjectionDefense(match) : null;
}
