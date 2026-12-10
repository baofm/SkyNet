#!/system/bin/sh
# Cleanup temporary files created by SkyNet Trust & CA Helper

rm -rf /data/local/tmp/skynet_apex_cacerts 2>/dev/null
rm -f /data/local/tmp/skynet/magisk_module.log 2>/dev/null
