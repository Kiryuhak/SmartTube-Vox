import assert from 'node:assert/strict';
import test from 'node:test';
import { VoxMcpServer, MCP_TOOLS_DEFINITIONS } from '../src/mcp_server.mjs';

test('MCP Connector: Tool registry definitions match specification', () => {
  assert.equal(MCP_TOOLS_DEFINITIONS.length, 7);
  const names = MCP_TOOLS_DEFINITIONS.map(t => t.name);
  assert.ok(names.includes('vox_list_diagnostics'));
  assert.ok(names.includes('vox_get_diagnostic'));
  assert.ok(names.includes('vox_list_issues'));
  assert.ok(names.includes('vox_get_issue'));
  assert.ok(names.includes('vox_propose_status_change'));
  assert.ok(names.includes('vox_update_issue_status'));
  assert.ok(names.includes('vox_add_issue_comment'));
});

test('MCP Connector: Read-only diagnostics listing and retrieval with PII redaction', () => {
  const server = new VoxMcpServer({ grantedScopes: ['diagnostics.read', 'issues.read'] });

  // List all
  const resAll = server.handleToolCall('vox_list_diagnostics', {});
  assert.equal(resAll.total, 2);
  assert.equal(resAll.items.length, 2);
  assert.equal(resAll.items[0].authHeaderRedacted, '[REDACTED_AUTHORIZATION]');

  // Filter by channel
  const resBeta = server.handleToolCall('vox_list_diagnostics', { channel: 'beta' });
  assert.equal(resBeta.total, 1);
  assert.equal(resBeta.items[0].releaseChannel, 'beta');

  // Get single
  const resSingle = server.handleToolCall('vox_get_diagnostic', { id: 'diag-001-c8f9' });
  assert.equal(resSingle.item.id, 'diag-001-c8f9');
  assert.equal(resSingle.item.errorCode, 'AUDIO_DESYNC_LIVE');

  // Not found
  const res404 = server.handleToolCall('vox_get_diagnostic', { id: 'diag-nonexistent' });
  assert.equal(res404.code, 404);
});

test('MCP Connector: Read-only issues listing and state machine proposal dry-run', () => {
  const server = new VoxMcpServer({ grantedScopes: ['diagnostics.read', 'issues.read'] });

  // List issues
  const resIssues = server.handleToolCall('vox_list_issues', {});
  assert.equal(resIssues.total, 3);

  // Get single issue
  const resIssue = server.handleToolCall('vox_get_issue', { id: 'ISSUE-121' });
  assert.equal(resIssue.item.status, 'FIXED_PENDING_VERIFICATION');

  // Valid dry-run proposal: FIXED_PENDING_VERIFICATION -> RESOLVED with evidence
  const validProposal = server.handleToolCall('vox_propose_status_change', {
    id: 'ISSUE-121',
    target_status: 'RESOLVED',
    reason: 'Verified on TV runtime',
    evidence_refs: ['r10_scratch_runtime_report.md']
  });
  assert.equal(validProposal.dry_run, true);
  assert.equal(validProposal.verdict, 'PROPOSAL_VALID');

  // Invalid transition proposal: FIXED_PENDING_VERIFICATION -> NEW (illegal backward leap)
  const invalidProposal = server.handleToolCall('vox_propose_status_change', {
    id: 'ISSUE-121',
    target_status: 'NEW',
    reason: 'Trying invalid rollback',
    evidence_refs: ['dummy.md']
  });
  assert.equal(invalidProposal.verdict, 'PROPOSAL_REJECTED');

  // Missing evidence proposal: valid state transition but empty evidence
  const noEvidenceProposal = server.handleToolCall('vox_propose_status_change', {
    id: 'ISSUE-121',
    target_status: 'RESOLVED',
    reason: 'No evidence provided',
    evidence_refs: []
  });
  assert.equal(noEvidenceProposal.verdict, 'PROPOSAL_REJECTED');
});

test('MCP Connector: Security negative tests and fail-closed write gate', () => {
  // Scenario 1: Missing scope rejects tool call with 403
  const readOnlyServer = new VoxMcpServer({ grantedScopes: ['diagnostics.read'] });
  const scopeDenied = readOnlyServer.handleToolCall('vox_update_issue_status', {
    id: 'ISSUE-121',
    target_status: 'RESOLVED',
    expected_revision: 3,
    reason: 'Attempting write without issues.write scope'
  });
  assert.equal(scopeDenied.code, 403);
  assert.match(scopeDenied.error, /FORBIDDEN_SCOPE/);

  // Scenario 2: Scope granted but owner write gate NOT authorized -> 403 fail-closed
  const unverifiedWriteServer = new VoxMcpServer({
    grantedScopes: ['issues.write'],
    writeAuthorized: false
  });
  const writeBlocked = unverifiedWriteServer.handleToolCall('vox_update_issue_status', {
    id: 'ISSUE-121',
    target_status: 'RESOLVED',
    expected_revision: 3,
    reason: 'Attempting write before owner approval'
  });
  assert.equal(writeBlocked.code, 403);
  assert.equal(writeBlocked.gated, true);
  assert.match(writeBlocked.error, /WRITE_GATE_BLOCKED/);

  // Scenario 3: Unknown tool returns 404
  const unknownTool = readOnlyServer.handleToolCall('vox_drop_all_tables', {});
  assert.equal(unknownTool.code, 404);
  assert.match(unknownTool.error, /UNKNOWN_TOOL/);
});
