#!/usr/bin/env bash

set -euo pipefail

usage() {
  cat <<'USAGE'
Usage:
  initialize-audit-tables.sh \
    --endpoint-url http://localhost:8000 \
    [--event-table project-alice-audit-event-local] \
    [--coordination-table project-alice-audit-coordination-local]
USAGE
}

ENDPOINT=""
EVENT_TABLE="project-alice-audit-event-local"
COORDINATION_TABLE="project-alice-audit-coordination-local"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --endpoint-url)
      [[ $# -ge 2 ]] || { usage; exit 2; }
      ENDPOINT="$2"
      shift 2
      ;;
    --event-table)
      [[ $# -ge 2 ]] || { usage; exit 2; }
      EVENT_TABLE="$2"
      shift 2
      ;;
    --coordination-table)
      [[ $# -ge 2 ]] || { usage; exit 2; }
      COORDINATION_TABLE="$2"
      shift 2
      ;;
    --help|-h)
      usage
      exit 0
      ;;
    *)
      echo "ERROR: Unknown argument: $1" >&2
      usage
      exit 2
      ;;
  esac
done

if [[ -z "$ENDPOINT" ]]; then
  echo "ERROR: --endpoint-url is required." >&2
  usage
  exit 2
fi

if ! python3 - "$ENDPOINT" <<'PY'
import sys
from urllib.parse import urlparse

url = urlparse(sys.argv[1])
valid = (
    url.scheme == "http"
    and url.hostname in ("localhost", "127.0.0.1")
    and url.port == 8000
    and not url.username
    and not url.password
    and not url.query
    and not url.fragment
    and url.path in ("", "/")
)
sys.exit(0 if valid else 1)
PY
then
  echo "ERROR: Endpoint must be http://localhost:8000 or http://127.0.0.1:8000." >&2
  exit 2
fi

export AWS_ACCESS_KEY_ID="${AWS_ACCESS_KEY_ID:-local}"
export AWS_SECRET_ACCESS_KEY="${AWS_SECRET_ACCESS_KEY:-local}"
export AWS_DEFAULT_REGION="${AWS_DEFAULT_REGION:-ap-northeast-1}"

AWS_ARGS=(
  --endpoint-url "$ENDPOINT"
  --region "$AWS_DEFAULT_REGION"
)

create_table_if_missing() {
  local table_name="$1"
  if aws dynamodb describe-table --table-name "$table_name" "${AWS_ARGS[@]}" >/dev/null 2>&1; then
    echo "TABLE_EXISTS $table_name"
    return
  fi

  aws dynamodb create-table \
    --table-name "$table_name" \
    --attribute-definitions \
      AttributeName=pk,AttributeType=S \
      AttributeName=sk,AttributeType=S \
    --key-schema \
      AttributeName=pk,KeyType=HASH \
      AttributeName=sk,KeyType=RANGE \
    --billing-mode PAY_PER_REQUEST \
    "${AWS_ARGS[@]}" >/dev/null

  echo "TABLE_CREATED $table_name"
}

create_table_if_missing "$EVENT_TABLE"
create_table_if_missing "$COORDINATION_TABLE"

TTL_DESCRIPTION="$(
  aws dynamodb describe-time-to-live \
    --table-name "$COORDINATION_TABLE" \
    "${AWS_ARGS[@]}" \
    --query 'TimeToLiveDescription' \
    --output json
)"

TTL_STATUS="$(python3 - "$TTL_DESCRIPTION" <<'PY'
import json
import sys
print(json.loads(sys.argv[1]).get("TimeToLiveStatus", ""))
PY
)"
TTL_ATTRIBUTE="$(python3 - "$TTL_DESCRIPTION" <<'PY'
import json
import sys
print(json.loads(sys.argv[1]).get("AttributeName", ""))
PY
)"

if [[ "$TTL_STATUS" == "ENABLED" && "$TTL_ATTRIBUTE" == "expiresAtEpochSeconds" ]]; then
  echo "TTL_ALREADY_CONFIGURED $COORDINATION_TABLE expiresAtEpochSeconds"
elif [[ "$TTL_STATUS" == "ENABLED" && -n "$TTL_ATTRIBUTE" ]]; then
  echo "ERROR: TTL is enabled with unexpected attribute '$TTL_ATTRIBUTE' on $COORDINATION_TABLE." >&2
  exit 2
else
  aws dynamodb update-time-to-live \
    --table-name "$COORDINATION_TABLE" \
    --time-to-live-specification Enabled=true,AttributeName=expiresAtEpochSeconds \
    "${AWS_ARGS[@]}" >/dev/null
  echo "TTL_CONFIGURED $COORDINATION_TABLE expiresAtEpochSeconds"
fi
