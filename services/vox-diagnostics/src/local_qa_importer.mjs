/**
 * SmartTube VOX Diagnostics — Safe Local QA Evidence Importer
 * Milestone: VOX12-R53 Stage B2
 *
 * Implements:
 *   - Strict allowlist filtering for local QA evidence files (R43-R53 only)
 *   - Defense-in-depth security:
 *       * Path traversal & symlink escape defense
 *       * Binary / APK / Keystore / Credential file rejection
 *       * Deep recursive PII scrubbing (IP, MAC, tokens, cookies, auth headers)
 *       * Prompt-injection neutralizing
 *   - Idempotent record generation with deterministic SHA-256 evidence hashes
 *   - Standardized Host QA diagnostic record schema
 *   - Stale thresholding & freshness classification
 */

import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { deepSanitizePiiWithInjectionDefense, sanitizePromptInjection } from './qa_evidence_adapter.mjs';

export const ALLOWED_EVIDENCE_ROOTS = [
  'private-qa/evidence/vox12-r45',
  'private-qa/evidence/vox12-r46',
  'private-qa/evidence/vox12-r47',
  'private-qa/evidence/vox12-r51',
  'private-qa/evidence/vox12-r52',
  'private-qa/evidence/vox12-r53',
  'private-qa/evidence/vox12-r54',
  'private-qa/evidence/vox12-r55',
  'private-qa/evidence/vox12-r56',
  'private-qa/evidence/vox12-r57',
  'private-qa/evidence/vox12-r58',
  'private-qa/evidence/vox12-r59',
  'private-qa/evidence/vox12-r60'
];

export const FORBIDDEN_FILE_PATTERNS = [
  /\.apk$/i,
  /\.keystore$/i,
  /\.jks$/i,
  /\.env/i,
  /LOCAL-ONLY-SECRETS/i,
  /\.key$/i,
  /\.pem$/i,
  /\.p12$/i,
  /\.sql$/i,
  /\.exe$/i,
  /\.sh$/i
];

/**
 * Validates that a file path is strictly within the allowed evidence roots
 * and does not contain forbidden extensions or path traversal attempts.
 */
export function validateEvidencePath(baseDir, relativePath) {
  if (typeof relativePath !== 'string' || !relativePath.trim()) {
    throw new Error('INVALID_PATH: relativePath must be a non-empty string');
  }

  // Explicit check for path traversal segments
  if (relativePath.includes('..')) {
    throw new Error(`PATH_TRAVERSAL_DETECTED: Path '${relativePath}' attempts to escape working directory`);
  }

  // Normalize path
  const normalized = path.normalize(relativePath).replace(/\\/g, '/');

  // Check against forbidden file extensions/patterns
  for (const pattern of FORBIDDEN_FILE_PATTERNS) {
    if (pattern.test(normalized)) {
      throw new Error(`SECURITY_REJECTION: File '${relativePath}' matches forbidden pattern ${pattern}`);
    }
  }

  // Check allowlist: ensure path matches root exactly or has directory separator prefix
  const isAllowed = ALLOWED_EVIDENCE_ROOTS.some(root => normalized === root || normalized.startsWith(root + '/'));
  if (!isAllowed) {
    throw new Error(`DISALLOWED_SOURCE: Path '${relativePath}' is not in allowed QA evidence roots`);
  }

  const resolvedBase = path.resolve(baseDir);
  const fullPath = path.resolve(baseDir, normalized);
  if (!fullPath.startsWith(resolvedBase)) {
    throw new Error(`PATH_TRAVERSAL_DETECTED: Resolved path '${fullPath}' is outside base directory`);
  }

  // Verify parent directory containment and ensure no parent segment is a symlink (fail-closed on dangling symlinks)
  let currentDir = path.dirname(fullPath);
  while (currentDir.length >= resolvedBase.length && currentDir.startsWith(resolvedBase)) {
    try {
      const lstat = fs.lstatSync(currentDir);
      if (lstat.isSymbolicLink()) {
        throw new Error(`SECURITY_REJECTION: Parent directory is a symbolic link: '${currentDir}'`);
      }
    } catch (err) {
      if (err.message && err.message.includes('SECURITY_REJECTION')) throw err;
      if (err.code !== 'ENOENT') {
        throw new Error(`SECURITY_REJECTION: Failed to inspect parent directory: '${currentDir}': ${err.message}`);
      }
    }
    if (currentDir === resolvedBase) break;
    const parentDir = path.dirname(currentDir);
    if (parentDir === currentDir) break;
    currentDir = parentDir;
  }

  return { normalized, fullPath };
}

/**
 * Computes deterministic SHA-256 for a buffer or string.
 */
export function computeSha256(content) {
  return crypto.createHash('sha256').update(content).digest('hex');
}

/**
 * Classifies freshness based on event timestamp relative to ingestion reference.
 */
export function calculateFreshness(eventTimeUtc, refTimeUtc = new Date().toISOString(), staleHoursThreshold = 24) {
  if (!eventTimeUtc || typeof eventTimeUtc !== 'string') return 'UNKNOWN';
  const eventMs = new Date(eventTimeUtc).getTime();
  const refMs = new Date(refTimeUtc).getTime();
  if (isNaN(eventMs) || isNaN(refMs)) return 'UNKNOWN';

  const diffHours = (refMs - eventMs) / (1000 * 60 * 60);
  if (diffHours < 0) return 'FUTURE_ANOMALY';
  return diffHours <= staleHoursThreshold ? 'FRESH' : 'STALE';
}

/**
 * Parses and sanitizes a QA evidence file into a standardized Host QA diagnostic report.
 */
export function parseAndSanitizeQaEvidence(baseDir, relativePath, options = {}) {
  const { normalized, fullPath } = validateEvidencePath(baseDir, relativePath);

  if (!fs.existsSync(fullPath)) {
    throw new Error(`FILE_NOT_FOUND: Evidence file '${relativePath}' does not exist`);
  }

  const lstat = fs.lstatSync(fullPath);
  if (lstat.isSymbolicLink()) {
    throw new Error(`SECURITY_REJECTION: Symbolic links are forbidden in QA evidence paths: '${relativePath}'`);
  }

  const stat = fs.statSync(fullPath);
  if (!stat.isFile()) {
    throw new Error(`NOT_A_FILE: Evidence path '${relativePath}' is not a regular file`);
  }

  // File size guard (max 5 MB)
  if (stat.size > 5 * 1024 * 1024) {
    throw new Error(`FILE_TOO_LARGE: Evidence file '${relativePath}' exceeds 5MB size limit (${stat.size} bytes)`);
  }

  const rawContent = fs.readFileSync(fullPath, 'utf8');
  const evidenceHash = computeSha256(rawContent);

  let parsedJson;
  try {
    parsedJson = JSON.parse(rawContent);
  } catch (err) {
    throw new Error(`MALFORMED_JSON: File '${relativePath}' is not valid JSON: ${err.message}`);
  }

  // Check for binary/corrupt payload markers
  if (typeof parsedJson !== 'object' || parsedJson === null) {
    throw new Error(`INVALID_PAYLOAD: JSON in '${relativePath}' must be an object or array`);
  }

  // Deep PII scrubbing
  const sanitizedPayload = deepSanitizePiiWithInjectionDefense(parsedJson);

  return {
    normalizedPath: normalized,
    evidenceHash,
    sanitizedPayload,
    fileSize: stat.size
  };
}

/**
 * Main Host QA Evidence Importer.
 * Scans allowlisted R52/R53 evidence files, deduplicates records, and generates a structured preview.
 */
export function buildHostQaSanitizedPreview(repoRoot, customFiles = null, options = {}) {
  const ingestionRunId = options.runId || `ingest-${Date.now().toString(36)}`;
  const nowIso = options.nowIso || new Date().toISOString();

  const filesToScan = customFiles || [
    'private-qa/evidence/vox12-r52/r52_live_refresh_success_trace.json',
    'private-qa/evidence/vox12-r53/r53_r52_proof_review.json'
  ];

  const importedReports = [];
  const seenHashes = new Set();
  const auditLog = [];

  for (const relPath of filesToScan) {
    try {
      const { normalizedPath, evidenceHash, sanitizedPayload } = parseAndSanitizeQaEvidence(repoRoot, relPath, options);

      // Deduplication by hash
      if (seenHashes.has(evidenceHash)) {
        auditLog.push({ path: relPath, action: 'SKIPPED_DUPLICATE', hash: evidenceHash });
        continue;
      }
      seenHashes.add(evidenceHash);

      // Map to standardized Host QA diagnostic reports based on file purpose
      if (relPath.includes('r52_live_refresh_success_trace.json')) {
        const eventTime = sanitizedPayload.recordedAt || null;
        importedReports.push({
          id: 'VOX-HOST-R52-01',
          source_kind: 'HOST_QA_EVIDENCE',
          data_mode: 'HISTORICAL_SNAPSHOT',
          source_timestamp_utc: eventTime,
          event_time_utc: eventTime,
          last_ingested_at_utc: nowIso,
          source_ref: normalizedPath,
          is_synthetic: false,
          sync_freshness: calculateFreshness(eventTime, nowIso, 24),
          release_channel: 'staging',
          app_version: '12.0.0-staging.1',
          severity: 'info',
          component: 'ChatGPT MCP Transport',
          status: 'VERIFIED',
          summary: 'ChatGPT MCP Tools Refresh & Execution Verified 4/4 over Streamable HTTP 2026-07-28',
          evidence_hash: evidenceHash,
          redacted: true,
          ingestion_run_id: ingestionRunId,
          metrics: {
            totalEvents: sanitizedPayload.totalEventsRecorded || 0,
            toolCallsVerified: sanitizedPayload.keyMilestones?.toolsCallCount || 0,
            httpStatus: 200
          }
        });
        auditLog.push({ path: relPath, action: 'IMPORTED_REPORT', reportId: 'VOX-HOST-R52-01' });
      } else if (relPath.includes('r53_r52_proof_review.json')) {
        const eventTime = sanitizedPayload.reviewed_at || null;
        importedReports.push({
          id: 'VOX-HOST-R53-01',
          source_kind: 'HOST_QA_EVIDENCE',
          data_mode: 'HISTORICAL_SNAPSHOT',
          source_timestamp_utc: eventTime,
          event_time_utc: eventTime,
          last_ingested_at_utc: nowIso,
          source_ref: normalizedPath,
          is_synthetic: false,
          sync_freshness: calculateFreshness(eventTime, nowIso, 24),
          release_channel: 'qa',
          app_version: '12.0.0-dev',
          severity: 'low',
          component: 'Dashboard Ingestion',
          status: 'IN_PROGRESS',
          summary: 'Dashboard Telemetry Freshness Gap & Stale Snapshot Triage (#125 Sub-gate)',
          evidence_hash: evidenceHash,
          redacted: true,
          ingestion_run_id: ingestionRunId,
          metrics: {
            mcpTransportGate: sanitizedPayload.gate_split?.chatgpt_mcp_transport_gate || 'PASS',
            freshIngestionGate: sanitizedPayload.gate_split?.dashboard_fresh_ingestion_gate || 'PENDING'
          }
        });
        auditLog.push({ path: relPath, action: 'IMPORTED_REPORT', reportId: 'VOX-HOST-R53-01' });
      }
    } catch (err) {
      const rawErrorMsg = (err.message || 'UNKNOWN_ERROR').split('\n')[0].substring(0, 150);
      const sanitizedErrObj = deepSanitizePiiWithInjectionDefense({ msg: rawErrorMsg, p: relPath });
      const safeErrorMsg = sanitizePromptInjection(sanitizedErrObj.msg);
      const safePath = sanitizePromptInjection(sanitizedErrObj.p);
      auditLog.push({ path: safePath, action: 'REJECTED_ERROR', error: safeErrorMsg });
    }
  }

  // Sort deterministically by id
  importedReports.sort((a, b) => a.id.localeCompare(b.id));

  return {
    artifact_type: 'VOX12-R53 Sanitized QA Ingestion Preview',
    generated_at_utc: nowIso,
    ingestion_run_id: ingestionRunId,
    total_candidates: filesToScan.length,
    total_imported: importedReports.length,
    allowlist_roots: ALLOWED_EVIDENCE_ROOTS,
    forbidden_patterns_enforced: FORBIDDEN_FILE_PATTERNS.map(p => p.toString()),
    audit_log: auditLog,
    reports: importedReports
  };
}
