# PM1 — بروتوكول Project M (الإصدار 1)

يتبع المواصفتين المنشورتين X3DH وDouble Ratchet (Signal، في الملك العام). المرجع التنفيذي في `pm1_reference.py`، ومتجهات الاختبار الثابتة في `pm1_vectors.json`. أي تنفيذ (iOS أو Android) يجب أن يطابق المتجهات بايتًا ببايت.

## البدائيات
X25519، وEd25519، وHKDF-SHA256، وHMAC-SHA256، وAES-256-GCM، وSHA-512.

## الانحراف الموثّق
لا يتوفر XEdDSA في CryptoKit، لذلك تتكون الهوية من مفتاحين:
`identity = IKdh_pub(32) || IKsig_pub(32)`، والتوقيع على المفتاح المسبق الموقَّع: `Ed25519(IKsig, "ProjectM_SPK_v1" || SPK_pub)`.

## X3DH
- `DH1=DH(IKa,SPKb)`، `DH2=DH(EKa,IKb)`، `DH3=DH(EKa,SPKb)`، `DH4=DH(EKa,OPKb)` (اختياري)
- `SK = HKDF(salt=0x00*32, ikm=0xFF*32 || DH1..DH4, info="ProjectM_X3DH_v1", 32)`
- `AD = identity_A || identity_B`

## Double Ratchet
- `KDF_RK(rk, dh) = HKDF(salt=rk, ikm=dh, info="ProjectM_Ratchet_v1", 64)` تُنتج rk‖ck
- `KDF_CK(ck)`: `ck' = HMAC(ck, 0x02)`، `mk = HMAC(ck, 0x01)`
- مفاتيح الرسالة: `HKDF(salt=0x00*32, ikm=mk, info="ProjectM_MsgKeys_v1", 44)` تُنتج مفتاح AES (32) وnonce (12)
- `header = DHs_pub(32) || PN(u32 BE) || N(u32 BE)`، والتشفير `AES-GCM(key, nonce, pt, AD || header)` بإخراج ct‖tag
- الحد الأقصى للمفاتيح المتخطاة: 1000

## صيغة السلك
- type 3 (PreKey، تُرسل حتى يصل أول رد): `0x01 | identity_A(64) | EK(32) | spk_id(u32) | opk_id(u32, 0xFFFFFFFF=لا يوجد) | header(40) | ct`
- type 2: `0x01 | header(40) | ct`

## الحمولة (بعد فك التشفير، JSON)
`{"kind":"text","text":..., "cid":..., "v":1}` · `{"kind":"reaction","target":cid,"emoji":...}` · `{"kind":"read","ids":[cid...]}`

## رقم الأمان
لكل طرف: `d = SHA512(0x0000 || identity || username)`، ثم 5200 مرة `d = SHA512(d || identity)`. أول 30 بايتًا تُقسم إلى ست مجموعات من 5 بايتات، وكل مجموعة `mod 100000` تُكتب بخمسة أرقام. النصفان يُرتَّبان أبجديًا ويُدمجان، فيكون الناتج 60 رقمًا.

## خزنة الحساب (الإصدار 1.2)
- `master = PBKDF2-HMAC-SHA256(NFC(password), salt(16), 600000, 32)`
- `auth_key = HKDF(salt=0x00*32, ikm=master, info="ProjectM_Auth_v1", 32)` يُرسل إلى الخادم، والخادم يحفظ `argon2id(auth_key)` فقط.
- `vault_key = HKDF(salt=0x00*32, ikm=master, info="ProjectM_Vault_v1", 32)` لا يغادر الجهاز.
- الختم: `nonce(12) | AES-256-GCM(vault_key, nonce, pt, AAD="ProjectM_<kind>_v1|<username>") | tag(16)`
  - `kind=IdBlob`: النص `IKdh_priv(32) || IKsig_priv(32)`، ويعيد الهوية نفسها عند تسجيل الدخول فلا يظهر تحذير تغيّر المفتاح لجهات الاتصال.
  - `kind=Backup`: JSON مضغوط (deflate خام، RFC 1951) يحوي المحادثات وجلسات Double Ratchet والمفاتيح الخاصة المسبقة.
- المتجهات في `pm1_vectors.json` تحت `vault`.

## جهات الاتصال
- لا يسلّم الخادم رسائل `send` أو `relay` ولا حزم المفاتيح إلا بين جهتي اتصال مقبولتين (`not_contact`).
- الرفض صامت: يختفي الطلب عند المستلم ويبقى «معلّقًا» عند المرسل. الطلب إلى من حظرك يُحفظ مخفيًا ويبدو معلّقًا.
- الطلب المتبادل يُقبل تلقائيًا. الأحداث تصل عبر WebSocket: `{"t":"contact","event":"request|accepted|cancelled|removed","username":...}`.

## إعادة الجلسة
- الحمولة `{"kind":"sync"}` رسالة فارغة تبدأ جلسة جديدة (type 3) بعد تسجيل الدخول دون نسخة احتياطية أو عند فشل فك رسالة type 2.
- إذا بدأ الطرفان جلسة في الوقت نفسه، تُعتمد جلسة صاحب اسم المستخدم الأصغر أبجديًا.

## ملف النسخة الاحتياطية المحلي (1.3)
`"PMB1" | u8 طول اسم المستخدم | اسم المستخدم (UTF-8) | ختم Backup نفسه المرسل إلى الخادم`. الامتداد `.pmbackup`.

## المكالمات (المرحلة 2)
- الإشارات حمولة PM1 عادية: `{"kind":"call","op":"invite|ringing|accept|decline|busy|cancel|end","id":<16 بايت hex>,"ts":ms}`، والدعوة تحمل `secret` (32 بايت base64).
- الدعوة الأقدم من 45 ثانية تُسجَّل فائتة ولا ترن. مهلة الرنين 45 ثانية، ومهلة التوصيل 20 ثانية.
- `POST /v1/call/ticket {peer, callId, side}`: جهات الاتصال فقط؛ side 0 للمتصل ويسجّل الدعوة، وside 1 مسموح فقط للمدعو. الرد `{host, port, expiry, ticket}`.
- المرحّل UDP على المنفذ 3478. الحزمة: `'P' | callId(16) | side(1) | expiry(u32) | ticket(16) | seq(u64) | AES-256-GCM(kind(1)|data) | tag(16)`.
- `ticket = HMAC-SHA256(server_secret, "PMRelay1"|callId|side|expiry)[0..16]`.
- `key_side = HKDF(ikm=secret, salt=callId, info="ProjectM_CallKey_v1"|side, 32)`، والـnonce `side|000|seq`، والـAAD رأس المرحّل (38 بايت). kind: 0 نبضة، 1 إطار Opus (20ms، 48kHz أحادي).
- المتجهات في `pm1_vectors.json` تحت `call`.
