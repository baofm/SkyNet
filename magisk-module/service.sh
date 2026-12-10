#!/system/bin/sh
# Runs in late_start service mode - handles Android 14+ Conscrypt APEX CA mounting

MODDIR="${0%/*}"
. "$MODDIR/common/functions.sh"

API=$(get_api_level)
log_msg "service.sh started (API=$API)"

# Wait for boot completion (max 60s)
WAIT=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$WAIT" -lt 60 ]; do
  sleep 1
  WAIT=$((WAIT + 1))
done

# Re-verify Xposed config permissions after /data is fully unlocked
init_xposed_config "$MODDIR"

# Re-sync certs in case /data/misc/user/0/cacerts-added wasn't unlocked during post-fs-data
sync_extra_certs "$MODDIR/system/etc/security/cacerts" "$MODDIR"

if [ "$API" -ge 34 ] || [ -d "$APEX_CERTS_DIR" ]; then
  # Android 14+ (API 34+): mount merged certs onto /apex/com.android.conscrypt/cacerts
  mount_apex_cacerts "$MODDIR"
else
  # Android 10-13 fallback: if Magic Mount didn't pick up newly added user certs after unlock,
  # overlay /system/etc/security/cacerts via tmpfs if needed.
  log_msg "Android API $API uses Magic Mount ($SYS_CERTS_DIR)"
fi

log_msg "service.sh completed"
