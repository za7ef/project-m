# Project M — أندرويد

تطبيق Project M لنظام أندرويد، مكتوب بلغة Kotlin وواجهة Jetpack Compose، ويستخدم بروتوكول التشفير PM1 نفسه المستخدم في تطبيق iOS.

- الحد الأدنى: أندرويد 10 (API 29).
- المكتبات: مكتبات Google وJetBrains مفتوحة المصدر برخصة Apache 2.0 فقط، دون Firebase أو خدمات Google Play أو أي مكتبة من طرف ثالث.
- الاتصال: HttpURLConnection وعميل WebSocket خاص (RFC 6455) فوق TLS.
- يُبنى التطبيق ويُوقَّع عبر GitHub Actions فقط (‎.github/workflows/android.yml).
- الاختبارات: `gradle :app:testReleaseUnitTest` وتشمل متجهات PM1 المرجعية وتوافق النسخة الاحتياطية مع iOS.

Copyright © 2026 za7ef
