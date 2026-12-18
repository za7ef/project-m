#!/bin/sh
# Copyright © 2026 za7ef
# 2.13: runs on the host as root from /etc/cron.d/projectm-hostinfo every 10 minutes.
# Read-only snapshot of the host's backup jobs for the admin app and /v1/health (backupAgeH).
# Writes only /var/lib/projectm-hostinfo/hostinfo.txt (same line format as before).
OUT=/var/lib/projectm-hostinfo
mkdir -p "$OUT"; chmod 755 "$OUT"
T="$OUT/hostinfo.tmp"
: > "$T"
for f in /etc/crontab /etc/cron.d/* /var/spool/cron/crontabs/* /var/spool/cron/*; do
  case "$f" in */projectm-hostinfo) continue;; esac
  [ -f "$f" ] && grep -i -E "backup|oci |pm-" "$f" 2>/dev/null | grep -v '^#' | sed "s#^#CRON|#" >> "$T"
done
for f in /etc/systemd/system/*backup*.timer /etc/systemd/system/*/*backup*.timer; do
  case "$f" in *dpkg*) continue;; esac; [ -f "$f" ] && echo "TIMER|$f" >> "$T"
done
find /home /root /opt /var/log /usr/local/bin -maxdepth 4 -type f -iname '*backup*' ! -path '*/node_modules/*' ! -path '*/project-m/*' 2>/dev/null | head -60 |
while read -r f; do echo "FILE|$f|$(stat -c %Y "$f")|$(stat -c %s "$f")" >> "$T"; done
L=$(find /home /root /var/log -maxdepth 4 -type f -iname '*backup*.log' 2>/dev/null | xargs -r ls -t 2>/dev/null | head -1)
# 2.14: the file name is data, not part of a sed script (a name with # or & could inject commands)
[ -n "$L" ] && tail -n 30 -- "$L" | tr '|' '/' | LOGF="$(printf '%s' "$L" | tr -d '|\n')" awk '{ print "LOG|" ENVIRON["LOGF"] "|" $0 }' >> "$T"
df -kP / | awk 'NR==2 { gsub("%","",$5); print "DISK|" $5 "|" $4 }' >> "$T"
chmod 644 "$T"
mv "$T" "$OUT/hostinfo.txt"
