import assert from 'node:assert/strict';
import test from 'node:test';
import { renderAdminHtml } from '../src/admin.mjs';

test('Dashboard 2.0 Responsive: CSS contains all required breakpoints and layout rules', () => {
  const html = renderAdminHtml([], {
    totalReports: 5,
    reports24h: 1,
    reports7d: 3,
    newCount: 1,
    inProgressCount: 1,
    resolvedCount: 3,
    knownIssueCount: 0,
    ignoredTestCount: 0,
    attentionCount: 1,
  });

  // 1. Global overflow protection
  assert.match(html, /html,\s*body\s*\{[^}]*overflow-x:\s*hidden/);

  // 2. Touch target accessibility >= 44px
  assert.match(html, /min-height:\s*44px/);

  // 3. Media query breakpoints: 1024px (small desktop), 768px (tablet), 480px (mobile), 360px (compact)
  assert.match(html, /@media\s*\(max-width:\s*1024px\)/);
  assert.match(html, /@media\s*\(max-width:\s*768px\)/);
  assert.match(html, /@media\s*\(max-width:\s*480px\)/);
  assert.match(html, /@media\s*\(max-width:\s*360px\)/);

  // 4. Mobile KPI grid stacking (1fr)
  assert.match(html, /grid-template-columns:\s*1fr/);

  // 5. Table container touch scroll
  assert.match(html, /\.table-container\s*\{[^}]*overflow-x:\s*auto/);

  // 6. Monospace log wrapping
  assert.match(html, /word-break:\s*break-all/);
  assert.match(html, /white-space:\s*pre-wrap/);

  // 7. Responsive modal width
  assert.match(html, /\.modal\s*\{[^}]*width:\s*100vw/);
});
