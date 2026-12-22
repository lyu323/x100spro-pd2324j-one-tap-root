#!/system/bin/sh
# 在 KernelSU 已经 late-load 之后加载 inforcqb/susfs4ksu-for-lkm 的 guard LKM。
# 由 su 域执行；失败不改变已加载的 KernelSU 状态。
DIR=/data/local/tmp/tr99491-hal-v2
KO="$DIR/susfs_guard_lkm-android14-6.1.ko"
LOADER="$DIR/susfs_insmod"
LOG="$DIR/susfs_guard-load.log"
ATTEMPTED="$DIR/susfs-attempted"

if [ -f "$DIR/no-susfs" ]; then
  echo "[susfs] skip: $DIR/no-susfs"
  exit 0
fi
if [ -d /sys/module/susfs_guard_lkm ] || [ -e /proc/susfs_path ]; then
  echo "[susfs] already present"
  exit 0
fi
if [ -f "$ATTEMPTED" ]; then
  echo "[susfs] already attempted this boot; skip retry"
  exit 1
fi
if [ ! -x "$LOADER" ]; then
  echo "[susfs] loader missing or not executable: $LOADER"
  exit 1
fi
if [ ! -r "$KO" ]; then
  echo "[susfs] guard ko missing: $KO"
  exit 1
fi

echo "[susfs] loading guard LKM (probe map + finit_module)"
echo "preamble: enforce=$(getenforce 2>/dev/null) kptr=$(cat /proc/sys/kernel/kptr_restrict 2>&1)" > "$LOG"
if command -v timeout >/dev/null 2>&1; then
  timeout 75 "$LOADER" -p -f "$KO" expose_proc=1 >>"$LOG" 2>&1
  rc=$?
else
  "$LOADER" -p -f "$KO" expose_proc=1 >>"$LOG" 2>&1
  rc=$?
fi
echo "rc=$rc" > "$ATTEMPTED"
echo "post: enforce=$(getenforce 2>/dev/null) kptr=$(cat /proc/sys/kernel/kptr_restrict 2>&1)" >> "$LOG"
echo "[susfs] loader rc=$rc"
tail -n 40 "$LOG" 2>/dev/null
if [ "$rc" -eq 0 ] && [ -d /sys/module/susfs_guard_lkm ]; then
  echo "[susfs] guard live"
  exit 0
fi
echo "[susfs] guard load failed"
exit "${rc:-1}"
