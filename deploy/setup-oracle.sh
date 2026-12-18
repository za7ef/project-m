#!/usr/bin/env bash
# إعداد خادم Project M على Oracle Always Free (Ubuntu 24.04 ARM). يُشغَّل مرة واحدة بصلاحية sudo.
set -euo pipefail
DOMAIN="${DOMAIN:-193-122-65-216.sslip.io}"
REPO="${REPO:-https://github.com/za7ef/project-m.git}"

export DEBIAN_FRONTEND=noninteractive
sudo apt-get update -y
sudo apt-get install -y docker.io docker-compose-v2 git iptables-persistent unattended-upgrades

# الجدار الناري (صور Oracle ترفض كل شيء بعد قاعدة REJECT؛ تُدرج القواعد قبلها)
for r in "tcp 80" "tcp 443" "tcp 3478" "udp 3478"; do
  set -- $r
  sudo iptables -C INPUT -p $1 --dport $2 -j ACCEPT 2>/dev/null || sudo iptables -I INPUT 5 -p $1 --dport $2 -j ACCEPT
done
sudo iptables -C INPUT -p udp --dport 49160:49200 -j ACCEPT 2>/dev/null || sudo iptables -I INPUT 5 -p udp --dport 49160:49200 -j ACCEPT
sudo netfilter-persistent save

# التحديثات الأمنية التلقائية
echo 'APT::Periodic::Update-Package-Lists "1";
APT::Periodic::Unattended-Upgrade "1";' | sudo tee /etc/apt/apt.conf.d/20auto-upgrades >/dev/null
sudo systemctl enable --now unattended-upgrades

# إيقاف الدخول بكلمة المرور
echo -e "PasswordAuthentication no\nKbdInteractiveAuthentication no\nPermitRootLogin no" | sudo tee /etc/ssh/sshd_config.d/00-projectm.conf >/dev/null   # 2.16: 00- so it wins (sshd keeps the first value)
sudo sshd -t && sudo systemctl reload ssh

# الخادم
sudo systemctl enable --now docker
if [ -d ~/project-m ]; then git -C ~/project-m pull --ff-only; else git clone --depth 1 "$REPO" ~/project-m; fi
cd ~/project-m/deploy
sudo DOMAIN="$DOMAIN" docker compose up -d --build
sleep 20
curl -fsS "https://$DOMAIN/v1/health" && echo && echo "DONE: https://$DOMAIN"
