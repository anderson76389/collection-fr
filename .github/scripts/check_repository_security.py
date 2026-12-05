#!/usr/bin/env python3
"""Check the tracked tree for common private credentials and mutable Actions refs.

Print only the file path and the rule identifier, never the suspected secret.
This is a focused guard, not a full Git history or dependency vulnerability audit.
"""
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PRIVATE_FILE = re.compile(
    r"(?i)(?:^|/)(?:\.env(?:\.[^/]+)?|id_rsa|id_ed25519|local\.properties|"
    r"[^/]+\.(?:jks|keystore|p12|pfx)(?:\.bak)?)$"
)
PATTERNS = {
    "private-key": re.compile(rb"-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY-----"),
    "github-token": re.compile(rb"\b(?:gh[pousr]_[A-Za-z0-9]{36,255}|github_pat_[A-Za-z0-9_]{50,255})\b"),
    "aws-access-key": re.compile(rb"\b(?:AKIA|ASIA)[A-Z0-9]{16}\b"),
    "slack-token": re.compile(rb"\bxox[baprs]-[A-Za-z0-9-]{15,200}\b"),
}
USES = re.compile(r"^\s*(?:-\s*)?uses:\s*['\"]?([^\s'\"#]+)", re.MULTILINE)


def main():
    tracked = subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT).split(b"\0")
    issues = []
    count = 0
    for raw in tracked:
        if not raw:
            continue
        name = raw.decode("utf-8", "surrogateescape")
        path = ROOT / name
        if PRIVATE_FILE.search(name) and not name.endswith((".env.example", ".env.sample")):
            issues.append((name, "private-file"))
        if not path.is_file() or path.is_symlink():
            continue
        content = path.read_bytes()
        count += 1
        if b"\0" in content[:8192]:
            continue
        for rule, pattern in PATTERNS.items():
            if pattern.search(content):
                issues.append((name, rule))
        if name.startswith(".github/workflows/") and name.endswith((".yml", ".yaml")):
            for ref in USES.findall(content.decode("utf-8", errors="replace")):
                if ref.startswith("./"):
                    continue
                if not re.search(r"@[0-9a-f]{40}$", ref):
                    issues.append((name, "mutable-action-reference"))
    for name, rule in sorted(set(issues)):
        print(f"SECURITY CHECK FAILED: {name} [{rule}]")
    if issues:
        raise SystemExit(1)
    print(f"OK: {count} tracked files checked; no matching private credentials or mutable action refs.")


if __name__ == "__main__":
    main()
