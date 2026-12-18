#!/usr/bin/env bash
# Copyright © 2026 za7ef
# 2.14: daily security report, run as root by projectm-secreport.timer (read-only checks; updates come from
# Ubuntu's own unattended-upgrades). Output: /var/lib/projectm-hostinfo/secreport.txt, served only with the owner token.
set -u
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
. /etc/projectm/ci.conf
OHOME=$(getent passwd "$OWNER" | cut -d: -f6)
OUT=/var/lib/projectm-hostinfo
mkdir -p "$OUT"
T="$OUT/secreport.tmp"
{
echo "report: $(date -u +%FT%TZ)"
echo "=== upgrades (unattended-upgrades) ==="
ls -l --time-style=+%FT%T /var/log/unattended-upgrades/unattended-upgrades.log 2>/dev/null | awk '{print "log updated:",$6}'
grep -E "Packages that will be upgraded|All upgrades installed|No packages found|ERROR" /var/log/unattended-upgrades/unattended-upgrades.log 2>/dev/null | tail -8
echo "pending: $(apt list --upgradable 2>/dev/null | grep -c upgradable)"
echo "pending security: $(apt list --upgradable 2>/dev/null | grep -c -- '-security')"
[ -f /var/run/reboot-required ] && echo "REBOOT REQUIRED: $(tr '\n' ' ' < /var/run/reboot-required.pkgs 2>/dev/null)" || echo "reboot: no"
echo "=== ssh accepted 24h (count date time user ip) ==="
journalctl -u ssh -u sshd --since "24 hours ago" --no-pager 2>/dev/null | grep -E "Accepted" | awk '{print $1,$2,substr($3,1,5),$9,$11}' | sort | uniq -c | tail -40
echo "=== ssh failed 24h ==="
echo "failed: $(journalctl -u ssh -u sshd --since '24 hours ago' --no-pager 2>/dev/null | grep -cE 'Failed|Invalid user')"
journalctl -u ssh -u sshd --since "24 hours ago" --no-pager 2>/dev/null | grep -E 'Failed|Invalid user' | grep -oE "from [0-9a-f.:]+" | sort | uniq -c | sort -rn | head -10
echo "=== fail2ban ==="
fail2ban-client status sshd 2>/dev/null | grep -E "banned|failed"
echo "=== ci runs / refused 24h ==="
journalctl -t projectm-ci --since "24 hours ago" --no-pager 2>/dev/null | awk '{$1=$2=$3=$4="";print}' | sort | uniq -c | tail -10
echo "=== sudo 24h (other than ci and this report) ==="
journalctl _COMM=sudo --since "24 hours ago" --no-pager 2>/dev/null | grep COMMAND | grep -v "ci-root\|fail2ban-client\|unattended" | tail -10
echo "=== users/keys ==="
awk -F: '$3>=1000 && $3<65000 {print $1, $7}' /etc/passwd
awk -F: '$3==0 {print "uid0:", $1}' /etc/passwd
echo "sudoers.d: $(ls /etc/sudoers.d | tr '\n' ' ')"
for h in "$OHOME" /home/ci /root; do
  f="$h/.ssh/authorized_keys"
  [ -f "$f" ] && echo "$f keys=$(grep -c . "$f") sha=$(sha256sum "$f" | cut -c1-16)"
done
echo "=== ports ==="
ss -tlnupH | awk '{print $1, $5, $7}' | sed 's/users:((//' | cut -d, -f1 | sort -u
echo "=== containers ==="
docker ps --format '{{.Names}} {{.Image}} {{.Status}}'
echo "=== versions ==="
lsb_release -ds; uname -r; ssh -V 2>&1; docker version --format '{{.Server.Version}}'
docker exec deploy-api-1 bun --version 2>/dev/null | sed 's/^/bun /'
docker exec deploy-caddy-1 caddy version 2>/dev/null | cut -d' ' -f1 | sed 's/^/caddy /'
echo "=== disk ==="
df -h / | tail -1
echo "=== cron/systemd/sudoers/ssh changes 24h ==="
find /etc/cron* /var/spool/cron /etc/systemd/system /etc/sudoers.d /etc/ssh -newermt "-24 hours" -type f 2>/dev/null
echo "=== last deploy ==="
cat "$OUT/last-deploy" 2>/dev/null || echo "via ci: none yet"
echo "repo: $(sudo -u "$OWNER" -H git -C "$REPO" log -1 --format='%h %cI %s' 2>/dev/null | cut -c1-140)"
echo "=== health ==="
curl -fsS --max-time 15 "https://$DOMAIN/v1/health"; echo
} > "$T" 2>&1
chown root:1000 "$T" 2>/dev/null; chmod 640 "$T"
mv "$T" "$OUT/secreport.txt"
