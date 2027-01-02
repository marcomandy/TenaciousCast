#!/usr/bin/env bash
# Runs SMB1 test shares as a normal user. Docker and root access are not necessary.
# Share "videos": guest access, read-only.
# Share "private": user "tester", password "test-password", permits writes. These credentials are only for tests.
# Share "library": same user, permits writes. It has the test library. No automatic test deletes its files.
# Usage: samba.sh start|stop|restart|status
set -euo pipefail
LAB="${TENACIOUSCAST_LAB:-$HOME/.cache/tenaciouscast-lab}"
VIDEOS="$LAB/videos"
PRIVATE="$LAB/private"
LIBRARY="$LAB/library"
TEST_USER="tester"
TEST_PASSWORD="test-password"
# Set SMB_RUN and SMB_PORT to run a second, independent server.
RUN="${SMB_RUN:-$LAB/samba-run}"
PORT="${SMB_PORT:-1445}"
SMBD="$LAB/samba/usr/sbin/smbd"
PDBEDIT="$LAB/samba/usr/bin/pdbedit"
export LD_LIBRARY_PATH="/usr/lib/x86_64-linux-gnu/samba"

start() {
  if [ ! -x "$SMBD" ]; then
    # Extract the Ubuntu package into the lab folder. This does not install it.
    mkdir -p "$LAB/debs" "$LAB/samba"
    (cd "$LAB/debs" && apt-get download samba)
    dpkg-deb -x "$LAB"/debs/samba_*.deb "$LAB/samba"
  fi
  mkdir -p "$VIDEOS" "$PRIVATE" "$LIBRARY" "$RUN"/{private,state,cache,lock,pid,ncalrpc}
  chmod 700 "$RUN/private"
  # Samba needs a system account. Thus the test user maps to the current user.
  echo "$(id -un) = $TEST_USER" > "$RUN/users.map"
  cat > "$RUN/smb.conf" <<CONF
[global]
  server role = standalone server
  server min protocol = NT1
  server max protocol = NT1
  smb ports = $PORT
  map to guest = Bad User
  guest account = $(id -un)
  hosts allow = 127.0.0.1 192.168.0.0/16
  username map = $RUN/users.map
  passdb backend = tdbsam:$RUN/private/passdb.tdb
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
[private]
  path = $PRIVATE
  read only = no
  guest ok = no
  valid users = $(id -un)
[library]
  path = $LIBRARY
  read only = no
  guest ok = no
  valid users = $(id -un)
CONF
  printf '%s\n%s\n' "$TEST_PASSWORD" "$TEST_PASSWORD" |
    "$PDBEDIT" -s "$RUN/smb.conf" -a -t -u "$(id -un)" > "$RUN/pdbedit.log" 2>&1 || { cat "$RUN/pdbedit.log" >&2; exit 1; }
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
  smbclient -s "$RUN/smb.conf" --option='client min protocol=NT1' --option='client max protocol=NT1' \
    -U "$TEST_USER%$TEST_PASSWORD" -p "$PORT" //127.0.0.1/private -c 'ls'
}

case "${1:-}" in
  start) start ;;
  stop) stop ;;
  restart) stop; start ;;
  status) status ;;
  *) echo "Usage: $0 start|stop|restart|status" >&2; exit 2 ;;
esac
