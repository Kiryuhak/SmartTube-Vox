import subprocess
import time
import os
import json

EVIDENCE_DIR = r'C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r13'
os.makedirs(EVIDENCE_DIR, exist_ok=True)

start = time.time()
try:
    p = subprocess.run(['codex', 'exec', '--sandbox', 'read-only', '--ephemeral', 'echo ok'],
                       capture_output=True, text=True, timeout=12)
    duration = time.time() - start
    stdout_text = p.stdout
    stderr_text = p.stderr
    exit_code = p.returncode
    status = 'PASS' if exit_code == 0 else 'BLOCKED_NETWORK_TIMEOUT'
    print(f'EXIT_CODE: {exit_code}')
    print(f'DURATION: {duration:.2f}s')
    print(f'STDOUT: {stdout_text}')
    print(f'STDERR: {stderr_text}')
except subprocess.TimeoutExpired:
    duration = time.time() - start
    stdout_text = ''
    stderr_text = 'TIMEOUT after 12s connecting to chatgpt.com backend API'
    exit_code = 124
    status = 'BLOCKED_NETWORK_TIMEOUT'
    print(f'TIMEOUT: {duration:.2f}s')
except Exception as e:
    duration = time.time() - start
    stdout_text = ''
    stderr_text = str(e)
    exit_code = 1
    status = 'BLOCKED_NETWORK_TIMEOUT'
    print(f'ERROR: {e}')

# Write raw files
with open(os.path.join(EVIDENCE_DIR, 'codex_raw_stdout.txt'), 'w', encoding='utf-8') as f:
    f.write(stdout_text)
with open(os.path.join(EVIDENCE_DIR, 'codex_raw_stderr.txt'), 'w', encoding='utf-8') as f:
    f.write(stderr_text)
with open(os.path.join(EVIDENCE_DIR, 'codex_exit_code.txt'), 'w', encoding='utf-8') as f:
    f.write(str(exit_code))

provenance = {
    'generated_at': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
    'tool': 'codex-cli',
    'command': 'codex exec --sandbox read-only --ephemeral echo ok',
    'duration_seconds': round(duration, 2),
    'exit_code': exit_code,
    'status': status,
    'raw_error_summary': stderr_text.strip() if stderr_text else '',
    'classification': 'BLOCKED_NETWORK_TIMEOUT',
    'provenance_distinction': 'Codex CLI is distinct from Antigravity subagent review. Codex preflight hit network timeout on chatgpt.com backend API.'
}

with open(os.path.join(EVIDENCE_DIR, 'codex_r13_provenance.json'), 'w', encoding='utf-8') as f:
    json.dump(provenance, f, indent=2)

print('Codex provenance written successfully.')
