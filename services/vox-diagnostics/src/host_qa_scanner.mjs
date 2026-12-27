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
import { deepSanitizePiiWithInjectionDefense, sanitizePromptInjection } from './qa_evidence_adapter.mjs';

// Previously ingested canonical reports (from R52/R53 staging deployment)
export const INGESTED_BASELINE_RECORDS = new Set([
  'private-qa/evidence/vox12-r52/r52_live_refresh_success_trace.json',
  'private-qa/evidence/vox12-r53/r53_r52_proof_review.json'
]);

/**
 * Scans an individual evidence file with full security validation,
 * PII sanitization, age calculation, explicit timestamp source tracking,
 * and quality classification.
 */
export function scanEvidenceFile(baseDir, relativePath, options = {}) {
  const nowIso = options.nowIso || new Date().toISOString();
  const nowMs = new Date(nowIso).getTime();

  // 1. Path and allowlist validation (includes parent directory symlink checks)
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
  let timestampSource = 'UNKNOWN';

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

  // Extract source event timestamp and track provenance
  if (isJson) {
    if (sanitized.verified_at_utc) {
      sourceTimestamp = sanitized.verified_at_utc;
      timestampSource = 'PAYLOAD_VERIFIED_AT';
    } else if (sanitized.generated_at_utc) {
      sourceTimestamp = sanitized.generated_at_utc;
      timestampSource = 'PAYLOAD_GENERATED_AT';
    } else if (sanitized.recordedAt) {
      sourceTimestamp = sanitized.recordedAt;
      timestampSource = 'PAYLOAD_RECORDED_AT';
    } else if (sanitized.reviewed_at) {
      sourceTimestamp = sanitized.reviewed_at;
      timestampSource = 'PAYLOAD_REVIEWED_AT';
    } else if (sanitized.timestamp) {
      sourceTimestamp = sanitized.timestamp;
      timestampSource = 'PAYLOAD_TIMESTAMP';
    } else if (sanitized.event_time_utc) {
      sourceTimestamp = sanitized.event_time_utc;
      timestampSource = 'PAYLOAD_EVENT_TIME';
    }
  }

  if (!sourceTimestamp) {
    // Extract timestamp from markdown header if present
    const dateMatch = rawContent.match(/\*\*Date:\*\*\s*([0-9]{4}-[0-9]{2}-[0-9]{2}(?:T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]+)?Z?)?)/i);
    if (dateMatch) {
      sourceTimestamp = dateMatch[1].includes('T') ? dateMatch[1] : `${dateMatch[1]}T00:00:00Z`;
      timestampSource = 'DOC_HEADER_DATE';
    } else {
      sourceTimestamp = stat.mtime.toISOString();
      timestampSource = 'FS_MTIME_FALLBACK';
    }
  }

  const sourceMs = new Date(sourceTimestamp).getTime();
  let sourceEventAgeSec = 0;
  if (!isNaN(sourceMs)) {
    if (sourceMs > nowMs) {
      sourceEventAgeSec = 0;
      timestampSource = `${timestampSource}_FUTURE_ANOMALY`;
    } else {
      sourceEventAgeSec = Math.floor((nowMs - sourceMs) / 1000);
    }
  }
  const ingestionAgeSec = 0; // Freshly scanned in current one-shot run

  // 5. Classification and Quality Auditing
  let sourceKind = 'HOST_QA_EVIDENCE';
  let dataMode = 'HISTORICAL_SNAPSHOT';
  let classification = 'NEW_HOST_QA';
  let evidenceClass = 'SUPPORTING_EVIDENCE';

  if (INGESTED_BASELINE_RECORDS.has(normalized)) {
    classification = 'ALREADY_INGESTED';
    evidenceClass = 'DUPLICATE';
  } else if (normalized.includes('synthetic')) {
    sourceKind = 'SYNTHETIC';
    classification = 'SYNTHETIC';
    evidenceClass = 'DIAGNOSTIC_CANDIDATE';
  } else if (normalized.includes('future_device_telemetry_contract.json')) {
    dataMode = 'OFFLINE_SPECIFICATION_ONLY';
    classification = 'NEW_HOST_QA';
    evidenceClass = 'OFFLINE_SPECIFICATION';
  } else if (normalized.includes('future_device_telemetry_threat_model.md')) {
    dataMode = 'OFFLINE_SPECIFICATION_ONLY';
    classification = 'NEW_HOST_QA';
    evidenceClass = 'OFFLINE_SPECIFICATION';
  } else {
    // Check if the payload is a structured diagnostic incident report
    const hasDiagnosticEnvelope = isJson && (
      (sanitized.id && sanitized.summary && sanitized.component && sanitized.status) ||
      (sanitized.diagnostic_id && sanitized.error_category)
    );
    if (hasDiagnosticEnvelope && !normalized.includes('baseline') && !normalized.includes('workflow') && !normalized.includes('ledger')) {
      evidenceClass = 'DIAGNOSTIC_CANDIDATE';
    } else {
      evidenceClass = 'SUPPORTING_EVIDENCE';
    }
  }

  // Freshness calculation (threshold 24h)
  const syncFreshness = calculateFreshness(sourceTimestamp, nowIso, 24);

  return {
    source_ref: normalized,
    source_kind: sourceKind,
    data_mode: dataMode,
    classification,
    evidence_class: evidenceClass,
    source_timestamp_utc: sourceTimestamp,
    timestamp_source: timestampSource,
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
 * Replay-dedup by source_ref + SHA-256 with baseline deduplication support.
 */
export function scanHostQaInventory(repoRoot, customFiles = null, options = {}) {
  const scanRunId = options.runId || `scan-${Date.now().toString(36)}`;
  const nowIso = options.nowIso || new Date().toISOString();
  const baselineHashes = options.baselineHashes || new Set();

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

      // Deduplication by baseline hash
      if (baselineHashes.has(record.evidence_sha256)) {
        record.classification = 'SKIPPED_DUPLICATE_BASELINE';
        record.evidence_class = 'DUPLICATE';
        scannedRecords.push(record);
        continue;
      }

      // Deduplication by content hash within current run
      if (seenHashes.has(record.evidence_sha256)) {
        record.classification = 'SKIPPED_DUPLICATE_HASH';
        record.evidence_class = 'DUPLICATE';
        scannedRecords.push(record);
        continue;
      }
      seenHashes.add(record.evidence_sha256);

      scannedRecords.push(record);
    } catch (err) {
      // Deep sanitize quarantine error message and path to prevent leaking raw tokens or prompt injections
      const rawErrorMsg = (err.message || 'UNKNOWN_ERROR').split('\n')[0].substring(0, 150);
      const sanitizedErrObj = deepSanitizePiiWithInjectionDefense({ msg: rawErrorMsg, p: relPath });
      const safeErrorMsg = sanitizePromptInjection(sanitizedErrObj.msg);
      const safePath = sanitizePromptInjection(sanitizedErrObj.p);
      rejectedFiles.push({
        path: safePath,
        error: safeErrorMsg,
        status: 'QUARANTINED_FAIL_CLOSED'
      });
    }
  }

  // Deterministic sort by source_ref
  scannedRecords.sort((a, b) => a.source_ref.localeCompare(b.source_ref));

  const newHostCount = scannedRecords.filter(r => r.classification === 'NEW_HOST_QA').length;
  const eligibleCandidatesCount = scannedRecords.filter(r => r.evidence_class === 'DIAGNOSTIC_CANDIDATE').length;
  const supportingCount = scannedRecords.filter(r => r.evidence_class === 'SUPPORTING_EVIDENCE' || r.evidence_class === 'OFFLINE_SPECIFICATION').length;
  const duplicateCount = scannedRecords.filter(r => r.evidence_class === 'DUPLICATE').length;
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
    eligible_candidates_count: eligibleCandidatesCount,
    supporting_count: supportingCount,
    duplicate_count: duplicateCount,
    inventory: scannedRecords,
    quarantined_rejections: rejectedFiles
  };
}
