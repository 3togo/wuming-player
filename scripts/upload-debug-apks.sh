#!/usr/bin/env bash
# Keep GitHub history and prune obsolete Gitee builds before uploading.
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
exec python3 scripts/publish-mirrored-updates.py "$@"
