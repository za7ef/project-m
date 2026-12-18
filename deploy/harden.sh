#!/usr/bin/env bash
# Copyright © 2026 za7ef
# 2.13: تقوية الخادم — يُشغَّل مرة واحدة (ويمكن إعادة تشغيله بأمان):  sudo bash ~/project-m/deploy/harden.sh
# 1) fail2ban لحماية SSH   2) مهمة cron لملخص النسخ الاحتياطية (بدل ربط جذر الخادم داخل الحاوية)
# 2.14: 3) مستخدم ci محدود لـ GitHub Actions (deploy/ci-setup.sh)؛ إعادة التشغيل تعتمد ملفات النشر الحالية
set -euo pipefail
[ "$(id -u)" = 0 ] || { echo "شغّله بـ sudo"; exit 1; }
DIR="$(cd "$(dirname "$0")" && pwd)"
export DEBIAN_FRONTEND=noninteractive

# --- fail2ban (sshd) ---
apt-get update -y
apt-get install -y fail2ban python3-systemd
cat > /etc/fail2ban/jail.d/projectm-sshd.local <<'J'
[sshd]
enabled  = true
backend  = systemd
maxretry = 5
findtime = 10m
bantime  = 1h
bantime.increment = true
bantime.maxtime   = 1w
J
systemctl enable fail2ban
systemctl restart fail2ban
sleep 2
fail2ban-client status sshd || true

# --- host-side backup snapshot ---
install -m 755 "$DIR/hostinfo-host.sh" /usr/local/sbin/projectm-hostinfo
echo '*/10 * * * * root /usr/local/sbin/projectm-hostinfo >/dev/null 2>&1' > /etc/cron.d/projectm-hostinfo
chmod 644 /etc/cron.d/projectm-hostinfo
/usr/local/sbin/projectm-hostinfo
echo "hostinfo: $(wc -l < /var/lib/projectm-hostinfo/hostinfo.txt) lines"
# --- restricted CI user (owner path only) ---
if [ "${CI_ROOT:-}" != 1 ] && [ -f "$DIR/ci-setup.sh" ]; then
  bash "$DIR/ci-setup.sh"
fi
echo "DONE"
