#!/usr/bin/env bash
set -euo pipefail

if ! command -v gitleaks >/dev/null 2>&1; then
  echo "gitleaks is not installed. Install it from https://github.com/gitleaks/gitleaks/releases" >&2
  exit 1
fi

gitleaks protect --staged --no-banner --redact --config .gitleaks.toml
