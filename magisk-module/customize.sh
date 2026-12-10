#!/system/bin/sh
# SkyNet Trust & CA Helper - Magisk / KernelSU / APatch Installer

SKIPUNZIP=0

ui_print "=========================================="
ui_print "   SkyNet Trust & CA Helper (Magisk)      "
ui_print "=========================================="

API=$(getprop ro.build.version.sdk)
ui_print "- Android API Level: $API"

if [ "$KSU" = "true" ]; then
  ui_print "- Root Framework: KernelSU ($KSU_VER)"
elif [ "$APATCH" = "true" ]; then
  ui_print "- Root Framework: APatch ($APATCH_VER)"
else
  ui_print "- Root Framework: Magisk ($MAGISK_VER)"
fi

if [ "$API" -lt 29 ]; then
  ui_print "! Warning: Recommended Android 10 (API 29) or higher."
fi

# Preserve any existing SkyNet CA certificates installed previously
OLD_MOD_CERTS="/data/adb/modules/skynet_ca/system/etc/security/cacerts"
if [ -d "$OLD_MOD_CERTS" ]; then
  ui_print "- Preserving existing certificates from previous installation..."
  mkdir -p "$MODPATH/system/etc/security/cacerts"
  for f in "$OLD_MOD_CERTS"/*.0; do
    [ -f "$f" ] || continue
    cp -f "$f" "$MODPATH/system/etc/security/cacerts/"
  done
fi

# Create optional custom certs drop-in folder
mkdir -p "$MODPATH/certs"

# Initialize default Xposed JustTrustMe config
SKYNET_DATA_DIR="/data/local/tmp/skynet"
mkdir -p "$SKYNET_DATA_DIR"
chmod 755 "$SKYNET_DATA_DIR"
if [ ! -f "$SKYNET_DATA_DIR/xposed_config.properties" ]; then
  cp -f "$MODPATH/config/xposed_config.properties.default" "$SKYNET_DATA_DIR/xposed_config.properties"
  chmod 644 "$SKYNET_DATA_DIR/xposed_config.properties"
  ui_print "- Created default LSPosed config: $SKYNET_DATA_DIR/xposed_config.properties"
else
  ui_print "- Keeping existing LSPosed config: $SKYNET_DATA_DIR/xposed_config.properties"
fi

# Set script permissions
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/post-fs-data.sh" 0 0 0755
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/sync_now.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755
set_perm "$MODPATH/common/functions.sh" 0 0 0755

ui_print "- Installation complete!"
ui_print "- Reboot to activate system CA store sync."
ui_print "- Enable SkyNet in LSPosed Manager for SSL Pinning bypass."
