#!/usr/bin/env node
/**
 * One-shot CLI runner for scanning authorized Host QA evidence.
 * Usage: node services/vox-diagnostics/scripts/scan_host_qa.mjs [--output <path>]
 */

import path from 'node:path';
import fs from 'node:fs';
import { fileURLToPath } from 'node:url';
import { scanHostQaInventory } from '../src/host_qa_scanner.mjs';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const privateRepoRoot = path.resolve(__dirname, '../../../../SmartTube-VOX-Private');

const args = process.argv.slice(2);
let outputPath = null;
for (let i = 0; i < args.length; i++) {
  if (args[i] === '--output' && args[i + 1]) {
    outputPath = path.resolve(args[i + 1]);
    i++;
  }
}

const result = scanHostQaInventory(privateRepoRoot);

console.log(JSON.stringify(result, null, 2));

if (outputPath) {
  fs.mkdirSync(path.dirname(outputPath), { recursive: true });
  fs.writeFileSync(outputPath, JSON.stringify(result, null, 2), 'utf8');
  console.error(`\n[scan_host_qa] Results written to ${outputPath}`);
}
