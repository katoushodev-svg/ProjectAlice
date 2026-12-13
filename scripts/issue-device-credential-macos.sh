#!/usr/bin/env bash
# Issue one new Device Credential through the local administration CLI.

set +x
set -Eeuo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
BACKEND_DIR="${PROJECT_ALICE_BACKEND_DIR:-${SCRIPT_DIR}/../backend}"

fail() {
  printf '[ERROR] %s\n' "$1" >&2
  exit 1
}

if [[ "$#" -gt 1 ]]; then
  fail "Usage: $0 [DEVICE_NAME]"
fi

DEVICE_NAME="${1:-}"
if [[ -z "$DEVICE_NAME" ]]; then
  printf '端末名を入力してください: ' >&2
  IFS= read -r DEVICE_NAME || fail "端末名を読み取れませんでした。"
fi
[[ -n "$DEVICE_NAME" ]] || fail "端末名が空です。"
[[ "$DEVICE_NAME" != *,* ]] || fail "端末名にカンマは使用できません。"

[[ -d "$BACKEND_DIR" ]] || fail "Backendディレクトリが見つかりません。"
[[ -x "$BACKEND_DIR/mvnw" ]] || fail "BackendのMaven Wrapperがないか、実行権限がありません。"
cd "$BACKEND_DIR" || fail "Backendディレクトリへ移動できません。"
command -v java >/dev/null 2>&1 || fail "JDK 25のjavaコマンドがPATHにありません。"
command -v lsof >/dev/null 2>&1 || fail "macOS標準のlsofが見つかりません。"
command -v curl >/dev/null 2>&1 || fail "curlが見つかりません。"
command -v base64 >/dev/null 2>&1 || fail "base64が見つかりません。"

JAVA_VERSION_OUTPUT="$(java -version 2>&1)" || fail "java -versionに失敗しました。"
JAVA_MAJOR="$(printf '%s\n' "$JAVA_VERSION_OUTPUT" | sed -nE '1s/.*version "([0-9]+).*/\1/p')"
[[ "$JAVA_MAJOR" == 25 ]] || fail "JDK 25が必要です。"

if lsof -nP -iTCP:8080 -sTCP:LISTEN >/dev/null 2>&1; then
  fail "8080番ポートが使用中です。Credential発行前に通常Backendを停止してください。"
fi

ALICE_DYNAMODB_ENDPOINT="${ALICE_DYNAMODB_ENDPOINT:-http://localhost:8000}"
if [[ ! "$ALICE_DYNAMODB_ENDPOINT" =~ ^http://(localhost|127\.0\.0\.1|\[::1\])(:[0-9]{1,5})?$ ]]; then
  fail "ALICE_DYNAMODB_ENDPOINTはHTTPのloopback URLだけ指定できます。"
fi

DYNAMODB_HTTP_STATUS="$(curl --silent --show-error --max-time 3 --output /dev/null \
  --write-out '%{http_code}' "$ALICE_DYNAMODB_ENDPOINT")" \
  || fail "DynamoDB Localに接続できません。起動状態を確認してください。"
[[ "$DYNAMODB_HTTP_STATUS" =~ ^[1-4][0-9]{2}$ ]] \
  || fail "DynamoDB Localから有効なHTTP応答がありません。"

export ALICE_DYNAMODB_ENDPOINT
export AWS_REGION="ap-northeast-1"
export AWS_ACCESS_KEY_ID="local"
export AWS_SECRET_ACCESS_KEY="local"
export ALICE_MEMORY_DYNAMODB_TABLE_NAME="${ALICE_MEMORY_DYNAMODB_TABLE_NAME:-project-alice-memory-local}"
export ALICE_AUDIT_EVENT_DYNAMODB_TABLE_NAME="${ALICE_AUDIT_EVENT_DYNAMODB_TABLE_NAME:-project-alice-audit-event-local}"
export ALICE_AUDIT_COORDINATION_DYNAMODB_TABLE_NAME="${ALICE_AUDIT_COORDINATION_DYNAMODB_TABLE_NAME:-project-alice-audit-coordination-local}"

ALICE_FIXED_OWNER_USER_ID="${ALICE_FIXED_OWNER_USER_ID:-}"
if [[ -z "$ALICE_FIXED_OWNER_USER_ID" ]]; then
  printf 'ALICE_FIXED_OWNER_USER_ID (入力非表示): ' >&2
  IFS= read -r -s ALICE_FIXED_OWNER_USER_ID || fail "Owner IDを読み取れませんでした。"
  printf '\n' >&2
fi
[[ -n "${ALICE_FIXED_OWNER_USER_ID//[[:space:]]/}" ]] || fail "Owner IDが空です。"
export ALICE_FIXED_OWNER_USER_ID

ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION="${ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION:-}"
if [[ -z "$ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION" ]]; then
  printf 'Digest鍵のWrite Version: ' >&2
  IFS= read -r ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION \
    || fail "Write Versionを読み取れませんでした。"
fi
[[ "$ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION" =~ ^[1-9][0-9]{0,8}$ ]] \
  || fail "Write Versionは1から始まる整数で指定してください。"
(( ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION <= 1000000 )) \
  || fail "Write Versionが許容範囲を超えています。"
export ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION

WRITE_KEY_ENV="ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V${ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION}_BASE64"
WRITE_KEY_VALUE="$(printenv "$WRITE_KEY_ENV" 2>/dev/null || true)"
if [[ -z "$WRITE_KEY_VALUE" ]]; then
  printf '%s (入力非表示): ' "$WRITE_KEY_ENV" >&2
  IFS= read -r -s WRITE_KEY_VALUE || fail "Digest鍵を読み取れませんでした。"
  printf '\n' >&2
fi
export "$WRITE_KEY_ENV=$WRITE_KEY_VALUE"
unset WRITE_KEY_VALUE

# Validate every exported digest-key variable without printing its value.
KEY_ENV_NAMES="$(compgen -e | grep -E '^ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V[1-9][0-9]{0,8}_BASE64$' || true)"
KEY_COUNT=0
while IFS= read -r KEY_ENV_NAME; do
  [[ -n "$KEY_ENV_NAME" ]] || continue
  KEY_VERSION="${KEY_ENV_NAME#ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V}"
  KEY_VERSION="${KEY_VERSION%_BASE64}"
  [[ "$KEY_VERSION" =~ ^[1-9][0-9]{0,8}$ ]] \
    || fail "Digest鍵の環境変数名が不正です。"
  (( KEY_VERSION <= ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION )) \
    || fail "Write Versionより新しいDigest鍵が設定されています。"
  KEY_COUNT=$((KEY_COUNT + 1))
  KEY_VALUE="$(printenv "$KEY_ENV_NAME" 2>/dev/null || true)"
  [[ -n "$KEY_VALUE" ]] || fail "Digest鍵が空です。"
  if ! KEY_BYTES="$(printf '%s' "$KEY_VALUE" | base64 -D 2>/dev/null | wc -c | tr -d '[:space:]')"; then
    unset KEY_VALUE
    fail "Digest鍵が有効なBase64ではありません。"
  fi
  unset KEY_VALUE
  [[ "$KEY_BYTES" =~ ^[0-9]+$ ]] && (( KEY_BYTES >= 32 )) \
    || fail "Digest鍵はBase64デコード後に32バイト以上必要です。"
done <<< "$KEY_ENV_NAMES"
(( KEY_COUNT > 0 && KEY_COUNT <= 2 )) \
  || fail "有効なDigest鍵は1個または2個設定してください。"

printf '端末名「%s」のCredentialを新規発行します。続行する場合は issue と入力してください: ' \
  "$DEVICE_NAME" >&2
IFS= read -r ISSUE_CONFIRMATION || fail "確認入力を読み取れませんでした。"
[[ "$ISSUE_CONFIRMATION" == issue ]] || fail "発行をキャンセルしました。"

# spring-boot.run.arguments is parsed as a command line, so separate arguments
# with spaces (not commas). Quote the device name as one application argument.
DEVICE_NAME_ARGUMENT="${DEVICE_NAME//\\/\\\\}"
DEVICE_NAME_ARGUMENT="${DEVICE_NAME_ARGUMENT//\"/\\\"}"
exec ./mvnw spring-boot:run \
  "-Dspring-boot.run.arguments=device-credential-admin issue \"${DEVICE_NAME_ARGUMENT}\""
