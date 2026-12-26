#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

if ! command -v java >/dev/null 2>&1; then
  echo "[ERROR] java not found on PATH."
  exit 1
fi

if [[ ! -f "TomatoLiveBackend.jar" ]]; then
  echo "[ERROR] TomatoLiveBackend.jar not found in $(pwd)"
  exit 1
fi

if [[ ! -f "application.properties" ]]; then
  echo "[ERROR] application.properties not found in $(pwd)"
  exit 1
fi

mkdir -p logs

echo "Starting Tomato Live using $(pwd)/application.properties ..."
exec java -Xms256m -Xmx768m -jar TomatoLiveBackend.jar \
  --spring.config.additional-location=file:./application.properties
