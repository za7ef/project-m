#!/usr/bin/env bash
# Copyright © 2026 za7ef
# 2.15: تفعيل تنبيه الدخول ومراقبة الملفات. يقرأ اسم القناة من stdin (سرّ NTFY_TOPIC في GitHub) ولا يطبعه.
set -euo pipefail
umask 077
[ "$(id -u)" = 0 ] || { echo "شغّله بـ sudo"; exit 1; }
DIR="$(cd "$(dirname "$0")" && pwd)"
read -r TOPIC || true
[[ "$TOPIC" =~ ^[A-Za-z0-9_-]{20,64}$ ]] || { echo "NTFY_TOPIC غير صالح"; exit 1; }
SSHT=$(sshd -T 2>/dev/null || true)
case "$SSHT" in *"usepam yes"*) ;; *) echo "UsePAM ليس yes: التنبيه لن يعمل"; exit 1 ;; esac
install -d -o root -g root -m 755 /etc/projectm
printf 'NTFY_TOPIC=%s\n' "$TOPIC" > /etc/projectm/alert.conf; chmod 600 /etc/projectm/alert.conf
install -o root -g root -m 755 "$DIR/login-alert.sh" /usr/local/sbin/projectm-alert
# PAM: optional = إذا فشل التنبيه لا يمنع الدخول
L='session optional pam_exec.so quiet /usr/local/sbin/projectm-alert'
grep -qF "$L" /etc/pam.d/sshd || echo "$L" >> /etc/pam.d/sshd
OWNER=$(. /etc/projectm/ci.conf; echo "$OWNER")
OHOME=$(getent passwd "$OWNER" | cut -d: -f6)
[[ "$OHOME" =~ ^/[A-Za-z0-9._/-]+$ ]] || { echo "owner home not found"; exit 1; }
umask 022
# مراقبة الملفات الحساسة (systemd path، بدون برامج إضافية؛ غير متكررة داخل المجلدات الفرعية)
{
echo "[Unit]"; echo "Description=Wasm Chat: watch sensitive files"; echo "[Path]"
for p in /etc/passwd /etc/shadow /etc/group /etc/sudoers /etc/sudoers.d /etc/pam.d /etc/ssh /etc/ssh/sshd_config.d \
         /etc/ld.so.preload /etc/crontab /etc/cron.d /etc/cron.daily /etc/cron.hourly /var/spool/cron/crontabs \
         /etc/systemd/system /usr/local/sbin /etc/projectm /etc/docker \
         /root/.ssh/authorized_keys "$OHOME/.ssh/authorized_keys" /home/ci/.ssh/authorized_keys; do
  echo "PathChanged=$p"
done
echo "[Install]"; echo "WantedBy=multi-user.target"
} > /etc/systemd/system/projectm-watch.path
cat > /etc/systemd/system/projectm-watch.service <<'U'
[Unit]
Description=Wasm Chat: sensitive file changed
StartLimitIntervalSec=0
[Service]
Type=oneshot
ExecStart=/usr/local/sbin/projectm-alert file
U
systemctl daemon-reload
systemctl enable --now projectm-watch.path
systemctl is-active projectm-watch.path
/usr/local/sbin/projectm-alert file
echo "ALERTS READY"
