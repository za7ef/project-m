# مقارنة PM1 مع libsignal (في CI فقط)

يُثبَّت `@signalapp/libsignal-client` (رخصة AGPL-3.0) داخل هذا المجلد وقت الاختبار فقط، ولا يدخل في تطبيق iOS ولا Android ولا الخادم. تتحقق خطوة في `.github/workflows/crypto-tests.yml` من عدم وجود أي إشارة إليه خارج هذا المجلد.

## ما يجب أن يتطابق (ويُختبر بايتًا ببايت)
- X25519: متجهات RFC 7748، وكل عمليات DH في X3DH للطرفين.
- HKDF-SHA256: متجهات RFC 5869، والمفتاح المشترك في X3DH (البادئة `0xFF×32` والملح الصفري كما في Signal).
- خطوة الجذر في Double Ratchet: `HKDF(salt=rk, ikm=DH, 64)` تنتج `rk‖ck`، ويُتحقق منها عند كل خطوة DH في النصوص المرجعية.
- خطوة السلسلة: `ck' = HMAC(ck, 0x02)` و`mk = HMAC(ck, 0x01)` (ثوابت Signal نفسها).
- رقم الأمان: SHA-512 المكرر 5200 مرة وتقسيم 5 بايتات `mod 100000` كما في NumericFingerprint.

## اختلافات مقصودة (ويُختبر أنها ما زالت مختلفة)
| الجزء | Signal / libsignal | PM1 | السبب |
|---|---|---|---|
| مفتاح الهوية والتوقيع | مفتاح X25519 واحد مع XEdDSA | مفتاحان: X25519 للتبادل وEd25519 للتوقيع | CryptoKit لا يوفر XEdDSA |
| تسميات HKDF | `WhisperText`، `WhisperRatchet`، `WhisperMessageKeys` | `ProjectM_X3DH_v1`، `ProjectM_Ratchet_v1`، `ProjectM_MsgKeys_v1` | فصل النطاقات |
| مفاتيح الرسالة | 80 بايت: AES-256-CBC + HMAC-SHA256 + IV | 44 بايت: مفتاح AES-256-GCM + nonce | AEAD واحد متوفر في CryptoKit وjavax |
| بيانات المصادقة | `IK_A‖IK_B` (33 بايت لكل مفتاح) | `identity_A‖identity_B` (64 بايت لكل هوية) | الهوية من مفتاحين |
| الاتفاق الأولي | PQXDH (مع ML-KEM/Kyber) في الإصدارات الحديثة | X3DH الكلاسيكي | لم يُطبَّق بعد؛ CryptoKit في iOS 26 يوفر ML-KEM، وAndroid يحتاج تنفيذًا خاصًا |
| تمثيل المفتاح العام | بادئة `0x05` | 32 بايت خام | — |
| توقيع Ed25519 على iOS | — | عشوائي في CryptoKit، وحتمي في Android | البروتوكول لا يعتمد على حتمية التوقيع |

## التشغيل محليًا
```
cd spec/libsignal-compare && bun install && bun compare.mjs
```
