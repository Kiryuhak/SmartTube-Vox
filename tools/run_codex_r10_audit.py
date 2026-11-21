import subprocess
import sys
import os

OUT_DIR = r"C:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r10"
os.makedirs(OUT_DIR, exist_ok=True)

PROMPT = (
    "Audit SmartTube VOX Milestone R10 changes for security and stability.\n"
    "1. Check VoxOtaUpdateManager.kt for openConnectionWithRedirects domain trust check.\n"
    "2. Check VoxOtaReleaseParser.kt isTrustedDownloadUrl for strict host allowlist.\n"
    "3. Check services/vox-diagnostics/src/admin.mjs responsive CSS rules for mobile/desktop.\n"
    "4. Check services/vox-diagnostics/src/mcp_server.mjs for fail-closed write gate.\n"
    "Identify any vulnerabilities, regressions, or bypasses."
)

CMD = [
    r"C:\Users\user\AppData\Local\Programs\OpenAI\Codex\bin\codex.exe",
    "exec",
    "--sandbox", "read-only",
    "--ephemeral",
    "--skip-git-repo-check",
    "-C", r"C:\Dev\SmartTube",
    PROMPT
]

stdout_path = os.path.join(OUT_DIR, "codex_raw_stdout.txt")
stderr_path = os.path.join(OUT_DIR, "codex_raw_stderr.txt")
exit_code_path = os.path.join(OUT_DIR, "codex_exit_code.txt")
cmd_path = os.path.join(OUT_DIR, "codex_command_redacted.txt")

with open(cmd_path, "w", encoding="utf-8") as f:
    f.write('codex.exe exec --sandbox read-only --ephemeral --skip-git-repo-check -C C:\\Dev\\SmartTube "<R10_AUDIT_PROMPT_REDACTED>"\n')

print("Starting Codex execution (timeout=90s)...")
try:
    proc = subprocess.run(CMD, capture_output=True, text=True, timeout=90)
    stdout = proc.stdout
    stderr = proc.stderr
    exit_code = proc.returncode
    print(f"Codex completed with exit code {exit_code}")
except subprocess.TimeoutExpired as e:
    stdout = e.stdout if e.stdout else ""
    stderr = (e.stderr if e.stderr else "") + "\n[ERROR] Bounded 90s timeout expired. Process terminated."
    exit_code = 1
    print("Codex timed out after 90 seconds (BLOCKED_NETWORK_TIMEOUT).")
except Exception as e:
    stdout = ""
    stderr = f"[ERROR] Failed to execute Codex: {str(e)}"
    exit_code = 1
    print(f"Codex execution failed: {e}")

with open(stdout_path, "w", encoding="utf-8") as f:
    f.write(stdout)

with open(stderr_path, "w", encoding="utf-8") as f:
    f.write(stderr)

with open(exit_code_path, "w", encoding="utf-8") as f:
    f.write(str(exit_code))

sys.exit(exit_code)
