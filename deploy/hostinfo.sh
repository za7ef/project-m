#!/bin/sh
# Copyright © 2026 za7ef
# 2.13: the container no longer sees the host's filesystem. A root cron job on the host
# (deploy/hostinfo-host.sh, installed by deploy/harden.sh) writes /var/lib/projectm-hostinfo/hostinfo.txt;
# this container only copies that one file into the data volume every minute (no network, read-only).
while true; do
  if [ -f /in/hostinfo.txt ]; then
    cp /in/hostinfo.txt /data/hostinfo.copy.tmp 2>/dev/null && mv /data/hostinfo.copy.tmp /data/hostinfo.txt
  fi
  sleep 60
done
