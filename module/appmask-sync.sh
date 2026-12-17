#!/system/bin/sh
#
# Mirrors the AppMask policy from its root-only home to the one place
# system_server can read it, and does it atomically so a reader never sees a
# half-written list. Called from service.sh at boot and from the WebUI after an
# edit.
#
# The mirror is world-readable by design: system_server runs as the system user
# and has no business asking root for a file on every package query. The list
# itself has to be kept free of anything an app could monetise - package names
# only.

MODDIR=${0%/*}
SRC_DIR=/data/adb/nomount/appmask
DST_DIR=/data/system/nomount_appmask
SRC="$SRC_DIR/policy"
DST="$DST_DIR/policy"

umask 077

mkdir -p "$SRC_DIR" || exit 1
[ -f "$SRC" ] || : > "$SRC" || exit 1

mkdir -p "$DST_DIR" || exit 1
# umask 077 above is right for the source under /data/adb, and wrong here: system_server
# is the system user, and a 0700 root directory makes every file below it unreadable to
# the one process the mirror exists for. Group system, world-traversable.
chmod 0755 "$DST_DIR" || exit 1
chown 0:1000 "$DST_DIR" 2>/dev/null || true
command -v restorecon >/dev/null 2>&1 && restorecon -R "$DST_DIR" 2>/dev/null

# Pine's hook engine needs libpine.so, and system_server can only read it from
# here: /data/adb belongs to root and the framework is not allowed in.
LIB_SRC="$MODDIR/jni"
if [ -d "$LIB_SRC" ]; then
    rm -rf "$DST_DIR/jni"
    cp -R "$LIB_SRC" "$DST_DIR/jni" || exit 1
    find "$DST_DIR/jni" -type f -exec chown 0:1000 {} + 2>/dev/null || true
    find "$DST_DIR/jni" -type f -exec chmod 0644 {} + || exit 1
    find "$DST_DIR/jni" -type d -exec chmod 0755 {} + || exit 1
fi

if [ -f "$SRC" ] && [ -s "$SRC" ]; then
    TMP="$DST.tmp.$$"
    cat "$SRC" > "$TMP" || { rm -f "$TMP"; exit 1; }
    chown 0:1000 "$TMP" 2>/dev/null || true
    chmod 0644 "$TMP" || { rm -f "$TMP"; exit 1; }
    mv -f "$TMP" "$DST" || { rm -f "$TMP"; exit 1; }
else
    : > "$DST" || exit 1
    chown 0:1000 "$DST" 2>/dev/null || true
    chmod 0644 "$DST" || exit 1
fi
exit 0
