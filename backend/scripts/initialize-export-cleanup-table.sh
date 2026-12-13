#!/usr/bin/env bash

set -euo pipefail

ENDPOINT="${1:-}"
TABLE="${2:-project-alice-export-cleanup-local}"
if [[ -z "$ENDPOINT" ]]; then
  echo "Usage: initialize-export-cleanup-table.sh http://localhost:8000 [table-name]" >&2
  exit 2
fi

if ! python3 - "$ENDPOINT" <<'PY'
import sys
from urllib.parse import urlparse
u = urlparse(sys.argv[1])
sys.exit(0 if u.scheme == "http" and u.hostname in ("localhost", "127.0.0.1") and u.port == 8000 and not u.username and not u.password and not u.query and not u.fragment and u.path in ("", "/") else 1)
PY
then
  echo "ERROR: endpoint must be DynamoDB Local on http://localhost:8000 or http://127.0.0.1:8000" >&2
  exit 2
fi

export AWS_ACCESS_KEY_ID="${AWS_ACCESS_KEY_ID:-local}"
export AWS_SECRET_ACCESS_KEY="${AWS_SECRET_ACCESS_KEY:-local}"
export AWS_DEFAULT_REGION="${AWS_DEFAULT_REGION:-ap-northeast-1}"

ARGS=(--endpoint-url "$ENDPOINT" --region "$AWS_DEFAULT_REGION")
if aws dynamodb describe-table --table-name "$TABLE" "${ARGS[@]}" >/dev/null 2>&1; then
  echo "TABLE_EXISTS $TABLE"
  exit 0
fi

aws dynamodb create-table --table-name "$TABLE" \
  --attribute-definitions AttributeName=pk,AttributeType=S AttributeName=sk,AttributeType=S \
  --key-schema AttributeName=pk,KeyType=HASH AttributeName=sk,KeyType=RANGE \
  --billing-mode PAY_PER_REQUEST "${ARGS[@]}" >/dev/null
echo "TABLE_CREATED $TABLE"
