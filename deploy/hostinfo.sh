#!/bin/sh
# Copyright © 2026 za7ef
# 2.13: the container no longer sees the host's filesystem. A root cron job on the host
# (deploy/hostinfo-host.sh, installed by deploy/harden.sh) writes /var/lib/projectm-hostinfo/hostinfo.txt;
# this container only copies that one file into the data volume every minute (no network, read-only).
# 2.14: also copies the owner-only security report (secreport.txt, written by the host's daily timer).
while true; do
  for f in hostinfo.txt secreport.txt; do
    if [ -f "/in/$f" ]; then
      cp "/in/$f" "/data/$f.copy.tmp" 2>/dev/null && mv "/data/$f.copy.tmp" "/data/$f"
    fi
  done
  sleep 60
done
