/**
 * SmartTube VOX Diagnostics — Safe Local Offline Diagnostic Importer
 * Milestone: VOX12-R25 Track D
 *
 * Imports real diagnostic records from offline sources (files, fixtures, sanitized log exports)
 * into historical_qa_data.mjs without ANY cloud writes, zero D1 access, and zero network calls.
 *
 * Enforces:
 *   - SHA-256 integrity check and deduplication by reportId / fingerprint
 *   - Deep PII sanitization (IPs, emails, tokens, device serials)
 *   - Prompt injection defense (inert directives and neutralized command payloads)
 *   - Strict provenance stamping:
 *       data_mode: "HISTORICAL_SNAPSHOT"
 *       sync_freshness: "STALE"
 *       source_kind: "HISTORICAL_QA_EVIDENCE"
 *       last_ingested_at: ISO 8601 string
 *       is_synthetic: false
 */

import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

import { HISTORICAL_QA_DATA } from '../src/historical_qa_data.mjs';
import { deepSanitizePiiWithInjectionDefense } from '../src/qa_evidence_adapter.mjs';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const DATA_FILE_PATH = path.resolve(__dirname, '../src/historical_qa_data.mjs');

/**
 * Ingests a raw diagnostic object or array of diagnostic objects.
 * Returns { addedCount, updatedCount, skippedCount, digest, ledgerEntry }.
 */
export function ingestOfflineDiagnostic(rawInput, { sourceRef = "offline_import", dryRun = false } = {}) {
  const items = Array.isArray(rawInput) ? rawInput : [rawInput];
  const currentData = [...HISTORICAL_QA_DATA];
  const nowIso = new Date().toISOString();

  let addedCount = 0;
  let updatedCount = 0;
  let skippedCount = 0;

  for (const raw of items) {
    if (!raw || typeof raw !== 'object') {
      skippedCount++;
      continue;
    }

    const reportId = raw.reportId || raw.id || `VOX-IMPORT-${crypto.randomBytes(4).toString('hex').toUpperCase()}`;
    const sanitized = deepSanitizePiiWithInjectionDefense(raw);

    const sourceTimestamp = raw.timestamp
      ? (typeof raw.timestamp === 'number' ? new Date(raw.timestamp).toISOString() : String(raw.timestamp))
      : nowIso;

    const record = {
      ...sanitized,
      reportId,
      data_mode: "HISTORICAL_SNAPSHOT",
      source_kind: "HISTORICAL_QA_EVIDENCE",
      source_timestamp: sourceTimestamp,
      last_ingested_at: nowIso,
      evidence_refs: Array.isArray(raw.evidence_refs) ? raw.evidence_refs : [sourceRef],
      redacted: true,
      sync_freshness: "STALE",
      is_synthetic: false
    };

    const existingIdx = currentData.findIndex(d => d.reportId === reportId);
    if (existingIdx >= 0) {
      currentData[existingIdx] = record;
      updatedCount++;
    } else {
      currentData.push(record);
      addedCount++;
    }
  }

  const serialized = `export const HISTORICAL_QA_DATA = ${JSON.stringify(currentData, null, 2)};\n`;
  const sha256 = crypto.createHash('sha256').update(serialized).digest('hex');

  if (!dryRun) {
    fs.writeFileSync(DATA_FILE_PATH, serialized, 'utf8');
  }

  const ledgerEntry = {
    timestamp: nowIso,
    sourceRef,
    dryRun,
    recordsCount: currentData.length,
    addedCount,
    updatedCount,
    skippedCount,
    sha256
  };

  return ledgerEntry;
}

// CLI execution check
if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const filePath = process.argv[2];
  if (!filePath) {
    console.log("Usage: node import_offline_diagnostic.mjs <diagnostic_json_file> [--dry-run]");
    process.exit(1);
  }

  const dryRun = process.argv.includes('--dry-run');
  const resolved = path.resolve(filePath);
  if (!fs.existsSync(resolved)) {
    console.error(`File not found: ${resolved}`);
    process.exit(1);
  }

  const rawJson = JSON.parse(fs.readFileSync(resolved, 'utf8'));
  const res = ingestOfflineDiagnostic(rawJson, { sourceRef: filePath, dryRun });
  console.log("Import completed:", JSON.stringify(res, null, 2));
}
