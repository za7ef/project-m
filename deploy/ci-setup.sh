#!/usr/bin/env bash
# Copyright © 2026 za7ef
# 2.14: owner-approved setup of the restricted "ci" SSH user. Run by deploy/harden.sh (Harden server workflow,
# owner key) — never by the ci user. Safe to re-run; re-running also "approves" the current compose/Caddyfile.
#  - user ci: no password, key only, forced command /usr/local/sbin/ci-dispatch, no pty/forwarding
#  - ci may sudo only: /usr/local/sbin/ci-root deploy|harden|health (root-owned scripts, no arguments beyond the verb)
#  - daily security report: projectm-secreport.timer (02:00 UTC) -> /var/lib/projectm-hostinfo/secreport.txt (served at
#    /v1/secreport only with the owner token; the repo holds just its SHA-256)
#  - deploy uses root-owned approved copies of docker-compose.yml/Caddyfile/hostinfo.sh in /etc/projectm/deploy
set -euo pipefail
[ "$(id -u)" = 0 ] || { echo "شغّله بـ sudo"; exit 1; }
[ "${CI_ROOT:-}" != 1 ] || { echo "refused"; exit 1; }
DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="$(dirname "$DIR")"
OWNER="${SUDO_USER:-$(stat -c %U "$REPO")}"
[ "$OWNER" != root ] && [ "$OWNER" != ci ] || { echo "owner user not found"; exit 1; }
DOMAIN="${DOMAIN:-193-122-65-216.sslip.io}"
PUB="$DIR/ci/ci_key.pub"
grep -qE '^ssh-ed25519 [A-Za-z0-9+/=]+ ' "$PUB" || { echo "bad ci key"; exit 1; }

# user
id ci >/dev/null 2>&1 || useradd --system --create-home --home-dir /home/ci --shell /bin/sh ci
usermod -s /bin/sh -L ci
gpasswd -d ci docker >/dev/null 2>&1 || true
gpasswd -d ci sudo   >/dev/null 2>&1 || true
chown ci:ci /home/ci; chmod 755 /home/ci
install -d -o root -g root -m 755 /home/ci/.ssh
printf 'restrict,command="/usr/local/sbin/ci-dispatch" %s\n' "$(head -1 "$PUB")" > /home/ci/.ssh/authorized_keys.new
chown root:root /home/ci/.ssh/authorized_keys.new; chmod 644 /home/ci/.ssh/authorized_keys.new
mv /home/ci/.ssh/authorized_keys.new /home/ci/.ssh/authorized_keys

# root-owned config, scripts and approved deploy files
install -d -o root -g root -m 755 /etc/projectm /etc/projectm/deploy /usr/local/lib/projectm
printf 'OWNER=%q\nREPO=%q\nDOMAIN=%q\n' "$OWNER" "$REPO" "$DOMAIN" > /etc/projectm/ci.conf
chmod 644 /etc/projectm/ci.conf
install -o root -g root -m 755 "$DIR/ci/ci-dispatch" /usr/local/sbin/ci-dispatch
install -o root -g root -m 755 "$DIR/ci/ci-root" /usr/local/sbin/ci-root
install -o root -g root -m 755 "$DIR/ci/security-report.sh" /usr/local/lib/projectm/security-report.sh
install -o root -g root -m 755 "$DIR/harden.sh" /usr/local/lib/projectm/harden.sh
install -o root -g root -m 755 "$DIR/hostinfo-host.sh" /usr/local/lib/projectm/hostinfo-host.sh
install -o root -g root -m 644 "$DIR/Caddyfile" /etc/projectm/deploy/Caddyfile
install -o root -g root -m 644 "$DIR/hostinfo.sh" /etc/projectm/deploy/hostinfo.sh
sed "s#build: \.\./server#build: $REPO/server#" "$DIR/docker-compose.yml" > /etc/projectm/deploy/docker-compose.yml
grep -q "build: $REPO/server" /etc/projectm/deploy/docker-compose.yml || { echo "compose build path not found"; exit 1; }
chmod 644 /etc/projectm/deploy/docker-compose.yml
DOMAIN="$DOMAIN" docker compose -p deploy -f /etc/projectm/deploy/docker-compose.yml --project-directory /etc/projectm/deploy config -q

# sudo rule (validated before it goes live)
S=$(mktemp)
cat > "$S" <<'SUD'
# 2.14: restricted CI user (written by deploy/ci-setup.sh)
Defaults:ci !requiretty, env_reset, secure_path="/usr/sbin:/usr/bin:/sbin:/bin"
ci ALL=(root) NOPASSWD: /usr/local/sbin/ci-root deploy, /usr/local/sbin/ci-root harden, /usr/local/sbin/ci-root health
SUD
visudo -cqf "$S"
install -o root -g root -m 440 "$S" /etc/sudoers.d/projectm-ci; rm -f "$S"
visudo -cq

# daily security report timer
cat > /etc/systemd/system/projectm-secreport.service <<'U'
[Unit]
Description=Project M daily security report (read-only)
After=network-online.target
[Service]
Type=oneshot
ExecStart=/usr/local/lib/projectm/security-report.sh
Nice=10
U
cat > /etc/systemd/system/projectm-secreport.timer <<'U'
[Unit]
Description=Project M daily security report
[Timer]
OnCalendar=*-*-* 02:00:00 UTC
Persistent=true
[Install]
WantedBy=timers.target
U
systemctl daemon-reload
systemctl enable --now projectm-secreport.timer
systemctl start projectm-secreport.service
echo "secreport: $(wc -l < /var/lib/projectm-hostinfo/secreport.txt) lines; next: $(systemctl show -p NextElapseUSecRealtime --value projectm-secreport.timer)"

echo "ci user ready: owner=$OWNER repo=$REPO"
sudo -u ci -H sh -c 'SSH_ORIGINAL_COMMAND=health /usr/local/sbin/ci-dispatch' && echo "CI READY"
