/**
 * SmartTube VOX Diagnostics — Host QA Log Reader & Scanner
 * Milestone: VOX12-R59 (Host-Only, Zero Device, Zero Deploy)
 *
 * Implements:
 *   - Manual one-shot scan of authorized local QA evidence sources
 *   - Reuses defense-in-depth from local_qa_importer.mjs:
 *       * Path traversal defense (no '../')
 *       * Allowlist root enforcement
 *       * Forbidden pattern / extension rejection (.apk, .jks, .env, .sql, etc.)
 *       * Symbolic link rejection
 *       * 5MB file size limit
 *       * Deep recursive PII scrubbing (IP, MAC, tokens, cookies, auth headers)
 *       * Prompt injection neutralization
 *   - Evidence Classification:
 *       * 'NO_NEW_EVIDENCE': When no new files beyond baseline exist
 *       * 'NEW_HOST_QA': New valid Host QA evidence files (e.g. R58 verification artifacts)
 *       * 'HISTORICAL_SNAPSHOT': Pre-existing ingested snapshots (R52, R53, historical QA)
 *       * 'SYNTHETIC': Synthetic fixtures
 *       * STRICT PROHIBITION: Zero marking of Host QA as 'LIVE_DEVICE'
 *   - Accurate age distinction:
 *       * source_event_age_sec vs ingestion_age_sec
 *       * sync_freshness (FRESH if <= 24h, else STALE)
 *   - Replay-dedup by source_ref + SHA-256 with deterministic ordering
 */

import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import {
  validateEvidencePath,
  computeSha256,
  calculateFreshness,
  ALLOWED_EVIDENCE_ROOTS,
  FORBIDDEN_FILE_PATTERNS
} from './local_qa_importer.mjs';
import { deepSanitizePiiWithInjectionDefense } from './qa_evidence_adapter.mjs';

// Previously ingested canonical reports (from R52/R53 staging deployment)
export const INGESTED_BASELINE_RECORDS = new Set([
  'private-qa/evidence/vox12-r52/r52_live_refresh_success_trace.json',
  'private-qa/evidence/vox12-r53/r53_r52_proof_review.json'
]);

/**
 * Scans an individual evidence file with full security validation,
 * PII sanitization, age calculation, and classification.
 */
export function scanEvidenceFile(baseDir, relativePath, options = {}) {
  const nowIso = options.nowIso || new Date().toISOString();
  const nowMs = new Date(nowIso).getTime();

  // 1. Path and allowlist validation
  const { normalized, fullPath } = validateEvidencePath(baseDir, relativePath);

  // 2. File system checks
  if (!fs.existsSync(fullPath)) {
    throw new Error(`FILE_NOT_FOUND: Evidence file '${relativePath}' does not exist`);
  }

  const lstat = fs.lstatSync(fullPath);
  if (lstat.isSymbolicLink()) {
    throw new Error(`SECURITY_REJECTION: Symbolic links are forbidden: '${relativePath}'`);
  }

  const stat = fs.statSync(fullPath);
  if (!stat.isFile()) {
    throw new Error(`NOT_A_FILE: Evidence path '${relativePath}' is not a regular file`);
  }

  if (stat.size > 5 * 1024 * 1024) {
    throw new Error(`FILE_TOO_LARGE: Evidence file '${relativePath}' exceeds 5MB size limit (${stat.size} bytes)`);
  }

  // 3. Read and compute SHA-256
  const rawContent = fs.readFileSync(fullPath, 'utf8');
  const evidenceHash = computeSha256(rawContent);

  // 4. Content Parsing (JSON vs Markdown/Text)
  let parsedPayload = null;
  let isJson = false;
  let sourceTimestamp = null;

  try {
    parsedPayload = JSON.parse(rawContent);
    isJson = true;
  } catch {
    // Markdown or plain text evidence
    parsedPayload = { rawText: rawContent };
    isJson = false;
  }

  // Deep PII scrubbing
  const sanitized = deepSanitizePiiWithInjectionDefense(parsedPayload);

  // Extract source event timestamp
  if (isJson) {
    sourceTimestamp = sanitized.verified_at_utc ||
                      sanitized.generated_at_utc ||
                      sanitized.recordedAt ||
                      sanitized.reviewed_at ||
                      sanitized.timestamp ||
                      sanitized.event_time_utc ||
                      null;
  }

  if (!sourceTimestamp) {
    // Extract timestamp from markdown header if present
    const dateMatch = rawContent.match(/\*\*Date:\*\*\s*([0-9]{4}-[0-9]{2}-[0-9]{2}(?:T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]+)?Z?)?)/i);
    if (dateMatch) {
      sourceTimestamp = dateMatch[1].includes('T') ? dateMatch[1] : `${dateMatch[1]}T00:00:00Z`;
    } else {
      sourceTimestamp = stat.mtime.toISOString();
    }
  }

  const sourceMs = new Date(sourceTimestamp).getTime();
  const sourceEventAgeSec = !isNaN(sourceMs) ? Math.max(0, Math.floor((nowMs - sourceMs) / 1000)) : 0;
  const ingestionAgeSec = 0; // Freshly scanned in current one-shot run

  // 5. Classification
  let sourceKind = 'HOST_QA_EVIDENCE';
  let dataMode = 'HISTORICAL_SNAPSHOT';
  let classification = 'NEW_HOST_QA';

  if (INGESTED_BASELINE_RECORDS.has(normalized)) {
    classification = 'ALREADY_INGESTED';
  } else if (normalized.includes('synthetic')) {
    sourceKind = 'SYNTHETIC';
    classification = 'SYNTHETIC';
  } else if (normalized.includes('future_device_telemetry_contract.json')) {
    dataMode = 'OFFLINE_SPECIFICATION_ONLY';
    classification = 'NEW_HOST_QA';
  }

  // Freshness calculation (threshold 24h)
  const syncFreshness = calculateFreshness(sourceTimestamp, nowIso, 24);

  return {
    source_ref: normalized,
    source_kind: sourceKind,
    data_mode: dataMode,
    classification,
    source_timestamp_utc: sourceTimestamp,
    last_ingested_at_utc: nowIso,
    source_event_age_sec: sourceEventAgeSec,
    ingestion_age_sec: ingestionAgeSec,
    sync_freshness: syncFreshness,
    evidence_sha256: evidenceHash,
    file_size_bytes: stat.size,
    redacted: true
  };
}

/**
 * Executes a one-shot scan across authorized evidence files.
 * Replay-dedup by source_ref + SHA-256.
 */
export function scanHostQaInventory(repoRoot, customFiles = null, options = {}) {
  const scanRunId = options.runId || `scan-${Date.now().toString(36)}`;
  const nowIso = options.nowIso || new Date().toISOString();

  // Default target files if customFiles not specified: scan R58 artifacts
  const targetFiles = customFiles || [
    'private-qa/evidence/vox12-r58/r58_stage_a_edge_baseline.json',
    'private-qa/evidence/vox12-r58/r58_vot_d01_d12_matrix.md',
    'private-qa/evidence/vox12-r58/r58_issue127_hypothesis_matrix.md',
    'private-qa/evidence/vox12-r58/future_device_telemetry_contract.json',
    'private-qa/evidence/vox12-r58/future_device_telemetry_threat_model.md',
    'private-qa/evidence/vox12-r58/codex_review_r58.md',
    'private-qa/evidence/vox12-r58/workflow_execution_r58.json',
    'private-qa/evidence/vox12-r58/sha256_evidence_ledger.json'
  ];

  const scannedRecords = [];
  const rejectedFiles = [];
  const seenHashes = new Set();
  const seenRefs = new Set();

  for (const relPath of targetFiles) {
    try {
      // Replay dedup by reference path
      if (seenRefs.has(relPath)) {
        continue;
      }
      seenRefs.add(relPath);

      const record = scanEvidenceFile(repoRoot, relPath, { nowIso, ...options });

      // Deduplication by content hash
      if (seenHashes.has(record.evidence_sha256)) {
        record.classification = 'SKIPPED_DUPLICATE_HASH';
        scannedRecords.push(record);
        continue;
      }
      seenHashes.add(record.evidence_sha256);

      scannedRecords.push(record);
    } catch (err) {
      const safeErrorMsg = (err.message || 'UNKNOWN_ERROR').split('\n')[0].substring(0, 150);
      rejectedFiles.push({
        path: relPath,
        error: safeErrorMsg,
        status: 'QUARANTINED_FAIL_CLOSED'
      });
    }
  }

  // Deterministic sort by source_ref
  scannedRecords.sort((a, b) => a.source_ref.localeCompare(b.source_ref));

  const newHostCount = scannedRecords.filter(r => r.classification === 'NEW_HOST_QA').length;
  const overallStatus = newHostCount > 0 ? 'NEW_HOST_QA_DISCOVERED' : 'NO_NEW_EVIDENCE';

  return {
    scan_id: scanRunId,
    scanned_at_utc: nowIso,
    scanner_mode: 'ONE_SHOT_HOST_ONLY',
    overall_status: overallStatus,
    total_candidates: targetFiles.length,
    scanned_count: scannedRecords.length,
    rejected_count: rejectedFiles.length,
    new_host_qa_count: newHostCount,
    inventory: scannedRecords,
    quarantined_rejections: rejectedFiles
  };
}
