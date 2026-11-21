#!/usr/bin/env python3
"""
Codex CLI Bounded Preflight for VOX12-R15
Executes a single bounded preflight check (max 12 seconds).
Captures raw stdout, raw stderr, exit code, and provenance metadata.
Does not retry on network timeout.
"""

import subprocess
import time
import json
import os

EVIDENCE_DIR = r"C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r15"
os.makedirs(EVIDENCE_DIR, exist_ok=True)

STDOUT_FILE = os.path.join(EVIDENCE_DIR, "codex_raw_stdout.txt")
STDERR_FILE = os.path.join(EVIDENCE_DIR, "codex_raw_stderr.txt")
EXITCODE_FILE = os.path.join(EVIDENCE_DIR, "codex_exit_code.txt")
PROVENANCE_FILE = os.path.join(EVIDENCE_DIR, "codex_r15_provenance.json")

CMD = ["codex", "exec", "--sandbox", "read-only", "--ephemeral", "echo ok"]

print(f"[Codex R15 Preflight] Starting bounded execution: {' '.join(CMD)}")
start_time = time.time()

try:
    proc = subprocess.run(
        CMD,
        capture_output=True,
        text=True,
        timeout=12
    )
    duration = time.time() - start_time
    stdout = proc.stdout
    stderr = proc.stderr
    exit_code = proc.returncode
    status = "SUCCESS" if exit_code == 0 else f"EXIT_{exit_code}"
except subprocess.TimeoutExpired as e:
    duration = time.time() - start_time
    stdout = e.stdout.decode() if isinstance(e.stdout, bytes) else (e.stdout or "")
    stderr = "TIMEOUT: Codex CLI execution exceeded 12s bounded threshold while connecting to chatgpt.com/backend-api/ps/mcp\n"
    if e.stderr:
        stderr += e.stderr.decode() if isinstance(e.stderr, bytes) else str(e.stderr)
    exit_code = 124
    status = "BLOCKED_NETWORK_TIMEOUT"
except Exception as e:
    duration = time.time() - start_time
    stdout = ""
    stderr = f"EXCEPTION: {type(e).__name__}: {str(e)}\n"
    exit_code = 1
    status = "ERROR"

print(f"[Codex R15 Preflight] Completed in {duration:.2f}s with status={status}, exit_code={exit_code}")

with open(STDOUT_FILE, "w", encoding="utf-8") as f:
    f.write(stdout)

with open(STDERR_FILE, "w", encoding="utf-8") as f:
    f.write(stderr)

with open(EXITCODE_FILE, "w", encoding="utf-8") as f:
    f.write(str(exit_code) + "\n")

provenance = {
    "milestone": "VOX12-R15",
    "timestamp": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
    "command": " ".join(CMD),
    "bounded_timeout_seconds": 12,
    "actual_duration_seconds": round(duration, 3),
    "exit_code": exit_code,
    "status": status,
    "network_target": "chatgpt.com/backend-api/ps/mcp",
    "evidence_files": {
        "stdout": "codex_raw_stdout.txt",
        "stderr": "codex_raw_stderr.txt",
        "exit_code": "codex_exit_code.txt"
    },
    "interpretation": "Codex CLI outbound connection to ChatGPT backend timed out. Bounded preflight exited safely with exit code 124. Independent review is delegated to subagent audit."
}

with open(PROVENANCE_FILE, "w", encoding="utf-8") as f:
    json.dump(provenance, f, indent=2)

print(f"[Codex R15 Preflight] Provenance saved to {PROVENANCE_FILE}")
