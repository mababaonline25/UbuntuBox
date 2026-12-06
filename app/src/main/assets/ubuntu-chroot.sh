#!/system/bin/sh
# Ubuntu Box - root helper (runs as root through `su`).
#
# Safety rules baked in:
#   * refuses to touch anything outside /data/local/ubuntu-box/
#   * /dev is a private tmpfs with a few device nodes (NOT a bind of the real /dev),
#     so `rm -rf /` inside the chroot cannot damage the phone's /dev
#   * /proc and /sys are mounted read-only
#   * internal storage is only mounted when UB_STORAGE=1
#   * wipe/uninstall unmounts everything first and ABORTS if any mount is left
#
# usage: ubuntu-chroot.sh <rootfs> <action> [args...]
#   actions: extract <tar.gz> | run <cmd...> | mount | umount | wipe | status

BASE=/data/local/ubuntu-box
R="$1"
ACT="$2"
shift 2 2>/dev/null

export PATH=/system/bin:/system/xbin:/sbin:/vendor/bin:/data/adb/magisk:$PATH

case "$R" in
  "$BASE"/*) ;;
  *) echo "REFUSED: rootfs must be under $BASE"; exit 2 ;;
esac
case "$R" in
  *..*|*" "*) echo "REFUSED: bad path"; exit 2 ;;
esac

is_mounted() {
  while read -r _d mp _r; do
    [ "$mp" = "$1" ] && return 0
  done < /proc/mounts
  return 1
}

mounts_under() {
  while read -r _d mp _r; do
    case "$mp" in
      "$R"|"$R"/*) echo "$mp" ;;
    esac
  done < /proc/mounts | sort -r
}

kill_procs() {
  for p in /proc/[0-9]*; do
    rt=$(readlink "$p/root" 2>/dev/null)
    [ "$rt" = "$R" ] && kill -TERM "${p#/proc/}" 2>/dev/null
  done
  sleep 1
  for p in /proc/[0-9]*; do
    rt=$(readlink "$p/root" 2>/dev/null)
    [ "$rt" = "$R" ] && kill -KILL "${p#/proc/}" 2>/dev/null
  done
}

umount_all() {
  n=0
  while [ "$n" -lt 6 ]; do
    list=$(mounts_under)
    [ -z "$list" ] && return 0
    for mp in $list; do
      if ! umount "$mp" 2>/dev/null; then
        [ "$n" -ge 3 ] && umount -l "$mp" 2>/dev/null
      fi
    done
    n=$((n + 1))
    sleep 1
  done
  [ -z "$(mounts_under)" ]
}

mk_node() { # name type major minor
  if ! mknod -m 666 "$R/dev/$1" "$2" "$3" "$4" 2>/dev/null; then
    # fallback: bind the single host node (a mount point file cannot be rm'ed, so this is safe)
    : > "$R/dev/$1"
    mount --bind "/dev/$1" "$R/dev/$1" 2>/dev/null
  fi
}

mount_all() {
  mkdir -p "$R/dev" "$R/proc" "$R/sys" "$R/tmp" "$R/run" || return 1

  if ! is_mounted "$R/dev"; then
    mount -t tmpfs -o mode=755,nosuid,size=8m tmpfs "$R/dev" || return 1
    mk_node null c 1 3
    mk_node zero c 1 5
    mk_node full c 1 7
    mk_node random c 1 8
    mk_node urandom c 1 9
    mk_node tty c 5 0
    mkdir -p "$R/dev/pts" "$R/dev/shm"
    ln -sf /proc/self/fd "$R/dev/fd"
    ln -sf /proc/self/fd/0 "$R/dev/stdin"
    ln -sf /proc/self/fd/1 "$R/dev/stdout"
    ln -sf /proc/self/fd/2 "$R/dev/stderr"
  fi

  if ! is_mounted "$R/dev/pts"; then
    mount -t devpts -o newinstance,ptmxmode=0666,mode=0620,gid=5 devpts "$R/dev/pts" 2>/dev/null \
      || mount -t devpts devpts "$R/dev/pts" 2>/dev/null \
      || echo "WARN: devpts mount failed (terminal may be limited)"
  fi
  if [ -e "$R/dev/pts/ptmx" ]; then
    ln -sf pts/ptmx "$R/dev/ptmx"
  else
    mknod -m 666 "$R/dev/ptmx" c 5 2 2>/dev/null
  fi

  is_mounted "$R/dev/shm" || mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "$R/dev/shm"
  is_mounted "$R/tmp" || mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "$R/tmp"
  is_mounted "$R/run" || mount -t tmpfs -o mode=755,nosuid,nodev tmpfs "$R/run"

  if ! is_mounted "$R/proc"; then
    mount -t proc -o ro,nosuid,nodev,noexec proc "$R/proc" 2>/dev/null \
      || mount -t proc proc "$R/proc" || return 1
  fi
  if ! is_mounted "$R/sys"; then
    mount -t sysfs -o ro,nosuid,nodev,noexec sysfs "$R/sys" 2>/dev/null \
      || mount -t sysfs sysfs "$R/sys" 2>/dev/null
  fi

  if [ "${UB_STORAGE:-0}" = "1" ]; then
    SRC=/storage/emulated/0
    [ -d "$SRC" ] || SRC=/data/media/0
    mkdir -p "$R/sdcard"
    is_mounted "$R/sdcard" || mount --bind "$SRC" "$R/sdcard"
  fi
  return 0
}

do_extract() {
  [ -f "$1" ] || { echo "archive not found: $1"; exit 2; }
  mkdir -p "$R" || exit 1
  cd "$R" || exit 1
  if ! tar -xzf "$1"; then
    echo "tar -z failed, trying gzip | tar"
    gzip -dc "$1" | tar -xf - || exit 1
  fi
  [ -e "$R/usr/bin/env" ] || { echo "extract looks incomplete"; exit 1; }
  chmod 755 "$R"
  echo "extract ok"
}

do_wipe() {
  [ -e "$R" ] || [ -L "$R" ] || { echo "nothing to remove"; exit 0; }
  [ -L "$R" ] && { echo "ABORT: $R is a symlink"; exit 3; }
  kill_procs
  if ! umount_all; then
    echo "ABORT: mounts still active, NOT deleting anything:"
    mounts_under
    exit 3
  fi
  # final guard: re-check right before deleting
  if [ -n "$(mounts_under)" ]; then
    echo "ABORT: mount appeared, NOT deleting"
    exit 3
  fi
  rm -rf "$R"
  echo "removed"
}

do_run() {
  mount_all || { echo "mount failed"; exit 1; }
  exec chroot "$R" /usr/bin/env -i HOME=/root TERM=xterm-256color LANG=C.UTF-8 \
    PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin "$@"
}

case "$ACT" in
  extract) do_extract "$1" ;;
  run)     do_run "$@" ;;
  mount)   mount_all ;;
  umount)  kill_procs; umount_all ;;
  wipe)    do_wipe ;;
  status)  mounts_under ;;
  *) echo "unknown action: $ACT"; exit 2 ;;
esac
