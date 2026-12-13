# Project M

تطبيق تواصل خاص بتشفير من طرف لطرف وخادم ذاتي الاستضافة.

- **iOS:** تطبيق SwiftUI أصلي بواجهة Liquid Glass (iOS 26). التشفير منفّذ بمكتبة CryptoKit المدمجة فقط.
- **الخادم:** Bun وTypeScript وSQLite المدمجة (`bun:sqlite`) وArgon2id المدمج (`Bun.password`) دون أي حزم خارجية.
- **البروتوكول:** PM1، وهو X3DH وDouble Ratchet وفق مواصفات Signal المنشورة في الملك العام. التفاصيل في `spec/PROTOCOL.md`.
- **Android:** تطبيق أصلي لاحقًا (Kotlin وCompose) بالبروتوكول نفسه ومتجهات الاختبار نفسها.

## الهيكل
```
ios/        تطبيق iOS (يُولَّد المشروع بـ XcodeGen في CI)
server/     الخادم واختباراته
spec/       المرجع (Python) ومتجهات الاختبار وتوثيق البروتوكول
deploy/     ملفات النشر على Oracle Cloud
```

## البناء
عند رفع وسم بالصيغة `v1.0-b1` يبني GitHub Actions ملف IPA غير موقَّع، ويشغّل اختبارات البروتوكول والخادم، وينشئ إصدارًا بعنوان `Project M <version> (Build <n>)`.

## النشر على Oracle Always Free
```
sudo apt update && sudo apt install -y docker.io docker-compose-v2
sudo iptables -I INPUT 6 -p tcp --dport 80 -j ACCEPT
sudo iptables -I INPUT 6 -p tcp --dport 443 -j ACCEPT
sudo netfilter-persistent save
cd deploy && DOMAIN=<IP-بشرطات>.sslip.io docker compose up -d --build
curl https://$DOMAIN/v1/health
```

Copyright © 2026 za7ef. جميع الحقوق محفوظة.
