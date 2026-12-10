#!/usr/bin/env bash
set -euo pipefail

MODULE_ROOT="$(cd "$(dirname "$0")" && pwd)"
DIST_DIR="$MODULE_ROOT/dist"
STAGING_DIR="$DIST_DIR/_staging"
OUTPUT_ZIP="$DIST_DIR/skynet-trust-magisk.zip"

rm -rf "$STAGING_DIR" "$OUTPUT_ZIP"
mkdir -p "$STAGING_DIR"

INCLUDE_ITEMS=(
  META-INF
  common
  config
  system
  module.prop
  customize.sh
  post-fs-data.sh
  service.sh
  sync_now.sh
  uninstall.sh
)

for item in "${INCLUDE_ITEMS[@]}"; do
  if [ -e "$MODULE_ROOT/$item" ]; then
    cp -a "$MODULE_ROOT/$item" "$STAGING_DIR/"
  fi
done

# Ensure Unix LF line endings on scripts
find "$STAGING_DIR" -type f \( -name "*.sh" -o -name "*.prop" -o -name "*.default" -o -name "update-binary" -o -name "updater-script" \) -exec sed -i 's/\r$//' {} +

(
  cd "$STAGING_DIR"
  zip -r9 "$OUTPUT_ZIP" . >/dev/null
)

rm -rf "$STAGING_DIR"
echo "Built Magisk module zip: $OUTPUT_ZIP"
