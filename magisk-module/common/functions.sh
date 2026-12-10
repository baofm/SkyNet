#!/system/bin/sh
# SkyNet Trust & CA Helper - Shared Shell Functions

SKYNET_DATA_DIR="/data/local/tmp/skynet"
SKYNET_CA_CERT="$SKYNET_DATA_DIR/ca/skynet_ca.crt"
SKYNET_XPOSED_CFG="$SKYNET_DATA_DIR/xposed_config.properties"
SKYNET_LOG="$SKYNET_DATA_DIR/magisk_module.log"

USER_CERTS_DIR="/data/misc/user/0/cacerts-added"
SYS_CERTS_DIR="/system/etc/security/cacerts"
APEX_CERTS_DIR="/apex/com.android.conscrypt/cacerts"
APEX_STAGING_DIR="/data/local/tmp/skynet_apex_cacerts"

log_msg() {
  mkdir -p "$SKYNET_DATA_DIR" 2>/dev/null
  # Truncate log if larger than 256KB
  if [ -f "$SKYNET_LOG" ]; then
    SIZE=$(wc -c < "$SKYNET_LOG" 2>/dev/null || echo 0)
    if [ "$SIZE" -gt 262144 ] 2>/dev/null; then
      tail -n 200 "$SKYNET_LOG" > "${SKYNET_LOG}.tmp" 2>/dev/null && mv -f "${SKYNET_LOG}.tmp" "$SKYNET_LOG"
    fi
  fi
  echo "$(date '+%Y-%m-%d %H:%M:%S') [SkyNet-CA] $1" >> "$SKYNET_LOG" 2>/dev/null
}

get_api_level() {
  getprop ro.build.version.sdk 2>/dev/null || echo 0
}

# Compute Android <hash>.0 filename for a PEM cert if openssl is available
compute_cert_hash_name() {
  CERT_FILE="$1"
  if command -v openssl >/dev/null 2>&1; then
    HASH=$(openssl x509 -inform PEM -subject_hash_old -noout -in "$CERT_FILE" 2>/dev/null)
    if [ -n "$HASH" ]; then
      echo "${HASH}.0"
      return 0
    fi
  fi
  return 1
}

# Copy a PEM/CRT cert into target directory as <hash>.0
install_pem_cert() {
  SRC_CERT="$1"
  DST_DIR="$2"
  [ -f "$SRC_CERT" ] || return 1

  HASH_NAME=$(compute_cert_hash_name "$SRC_CERT")
  if [ -n "$HASH_NAME" ]; then
    cp -f "$SRC_CERT" "$DST_DIR/$HASH_NAME"
    chmod 644 "$DST_DIR/$HASH_NAME"
    chown 0:0 "$DST_DIR/$HASH_NAME" 2>/dev/null
    log_msg "Installed PEM cert $(basename "$SRC_CERT") -> $HASH_NAME"
    return 0
  else
    log_msg "Warning: openssl not found; cannot hash $(basename "$SRC_CERT") automatically"
    return 1
  fi
}

# Sync user CA certs, custom module certs, and SkyNet CA into target directory
sync_extra_certs() {
  DST_DIR="$1"
  MOD_ROOT="$2"
  mkdir -p "$DST_DIR"
  COUNT=0

  # 1. User-installed CA certificates (/data/misc/user/0/cacerts-added)
  if [ -d "$USER_CERTS_DIR" ]; then
    for f in "$USER_CERTS_DIR"/*; do
      [ -f "$f" ] || continue
      cp -f "$f" "$DST_DIR/" 2>/dev/null && COUNT=$((COUNT + 1))
    done
  fi

  # 2. Custom certificates dropped into $MODDIR/certs/
  if [ -d "$MOD_ROOT/certs" ]; then
    for f in "$MOD_ROOT/certs"/*; do
      [ -f "$f" ] || continue
      case "$f" in
        *.0)
          cp -f "$f" "$DST_DIR/" 2>/dev/null && COUNT=$((COUNT + 1))
          ;;
        *.crt|*.pem|*.cer)
          install_pem_cert "$f" "$DST_DIR" && COUNT=$((COUNT + 1))
          ;;
      esac
    done
  fi

  # 3. Persisted certs in $MODDIR/system/etc/security/cacerts/
  if [ -d "$MOD_ROOT/system/etc/security/cacerts" ] && [ "$DST_DIR" != "$MOD_ROOT/system/etc/security/cacerts" ]; then
    for f in "$MOD_ROOT/system/etc/security/cacerts"/*.0; do
      [ -f "$f" ] || continue
      cp -f "$f" "$DST_DIR/" 2>/dev/null && COUNT=$((COUNT + 1))
    done
  fi

  # 4. SkyNet daemon CA certificate (/data/local/tmp/skynet/ca/skynet_ca.crt)
  if [ -f "$SKYNET_CA_CERT" ]; then
    install_pem_cert "$SKYNET_CA_CERT" "$DST_DIR" && COUNT=$((COUNT + 1))
  fi

  # Remove placeholder if present
  rm -f "$DST_DIR/.placeholder" 2>/dev/null

  chown -R 0:0 "$DST_DIR" 2>/dev/null
  chmod 755 "$DST_DIR" 2>/dev/null
  chmod 644 "$DST_DIR"/* 2>/dev/null
  chcon -R u:object_r:system_file:s0 "$DST_DIR" 2>/dev/null || true

  log_msg "Synced $COUNT extra cert entries into $DST_DIR"
}

# Initialize default Xposed config with world-readable permissions for scoped apps
init_xposed_config() {
  MOD_ROOT="$1"
  mkdir -p "$SKYNET_DATA_DIR" 2>/dev/null
  chmod 755 "$SKYNET_DATA_DIR" 2>/dev/null

  if [ ! -f "$SKYNET_XPOSED_CFG" ] && [ -f "$MOD_ROOT/config/xposed_config.properties.default" ]; then
    cp -f "$MOD_ROOT/config/xposed_config.properties.default" "$SKYNET_XPOSED_CFG"
    log_msg "Initialized default Xposed config at $SKYNET_XPOSED_CFG"
  fi

  if [ -f "$SKYNET_XPOSED_CFG" ]; then
    chmod 644 "$SKYNET_XPOSED_CFG" 2>/dev/null
  fi
}

# Mount merged CA store onto Android 14+ Conscrypt APEX & inject into zygote namespaces
mount_apex_cacerts() {
  MOD_ROOT="$1"
  if [ ! -d "$APEX_CERTS_DIR" ]; then
    log_msg "APEX cacerts dir not found ($APEX_CERTS_DIR), skipping APEX mount"
    return 0
  fi

  log_msg "Preparing Android 14+ Conscrypt APEX cacerts mount..."

  # Stage merged certificates in a clean directory
  rm -rf "$APEX_STAGING_DIR" 2>/dev/null
  mkdir -p "$APEX_STAGING_DIR"

  # Copy existing APEX system certs first
  cp -a "$APEX_CERTS_DIR"/. "$APEX_STAGING_DIR"/ 2>/dev/null || cp -f "$APEX_CERTS_DIR"/* "$APEX_STAGING_DIR"/ 2>/dev/null

  # Overlay user certs, module certs, and SkyNet CA
  sync_extra_certs "$APEX_STAGING_DIR" "$MOD_ROOT"

  # Preserve APEX SELinux context if chcon --reference is supported
  chcon --reference="$APEX_CERTS_DIR" "$APEX_STAGING_DIR" 2>/dev/null || \
    chcon -R u:object_r:system_file:s0 "$APEX_STAGING_DIR" 2>/dev/null || true
  chmod 755 "$APEX_STAGING_DIR"
  chmod 644 "$APEX_STAGING_DIR"/* 2>/dev/null

  # Mount tmpfs over /apex/com.android.conscrypt/cacerts in current (global) namespace
  umount "$APEX_CERTS_DIR" 2>/dev/null || true
  if mount -t tmpfs -o mode=755 tmpfs "$APEX_CERTS_DIR"; then
    cp -a "$APEX_STAGING_DIR"/. "$APEX_CERTS_DIR"/ 2>/dev/null || cp -f "$APEX_STAGING_DIR"/* "$APEX_CERTS_DIR"/
    chown -R 0:0 "$APEX_CERTS_DIR" 2>/dev/null
    chmod 755 "$APEX_CERTS_DIR" 2>/dev/null
    chmod 644 "$APEX_CERTS_DIR"/* 2>/dev/null
    chcon -R u:object_r:system_file:s0 "$APEX_CERTS_DIR" 2>/dev/null || true
    log_msg "Mounted tmpfs on $APEX_CERTS_DIR in global mount namespace"
  else
    log_msg "ERROR: Failed to mount tmpfs on $APEX_CERTS_DIR"
    return 1
  fi

  # Inject bind-mount into zygote / zygote64 / system_server mount namespaces (Android 14+ requirement)
  if command -v nsenter >/dev/null 2>&1; then
    ZYGOTE_PIDS=$(pidof zygote zygote64 2>/dev/null)
    INJECTED=0
    for ZPID in $ZYGOTE_PIDS; do
      nsenter --mount="/proc/$ZPID/ns/mnt" -- /bin/mount --bind "$APEX_CERTS_DIR" "$APEX_CERTS_DIR" 2>/dev/null || \
        nsenter --mount="/proc/$ZPID/ns/mnt" -- mount --bind "$APEX_CERTS_DIR" "$APEX_CERTS_DIR" 2>/dev/null
      if [ $? -eq 0 ]; then
        INJECTED=$((INJECTED + 1))
        log_msg "Bind-mounted $APEX_CERTS_DIR into zygote PID=$ZPID"
      fi

      # Also propagate into already-running child processes of this zygote
      for CPID in $(ps -o pid,ppid 2>/dev/null | awk -v p="$ZPID" '$2 == p {print $1}'); do
        nsenter --mount="/proc/$CPID/ns/mnt" -- mount --bind "$APEX_CERTS_DIR" "$APEX_CERTS_DIR" 2>/dev/null || true
      done
    done
    log_msg "APEX mount namespace injection completed (zygotes injected: $INJECTED)"
  else
    log_msg "Warning: nsenter not found; newly started apps may need reboot or global namespace"
  fi

  # Cleanup staging copy
  rm -rf "$APEX_STAGING_DIR" 2>/dev/null
  return 0
}
