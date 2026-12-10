#!/system/bin/sh
# Runs early in boot (before zygote) - prepares Systemless CA store for Android 10-13

MODDIR="${0%/*}"
. "$MODDIR/common/functions.sh"

API=$(get_api_level)
log_msg "post-fs-data.sh started (API=$API, MODDIR=$MODDIR)"

# Ensure LSPosed config exists and is readable
init_xposed_config "$MODDIR"

# For Android 10-13 (API <= 33), Magisk/KSU Magic Mounts $MODDIR/system/etc/security/cacerts
# Sync user CA certs & SkyNet CA into module directory so Magic Mount exposes them as system certs.
mkdir -p "$MODDIR/system/etc/security/cacerts"
sync_extra_certs "$MODDIR/system/etc/security/cacerts" "$MODDIR"

log_msg "post-fs-data.sh completed"
