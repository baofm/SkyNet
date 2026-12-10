#!/system/bin/sh
# Trigger immediate CA trust store sync without rebooting.
# Usage: su -mm -c "sh /data/adb/modules/skynet_ca/sync_now.sh"

MODDIR="${0%/*}"
. "$MODDIR/common/functions.sh"

API=$(get_api_level)
log_msg "Manual sync_now.sh triggered (API=$API)"

init_xposed_config "$MODDIR"
sync_extra_certs "$MODDIR/system/etc/security/cacerts" "$MODDIR"

if [ "$API" -ge 34 ] || [ -d "$APEX_CERTS_DIR" ]; then
  mount_apex_cacerts "$MODDIR"
else
  # Live tmpfs overlay for Android 10-13 so new certs take effect immediately
  TMP_CA="/data/local/tmp/skynet_sys_cacerts_tmp"
  rm -rf "$TMP_CA" 2>/dev/null
  mkdir -p "$TMP_CA"
  cp -f "$SYS_CERTS_DIR"/* "$TMP_CA"/ 2>/dev/null || true
  cp -f "$MODDIR/system/etc/security/cacerts"/*.0 "$TMP_CA"/ 2>/dev/null || true
  mount -t tmpfs -o mode=755 tmpfs "$SYS_CERTS_DIR"
  cp -f "$TMP_CA"/* "$SYS_CERTS_DIR"/ 2>/dev/null || true
  chown -R 0:0 "$SYS_CERTS_DIR" 2>/dev/null
  chmod 755 "$SYS_CERTS_DIR" 2>/dev/null
  chmod 644 "$SYS_CERTS_DIR"/* 2>/dev/null
  chcon -R u:object_r:system_file:s0 "$SYS_CERTS_DIR" 2>/dev/null || true
  rm -rf "$TMP_CA" 2>/dev/null
  log_msg "Live tmpfs mounted on $SYS_CERTS_DIR"
fi

echo "SkyNet CA sync complete (API=$API)."
