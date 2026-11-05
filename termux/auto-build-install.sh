#!/data/data/com.termux/files/usr/bin/bash
set -Eeuo pipefail
PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
exec bash "$PROJECT_DIR/AUTO.sh"
