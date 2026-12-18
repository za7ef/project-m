#!/bin/sh
# Copyright © 2026 za7ef
# 2.15: تنبيه فوري عند كل دخول SSH وعند تغيّر ملفات حساسة. اتصال خارجي فقط (HTTPS)، بدون أي منفذ مفتوح.
# يُستدعى من pam_exec (PAM_TYPE=open_session) أو من projectm-watch.service (الوسيط: file).
PATH=/usr/sbin:/usr/bin:/sbin:/bin; export PATH
exec </dev/null >/dev/null 2>&1
. /etc/projectm/alert.conf || exit 0                 # NTFY_TOPIC
[ -n "${NTFY_TOPIC:-}" ] || exit 0
PRIO=high
if [ "${1:-}" = file ]; then
  MSG="تنبيه: تغيّر ملف حساس على الخادم $(date -u +%FT%TZ)"
else
  [ "${PAM_TYPE:-}" = open_session ] || exit 0
  U=$(printf '%s' "${PAM_USER:-?}" | tr -cd 'A-Za-z0-9._-' | cut -c1-32)
  R=$(printf '%s' "${PAM_RHOST:-?}" | tr -cd 'A-Za-z0-9.:-' | cut -c1-64)
  [ "$U" = ci ] && PRIO=low                            # النشر من GitHub: إشعار هادئ
  MSG="دخول SSH: المستخدم $U من $R في $(date -u +%FT%TZ)"
fi
timeout 2 logger -t projectm-alert "$MSG"
# القناة السرية تُمرَّر عبر stdin وليس سطر الأوامر؛ في الخلفية حتى لا يتأخر الدخول
( printf 'url = "https://ntfy.sh/%s"\n' "$NTFY_TOPIC" |
  timeout 12 curl -fsS --max-time 10 -K - -H "Title: Wasm Chat server" -H "Priority: $PRIO" -d "$MSG" & )
exit 0
