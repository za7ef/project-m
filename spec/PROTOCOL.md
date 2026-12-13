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
