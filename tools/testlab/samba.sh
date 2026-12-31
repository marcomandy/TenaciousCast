#!/usr/bin/env bash
# Runs a read-only SMB1 test share as a normal user. Docker and root access are not necessary.
# Usage: samba.sh start|stop|restart|status
set -euo pipefail
LAB="${TENACIOUSCAST_LAB:-$HOME/.cache/tenaciouscast-lab}"
VIDEOS="$LAB/videos"
RUN="$LAB/samba-run"
PORT="${SMB_PORT:-1445}"
SMBD="$LAB/samba/usr/sbin/smbd"
export LD_LIBRARY_PATH="/usr/lib/x86_64-linux-gnu/samba"

start() {
  if [ ! -x "$SMBD" ]; then
    # Extract the Ubuntu package into the lab folder. This does not install it.
    mkdir -p "$LAB/debs" "$LAB/samba"
    (cd "$LAB/debs" && apt-get download samba)
    dpkg-deb -x "$LAB"/debs/samba_*.deb "$LAB/samba"
  fi
  mkdir -p "$VIDEOS" "$RUN"/{private,state,cache,lock,pid,ncalrpc}
  chmod 700 "$RUN/private"
  cat > "$RUN/smb.conf" <<CONF
[global]
  server role = standalone server
  server min protocol = NT1
  server max protocol = NT1
  smb ports = $PORT
  map to guest = Bad User
  guest account = $(id -un)
  hosts allow = 127.0.0.1 192.168.0.0/16
  private dir = $RUN/private
  state directory = $RUN/state
  cache directory = $RUN/cache
  lock directory = $RUN/lock
  pid directory = $RUN/pid
  ncalrpc dir = $RUN/ncalrpc
  log file = $RUN/smbd.log
  log level = 1
  disable spoolss = yes
  load printers = no
[videos]
  path = $VIDEOS
  read only = yes
  guest ok = yes
  guest only = yes
CONF
  "$SMBD" -D -s "$RUN/smb.conf"
  sleep 1
  status
}

stop() {
  [ -f "$RUN/pid/smbd.pid" ] || { echo "Samba does not run"; return 0; }
  # The process group includes the connections of the clients.
  kill -- "-$(cat "$RUN/pid/smbd.pid")" 2>/dev/null || kill "$(cat "$RUN/pid/smbd.pid")" || true
  rm -f "$RUN/pid/smbd.pid"
  sleep 1
  echo "Samba stopped"
}

status() {
  smbclient -s "$RUN/smb.conf" --option='client min protocol=NT1' --option='client max protocol=NT1' \
    -N -p "$PORT" //127.0.0.1/videos -c 'ls'
}

case "${1:-}" in
  start) start ;;
  stop) stop ;;
  restart) stop; start ;;
  status) status ;;
  *) echo "Usage: $0 start|stop|restart|status" >&2; exit 2 ;;
esac
