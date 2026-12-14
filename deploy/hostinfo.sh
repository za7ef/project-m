#!/bin/sh
# Copyright © 2026 za7ef
# 2.9: read-only snapshot of the host's backup jobs for the admin app. The host's root is mounted read-only
# at /host; nothing here can change the host. Writes /data/hostinfo.txt every 10 minutes.
H=/host
while true; do
  T=/data/hostinfo.tmp
  : > "$T"
  for f in $H/etc/crontab $H/etc/cron.d/* $H/var/spool/cron/crontabs/* $H/var/spool/cron/*; do
    [ -f "$f" ] && grep -i -E "backup|oci |pm-" "$f" 2>/dev/null | grep -v '^#' | sed "s#^#CRON|#" >> "$T"
  done
  for f in $H/etc/systemd/system/*backup*.timer $H/etc/systemd/system/*/*backup*.timer; do
    case "$f" in *dpkg*) continue;; esac; [ -f "$f" ] && echo "TIMER|${f#$H}" >> "$T"
  done
  find $H/home $H/root $H/opt $H/var/log $H/usr/local/bin -maxdepth 4 -type f -iname '*backup*' ! -path '*/node_modules/*' ! -path '*/project-m/*' 2>/dev/null | head -60 |
  while read -r f; do echo "FILE|${f#$H}|$(stat -c %Y "$f")|$(stat -c %s "$f")" >> "$T"; done
  L=$(find $H/home $H/root $H/var/log -maxdepth 4 -type f -iname '*backup*.log' 2>/dev/null | xargs -r ls -t 2>/dev/null | head -1)
  [ -n "$L" ] && tail -n 30 "$L" | tr '|' '/' | sed "s#^#LOG|${L#$H}|#" >> "$T"
  df -kP $H | awk 'NR==2 { gsub("%","",$5); print "DISK|" $5 "|" $4 }' >> "$T"
  mv "$T" /data/hostinfo.txt
  sleep 600
done
