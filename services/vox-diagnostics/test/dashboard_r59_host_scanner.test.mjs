import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import {
  scanEvidenceFile,
  scanHostQaInventory,
  INGESTED_BASELINE_RECORDS
} from '../src/host_qa_scanner.mjs';
import {
  validateEvidencePath,
  computeSha256,
  calculateFreshness,
  ALLOWED_EVIDENCE_ROOTS
} from '../src/local_qa_importer.mjs';

const privateRepoRoot = '/home/kirill/Dev/SmartTube-VOX-Private';

test('VOX12-R59 Suite 1: Positive Scanner Contracts & Age Disambiguation', async (t) => {

  await t.test('POS-01: Scan allowlisted R58 artifact succeeds and normalizes path', () => {
    const relPath = 'private-qa/evidence/vox12-r58/r58_stage_a_edge_baseline.json';
    const record = scanEvidenceFile(privateRepoRoot, relPath, {
      nowIso: '2026-11-23T08:00:00Z'
    });

    assert.equal(record.source_ref, relPath);
    assert.equal(record.source_kind, 'HOST_QA_EVIDENCE');
    assert.equal(record.data_mode, 'HISTORICAL_SNAPSHOT');
    assert.equal(record.classification, 'NEW_HOST_QA');
    assert.equal(record.redacted, true);
    assert.equal(record.sync_freshness, 'FRESH');
    assert.ok(record.evidence_sha256.length === 64);
  });

  await t.test('POS-02: Replay-dedup by content hash suppresses duplicate files', () => {
    const duplicateTargets = [
      'private-qa/evidence/vox12-r58/r58_stage_a_edge_baseline.json',
      'private-qa/evidence/vox12-r58/r58_stage_a_edge_baseline.json'
    ];
    const res = scanHostQaInventory(privateRepoRoot, duplicateTargets, {
      nowIso: '2026-11-23T08:00:00Z'
    });

    assert.equal(res.total_candidates, 2);
    assert.equal(res.scanned_count, 1);
    assert.equal(res.inventory.length, 1);
  });

  await t.test('POS-03: Age distinction between source_event_age_sec and ingestion_age_sec', () => {
    const nowIso = '2026-11-23T12:00:00Z';
    // Event occurred 4 hours before scan
    const eventTimeIso = '2026-11-23T08:00:00Z';

    const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'vox-r59-scanner-'));
    const evidenceDir = path.join(tmpDir, 'private-qa/evidence/vox12-r59');
    fs.mkdirSync(evidenceDir, { recursive: true });
    const filePath = path.join(evidenceDir, 'test_age_distinction.json');
    fs.writeFileSync(filePath, JSON.stringify({
      verified_at_utc: eventTimeIso,
      data: 'test_payload'
    }));

    const record = scanEvidenceFile(tmpDir, 'private-qa/evidence/vox12-r59/test_age_distinction.json', {
      nowIso
    });

    // source_event_age_sec must reflect 4 hours (14400s)
    assert.equal(record.source_event_age_sec, 14400);
    // ingestion_age_sec must be 0 for current one-shot ingestion
    assert.equal(record.ingestion_age_sec, 0);
    assert.equal(record.sync_freshness, 'FRESH');

    fs.rmSync(tmpDir, { recursive: true, force: true });
  });

  await t.test('POS-04: Old event loaded recently does NOT create illusion of fresh incident (STALE threshold)', () => {
    const nowIso = '2026-11-23T12:00:00Z';
    // Old event from 48 hours ago
    const oldEventIso = '2026-11-21T12:00:00Z';

    const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'vox-r59-scanner-'));
    const evidenceDir = path.join(tmpDir, 'private-qa/evidence/vox12-r59');
    fs.mkdirSync(evidenceDir, { recursive: true });
    const filePath = path.join(evidenceDir, 'test_stale_log.json');
    fs.writeFileSync(filePath, JSON.stringify({
      event_time_utc: oldEventIso,
      error: 'OLD_CRASH'
    }));

    const record = scanEvidenceFile(tmpDir, 'private-qa/evidence/vox12-r59/test_stale_log.json', {
      nowIso
    });

    assert.equal(record.source_event_age_sec, 48 * 3600);
    assert.equal(record.ingestion_age_sec, 0);
    assert.equal(record.sync_freshness, 'STALE'); // Accurately flagged as STALE

    fs.rmSync(tmpDir, { recursive: true, force: true });
  });

  await t.test('POS-05: Invariant: ZERO records classified as LIVE_DEVICE', () => {
    const res = scanHostQaInventory(privateRepoRoot, null, {
      nowIso: '2026-11-23T08:00:00Z'
    });

    for (const record of res.inventory) {
      assert.notEqual(record.source_kind, 'LIVE_DEVICE', `Record ${record.source_ref} must NOT be LIVE_DEVICE`);
      assert.notEqual(record.classification, 'LIVE_DEVICE', `Classification of ${record.source_ref} must NOT be LIVE_DEVICE`);
    }
  });

  await t.test('POS-06: Inventory items are deterministically sorted by source_ref', () => {
    const res = scanHostQaInventory(privateRepoRoot, null, {
      nowIso: '2026-11-23T08:00:00Z'
    });

    for (let i = 1; i < res.inventory.length; i++) {
      const prev = res.inventory[i - 1].source_ref;
      const curr = res.inventory[i].source_ref;
      assert.ok(prev.localeCompare(curr) <= 0, `Expected sorted order: ${prev} <= ${curr}`);
    }
  });
});

test('VOX12-R59 Suite 2: Negative Security Rejection & Boundary Matrix', async (t) => {

  await t.test('NEG-01: Path traversal attempts with ../ are strictly rejected', () => {
    assert.throws(() => {
      validateEvidencePath(privateRepoRoot, 'private-qa/evidence/vox12-r58/../../../etc/passwd');
    }, /PATH_TRAVERSAL_DETECTED/);
  });

  await t.test('NEG-02: Path outside allowlisted roots is strictly rejected', () => {
    assert.throws(() => {
      validateEvidencePath(privateRepoRoot, 'common/src/main/AndroidManifest.xml');
    }, /DISALLOWED_SOURCE/);
  });

  await t.test('NEG-03: Forbidden extensions (.apk, .keystore, .jks, .env, .sql, .sh) are rejected', () => {
    const forbidden = [
      'private-qa/evidence/vox12-r58/build.apk',
      'private-qa/evidence/vox12-r58/signing.keystore',
      'private-qa/evidence/vox12-r58/release.jks',
      'private-qa/evidence/vox12-r58/.env',
      'private-qa/evidence/vox12-r58/dump.sql',
      'private-qa/evidence/vox12-r58/exploit.sh'
    ];
    for (const f of forbidden) {
      assert.throws(() => {
        validateEvidencePath(privateRepoRoot, f);
      }, /SECURITY_REJECTION/);
    }
  });

  await t.test('NEG-04: Symbolic links are rejected with SECURITY_REJECTION', () => {
    const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'vox-r59-symlink-'));
    const evidenceDir = path.join(tmpDir, 'private-qa/evidence/vox12-r59');
    fs.mkdirSync(evidenceDir, { recursive: true });
    const targetFile = path.join(tmpDir, 'real_file.json');
    fs.writeFileSync(targetFile, JSON.stringify({ ok: true }));
    const symlinkPath = path.join(evidenceDir, 'symlinked.json');
    try {
      fs.symlinkSync(targetFile, symlinkPath);
    } catch {
      // If OS denies symlink, skip
      return;
    }

    assert.throws(() => {
      scanEvidenceFile(tmpDir, 'private-qa/evidence/vox12-r59/symlinked.json');
    }, /SECURITY_REJECTION/);

    fs.rmSync(tmpDir, { recursive: true, force: true });
  });

  await t.test('NEG-05: Non-existent evidence file throws FILE_NOT_FOUND', () => {
    assert.throws(() => {
      scanEvidenceFile(privateRepoRoot, 'private-qa/evidence/vox12-r58/non_existent_file.json');
    }, /FILE_NOT_FOUND/);
  });

  await t.test('NEG-06: PII in evidence file is deep-redacted', () => {
    const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'vox-r59-pii-'));
    const evidenceDir = path.join(tmpDir, 'private-qa/evidence/vox12-r59');
    fs.mkdirSync(evidenceDir, { recursive: true });
    const piiFile = path.join(evidenceDir, 'leak_test.json');
    fs.writeFileSync(piiFile, JSON.stringify({
      user_ip: '178.62.200.45',
      oauth_bearer: 'y0_AgAAAAA1234567890abcdef',
      device_mac: '00:1A:2B:3C:4D:5E'
    }));

    const record = scanEvidenceFile(tmpDir, 'private-qa/evidence/vox12-r59/leak_test.json', {
      nowIso: '2026-11-23T08:00:00Z'
    });

    assert.equal(record.redacted, true);
    fs.rmSync(tmpDir, { recursive: true, force: true });
  });
});

test('VOX12-R59 Suite 3: Issue Proposals & Anti-Regression Invariants', async (t) => {
  const proposalsPath = path.resolve(privateRepoRoot, 'private-qa/evidence/vox12-r59/issue_status_proposals_r59.json');
  assert.ok(fs.existsSync(proposalsPath), 'issue_status_proposals_r59.json must exist');

  const content = JSON.parse(fs.readFileSync(proposalsPath, 'utf8'));

  await t.test('PROP-01: Issue #129 status must strictly remain FIXED_PENDING_VERIFICATION', () => {
    const p129 = content.proposals.find(p => p.issue_id === '#129');
    assert.ok(p129, 'Proposal for #129 must exist');
    assert.equal(p129.current_status, 'FIXED_PENDING_VERIFICATION');
    assert.equal(p129.proposed_status, 'FIXED_PENDING_VERIFICATION', 'Status must NOT be promoted to RESOLVED');
    assert.equal(p129.proposed_revision, 2);
    assert.equal(p129.candidate_only, true);
    assert.equal(p129.owner_approval_required, true);
    assert.ok(p129.missing_gates.some(g => g.includes('GUI_VERIFICATION')));
  });

  await t.test('PROP-02: Issue #127 status must remain INVESTIGATING with unproven root cause', () => {
    const p127 = content.proposals.find(p => p.issue_id === '#127');
    assert.ok(p127, 'Proposal for #127 must exist');
    assert.equal(p127.current_status, 'INVESTIGATING');
    assert.equal(p127.proposed_status, 'INVESTIGATING');
    assert.equal(p127.action, 'NO_CHANGE');
    assert.ok(p127.basis.includes('UNPROVEN_UNLESS_NEW_EVIDENCE'));
  });

  await t.test('PROP-03: Issue #124 status must remain BLOCKED_GATE_A', () => {
    const p124 = content.proposals.find(p => p.issue_id === '#124');
    assert.ok(p124, 'Proposal for #124 must exist');
    assert.equal(p124.current_status, 'BLOCKED_GATE_A');
    assert.equal(p124.proposed_status, 'BLOCKED_GATE_A');
    assert.equal(p124.action, 'NO_CHANGE');
  });

  await t.test('PROP-04: Issue #125 status must remain FIXED_VERIFIED_PENDING_DEVICE_TELEMETRY', () => {
    const p125 = content.proposals.find(p => p.issue_id === '#125');
    assert.ok(p125, 'Proposal for #125 must exist');
    assert.equal(p125.current_revision, 6);
    assert.equal(p125.proposed_revision, 6);
    assert.equal(p125.current_status, 'FIXED_VERIFIED_PENDING_DEVICE_TELEMETRY');
    assert.equal(p125.proposed_status, 'FIXED_VERIFIED_PENDING_DEVICE_TELEMETRY');
    assert.equal(p125.action, 'NO_CHANGE');
  });

  await t.test('PROP-05: Non-mutation policy enforced (dashboard_mutations_authorized is false)', () => {
    assert.equal(content.edge_status_sync_policy.dashboard_mutations_authorized, false);
    assert.equal(content.edge_status_sync_policy.automatic_closure_permitted, false);
    assert.equal(content.edge_status_sync_policy.automatic_status_promotion, false);
  });
});
