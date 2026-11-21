import fs from 'node:fs';
import path from 'node:path';

const dir = 'common/build/test-results/testStvotDebugUnitTest';
const files = fs.readdirSync(dir).filter(f => f.endsWith('.xml'));

let totalTests = 0;
let totalFailures = 0;
let totalErrors = 0;
let totalSkipped = 0;
const suiteList = [];

for (const file of files) {
  const content = fs.readFileSync(path.join(dir, file), 'utf8');
  const m = content.match(/<testsuite\s+name="([^"]+)"\s+tests="(\d+)"\s+skipped="(\d+)"\s+failures="(\d+)"\s+errors="(\d+)"/);
  if (m) {
    const [, name, tests, skipped, failures, errors] = m;
    const testCount = parseInt(tests, 10);
    const skipCount = parseInt(skipped, 10);
    const failCount = parseInt(failures, 10);
    const errCount = parseInt(errors, 10);

    totalTests += testCount;
    totalSkipped += skipCount;
    totalFailures += failCount;
    totalErrors += errCount;

    suiteList.push({
      suite: name,
      tests: testCount,
      skipped: skipCount,
      failures: failCount,
      errors: errCount,
      pass: testCount - failCount - errCount - skipCount
    });
  }
}

console.log(JSON.stringify({
  suitesCount: suiteList.length,
  totalTests,
  totalFailures,
  totalErrors,
  totalSkipped,
  suites: suiteList
}, null, 2));
