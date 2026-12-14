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
- الحد الأقصى للمفاتيح المتخطاة: 1000 في الخطوة الواحدة، و2000 مفتاح محفوظ إجمالًا؛ التخطي الذي يتجاوز الحد يُرفض ولا تُحذف المفاتيح المحفوظة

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

## المرفقات (2.1)
- المرسل ينشئ مفتاحًا عشوائيًا (32 بايت) لكل ملف: `blob = nonce(12) | AES-256-GCM(key, nonce, plain, AAD="ProjectM_Attachment_v1") | tag(16)`، و`sha256 = SHA-256(blob)`.
- `PUT /v1/blobs?to=<u1,u2>` (جسم خام، حتى 100MB، جهات اتصال فقط، حصة 1GB معلّقة لكل مرسل) → `{id}`. `GET /v1/blobs/:id` للمستلمين فقط وما داموا جهات اتصال. `POST /v1/blobs/:id/done` بعد التنزيل؛ يُحذف الملف حين ينزّله الجميع، أو بعد 30 يومًا، أو عند الإزالة أو الحظر.
- الحمولة: `{"kind":"attachment","cid","text"(تعليق),"att":{kind:image|video|file|voice|location,id,key,sha256,mime,size,name?,w?,h?,dur?,thumb?(JPEG صغير),wave?(64 بايت),lat?,lon?,place?}}`. الموقع بلا ملف.
- المتجهات في `pm1_vectors.json` تحت `attachment`.

## الملف الشخصي (2.2)

- لكل مستخدم مفتاح ملف شخصي عشوائي 32 بايت (profileKey) على الجهاز وداخل النسخة الاحتياطية.
- blob = nonce(12) | AES-256-GCM(profileKey, JSON {name, status, photo(JPEG 512px base64), v}, AAD "ProjectM_Profile_v1|<username>") | tag(16).
- `PUT /v1/profile` (جسم خام، حتى 1.5MB)، `DELETE /v1/profile`، `GET /v1/profile/<username>` لصاحبه وجهات اتصاله فقط، وإلا 404.
- المفتاح يُرسل داخل PM1: `{"kind":"profileKey","key":"<b64>","v":1}` لكل جهة اتصال مقبولة، وبعد كل تعديل يُعاد الإرسال فيجلب المستلم النسخة الجديدة.
- عند الإزالة أو الحظر: مفتاح جديد، رفع النسخة من جديد، وإرسال المفتاح للباقين فقط.
- الطلبات المعلّقة لا ترى إلا اسم المستخدم. اللقب حتى 32 حرفًا والحالة حتى 140.

## اسم الدخول والمعرّف (2.3)

- `username` في كل الواجهات = المعرّف العام (@handle). اسم الدخول (`login`، `^[a-z0-9_.]{3,32}$`) خاص، والخادم يحفظ HMAC-SHA256(pepper, "login:"+login) فقط.
- لكل حساب `uid` داخلي ثابت (32 hex). `/v1/contacts` يعيد `uid` لجهات الاتصال والطلبات المرسلة والمحظورين؛ العميل يحفظ handle→uid ويتتبع التغيير.
- التسجيل: `POST /v1/register {username: handle, login, auth, keyBlob, ...}` → 409 `login_taken` أو `username_taken` (يشمل المحجوز). بدون `login` يُعتبر login = username (العملاء الأقدم).
- الدخول: `POST /v1/login/params {login}` (ملح مزيّف ثابت لغير الموجود)، ثم `POST /v1/login {login, authKey}` → `{username, uid, token, keyBlob, hasBackup}`. الحقل القديم `username` و`GET /v1/login/params/<name>` ما زالا مقبولين ويعاملان كاسم دخول.
- `GET /v1/handle/<h>` → `{available}` (60/دقيقة لكل IP). `GET /v1/account` → `{username, uid, handleChangedAt, nextHandleChangeAt}`.
- `PUT /v1/account/handle {handle, keyBlob}`: مرة كل 14 يومًا (429 `too_soon`)، keyBlob مختوم من جديد بالمعرّف الجديد (AAD)، إعادة تسمية في معاملة واحدة لكل الجداول، حذف النسخة الاحتياطية (مختومة بالمعرّف القديم)، حجز القديم 14 يومًا، وإرسال `{t:"contact", event:"renamed", username, old, uid}` لجهات الاتصال ومرسلي الطلبات.
- بعد التغيير يعيد العميل رفع الملف الشخصي (AAD بالمعرّف) والنسخة الاحتياطية، ويرسل مفتاح الملف الشخصي لجهات الاتصال ليعيدوا الجلب.
- ملف .pmbackup قديم بمعرّف سابق: يُفتح بالمعرّف المكتوب داخله، ومفتاح الخزنة يثبت ملكية الحساب.

## المجموعات والقوائم والإعدادات (2.4)

### المجموعات (Sender Keys)
- الخادم يعرف `gid` (32 hex عشوائي) وقائمة الأعضاء والمشرفين فقط. الاسم والصورة والوصف داخل «حالة» مختومة بمفتاح المجموعة.
- `POST /v1/groups {members}` (جهات اتصال المنشئ فقط، حتى 256 مع المنشئ) → `{gid, members}`. `GET /v1/groups` → `{groups:[{gid, adminsOnly, stateUpdated, members:[{username, admin}]}]}`. `GET /v1/groups/<gid>`.
- للمشرفين: `POST …/members {add:[...]}`، `POST …/remove {username}`، `POST …/admin {username, admin}`، `POST …/settings {adminsOnly}`، `PUT …/state {blob}`. لأي عضو: `GET …/state` (خام)، `POST …/leave`. آخر مشرف يغادر → أقدم عضو يصير مشرفًا.
- إشعار `{t:"group", gid, event: created|added|removed|left|promoted|demoted|settings|state, by, users?, adminsOnly?}`.
- الحالة: `nonce(12) | AES-256-GCM(groupKey, JSON {name, photo?, about?, v}, AAD "ProjectM_Group_v1|<gid>") | tag(16)`.
- مفتاح المرسل: chainKey (32) + مفتاح توقيع Ed25519. لكل رسالة: `mk = HMAC(ck, 0x01)`، `ck' = HMAC(ck, 0x02)`، و`HKDF(mk, salt=0^32, "ProjectM_SenderKey_v1", 44)` → مفتاح AES (32) + nonce (12).
- السلك (نوع 4): `"G1" | gid(16) | keyId u32 | iter u32 | AES-GCM(ct|tag, AAD=الترويسة) | sig(64)` والتوقيع على كل ما قبله. حد التخطي 2000.
- `{"kind":"gkeys","gid","sender":{keyId,chain,iter,sigPub},"groupKey"?,"v":1}` يُرسل داخل PM1 لكل عضو لا يملك مفتاحنا الحالي (كسول، قبل أول رسالة). مفتاح المجموعة يُقبل من مشرف، أو من أي عضو إذا لم يكن عندنا.
- عند إزالة عضو أو مغادرته: كل عضو يولّد مفتاح مرسل جديد ويوزعه، وأول مشرف يولّد مفتاح مجموعة جديدًا ويعيد ختم الحالة.
- الإرسال: `{t:"gsend", ref, gid, body}` → الخادم يوزّع نسخة لكل عضو (ويرفض `admins_only` لغير المشرف) ويرد `{t:"sent", ref, ids}`. الرسائل التي تصل قبل مفتاح مرسلها تُحفظ مؤقتًا (200 كحد أقصى).
- الأعضاء غير المضافين كجهات اتصال: يُسمح بينهم بجلب الحزمة والرسائل 1:1 (للمفاتيح وإشعارات القراءة) ما لم يحظر أحدهما الآخر. لا يُشارَك مفتاح الملف الشخصي معهم.
- المرفقات: `PUT /v1/blobs?to=…&gid=<gid>`؛ أي عضو يستطيع التنزيل.

### القوائم الجماعية
- محلية بالكامل: كل رسالة تُرسل 1:1 لكل مستلم (جهات اتصال فقط)، والنسخة تظهر في محادثة القائمة فقط. حتى 256 مستلمًا.

### التعديل والحذف والقراءة
- `{"kind":"edit","cid","text","v":1}` خلال 30 ثانية من الإرسال (+60 ثانية سماح لفرق الساعة)، من الكاتب فقط.
- `{"kind":"delete","cid","v":1}` خلال 48 ساعة (+سماح)، من الكاتب أو مشرف المجموعة. المرسل يطلب أيضًا `{t:"unsend", ids}` لحذف النسخ غير المستلمة، و`DELETE /v1/blobs/<id>` للمرفق.
- `{"kind":"read","ids", "gid"?}` يُرسل 1:1 للكاتب. إيقاف «إشعارات القراءة» يوقف الإرسال والعرض.

### مؤشر الكتابة
- لا يمر عبر الـratchet. 1:1: `k = HKDF(X25519(idA, idB), "ProjectM_Typing_v1")`؛ المجموعة: مفتاح المجموعة. `body = AES-GCM(k, "1", AAD "typing|<sender>|<floor(t/30)>")`، يُقبل الفاصل الحالي أو السابق.
- `{t:"relay", to, kind:"typing", body}` أو `{t:"grelay", gid, kind:"typing", body}`. لا يُخزَّن، مرة كل 3 ثوانٍ كحد أقصى، ويختفي بعد 5 ثوانٍ.

### الإعدادات
- المظهر والخصوصية والمحادثات وخلفيات المحادثات على الجهاز (`settings.json`) وداخل النسخة الاحتياطية المشفّرة. صور الخلفيات تبقى على الجهاز فقط.


## 2.5 Statuses («التحديثات»)

- Plaintext: `"S1" | u32 BE json length | JSON {kind: text|image|video, text?, bg?: [r,g,b], dur?, v:1} | media bytes`.
- Sealed exactly like attachments: random 256-bit key, AES-256-GCM, AAD `ProjectM_Attachment_v1`, blob = nonce|ct|tag, SHA-256 of blob.
- `PUT /v1/statuses?to=a,b,c` (raw body, ≤16 MB, ≤30 live per owner, audience must all be contacts) → `{id, created, expires}` (expires = created + 24 h).
- `GET /v1/statuses/<id>`: owner or audience member who is still a contact; else 404. `DELETE /v1/statuses/<id>`: owner only.
- Server purges expired rows hourly; remove/block revokes audience both ways; account deletion drops all; handle rename cascades.
- PM1 payloads (1:1 only, never shown in a chat):
  - `{kind:"status", id, key(b64), sha256, created, expires}` owner → each audience member.
  - `{kind:"statusSeen", id}` viewer → owner, only if the viewer's read receipts are on.
  - `{kind:"statusDelete", id}` owner → audience.
- Replies are normal `text` messages with `sref` (short label of the status) shown as a quote.
- Client: expiry is capped at now + 24 h on receipt; statuses of non-contacts are dropped.


## 2.6 Screen share

Local link (broadcast extension → app, same device): TCP to 127.0.0.1 on the first of 47391/47392/47393 the app could bind
(listener exists only while a call is active, loopback only, one connection). Extension sends `"PMSS1"`, then messages
`type(u8) | len(u32 BE) | body`:
- `1` config: `w u16 | h u16 | spsLen u16 | SPS | ppsLen u16 | PPS` (sent before every keyframe)
- `2` frame: `flags u8 (1 = keyframe) | rotation u8 (CGImagePropertyOrientation) | ptsMs u32 | AVCC NAL units (4-byte lengths)`
- `3` bye. App → extension: `0x10` keyframe now, `0x11` bitrate u32 bps, `0x12` stop.

Relay (existing call packets, same per-direction AES-GCM key and header):
- kind `2` video fragment: `unitId u32 | index u16 | count u16 | unitType u8 | ≤1200 bytes` (packet ≤ 1272 B < relay MAX_PACKET 1400).
- kind `3` control: `1` PLI (send a keyframe; sender caps at 2/s) · `2` started · `3` stopped · `4` report `lossPermille u16 | fps u16` once per second.
- Receiver: reassembles by unitId; incomplete units expire after 400 ms; any lost frame → wait for keyframe + PLI. No NACK/retransmit (latency > completeness).
- Sender AIMD: loss > 5 % → ×0.7, > 1 % → ×0.9, else ×1.08; clamp 250 kbps–2.5 Mbps. Encoder: H.264 High, no B-frames, keyframe ≤ 4 s, long side ≤ 1280, ≤ 20 fps.
- Anti-replay is now a 64-packet sliding window (video can reorder); audio still drops anything older than the newest audio packet.
- Fallback without the extension: in-app RPScreenRecorder capture, same encoder and wire format (Project M's own screen only).


## 2.7 Games

No server change: every game event is a normal E2E payload `{kind:"game", v:1, op, id, …}` sent through the chat
(PM1 for 1:1, Sender Keys for groups; not offered in broadcast lists). The game is the chat message whose cid = `id`.
- `invite` `{game: "ttt"|"connect4"|"chess", to?, re?}`: `to` = who may accept (1:1: the peer; group: nil = anyone, or the
  rematch opponent); `re` = id of the finished game this rematches.
- `accept` (invitee) → the inviter alone answers `start {players:[first, second]}` so all group members agree.
  New game: inviter moves first; rematch: the opponent moves first.
- `decline` (named invitee) · `cancel` (inviter, before start).
- `move {seq, move}`: seq = moves.count + 1; accepted only if the sender is the player to move and the move is legal on
  the position rebuilt from the move list. Moves: ttt cell 0–8; connect4 column 0–6; chess UCI (`e2e4`, `e7e8q`, castling as `e1g1`).
- `resign {seq}` · `sync {moves}`: sent when a player opens the game; the receiver appends only moves that were the
  sender's turn and are legal (recovers moves lost while offline).
- Chess: full rules, checkmate, stalemate, 50-move, threefold repetition, insufficient material. Engine verified by perft
  (start d3 8902, Kiwipete d2 2039, pos3 d3 2812, pos4 d2 264; unit tests).


## 2.8 Presence, video calls, stickers/GIF, chat controls

Presence (server, WS frames): the client sends `presence_cfg {hidden}`; watching a chat sends a watch for that user and the
server answers `presence {user, online, lastSeen}` (or `{user, hidden:true}`), then pushes changes. Accepted contacts only;
hiding is reciprocal (a hidden user sees no one's). `last_seen` = last WS disconnect.

Video calls reuse the 2.6 relay video path (kinds 2/3, same keys, same fragmenting, PLI, reports, AIMD):
- `invite` gains `media: "video"` (`"audio"` otherwise). Old clients ignore it and answer as a voice call.
- control `2` started gains an optional second byte: `1` screen, `2` camera (absent = screen, as sent by 2.6/2.7).
- Camera: 1280×720 capture rotated to portrait (rotation byte 1), ≤ 24 fps, the same H.264 encoder; the sent image is
  unmirrored. Camera and screen share are exclusive on one stream (starting one stops the other).
- The caller previews while ringing and sends nothing until media flows; the callee's camera starts on answer.
  Either side can turn the camera on/off at any time (voice ↔ video); stopping sends `3` stopped.
- CallKit: `supportsVideo`, `CXStartCallAction.isVideo`, `CXCallUpdate.hasVideo`. Remote video can continue in system PiP.

Stickers/GIF: attachment kinds `sticker` (512×512 PNG, shown without a bubble) and `gif` (sent byte-for-byte, never
re-encoded). Same attachment encryption as 2.1. Clients before 2.8 drop these kinds.

Chat controls (`{kind:"chatctl"}` E2E, 1:1): `disappear {seconds}` (0 = off; applies to messages sent after it),
`restrict {on}` (no save/export/share on either side), `screenshot` (notice). Mute, lock, wallpaper, theme, star and
«save to Photos» are local only.

## 2.8.2 Call end (must match on every client)

Signaling (E2E 1:1 payload, same as phase 2):
`{"kind":"call","op":"end","id":"<32 lowercase hex = 16-byte callId>","ts":<unix ms, integer>,"v":1}` (+ optional `"reason":"timeout"`).
- `op`: `cancel` (caller, before answer) · `decline` (callee, before answer) · `busy` · `end` (after answer, either side).
- Receivers (2.8.2+): `op` case-insensitive; `hangup|hang_up|bye|leave|ended` = `end`; `id` compared lowercase without `-`;
  `ts` may be any JSON number. Any of end/cancel/decline/busy from the peer of the current call ends it even if `id`
  differs; after answer, `cancel`/`decline`/`busy` are treated as `end`.

Relay (in-band, no WebSocket needed): kind `3` (control) body `[5]` = bye, sent 3× right before closing the relay
socket (~150 ms later) on every local end after answer. Receiving it ends the call like signaling `end`.
Older clients ignore control op 5.

Watchdog: once active, no relay packet of any kind (audio, video, control or the 1 s `hello` keepalive) for 10 s →
send signaling `end` with `"reason":"timeout"`, close, show «انقطع الاتصال». Clients must keep sending `hello` every
1 s while muted / camera off so the peer's watchdog doesn't fire.


## الاختبارات التشفيرية (2026-12)

- `crypto_kat.py` → `crypto_kat.json`: متجهات رسمية لكل بدائية مستخدمة: X25519 (RFC 7748، مع 1 و1000 تكرار)، Ed25519 (RFC 8032، ومع حالات يجب رفضها منها S غير القانوني)، HKDF (RFC 5869)، HMAC-SHA256 (RFC 4231)، PBKDF2-SHA256 (RFC 7914)، AES-256-GCM (حالات NIST 13–16)، SHA-256/512. يتحقق السكربت في CI من ظهور كل قيمة حرفيًا في نص الـRFC. لا يستخدم التطبيقان ChaCha20-Poly1305 ولا XEdDSA.
- `pm1_transcripts.py` → `pm1_transcripts.json`: نصوص محادثة كاملة مبنية على `pm1_reference.py`، مع حالة الـratchet بعد كل حدث (مفتاح الجذر ومفاتيح السلاسل ومفاتيح DH والعدادات والمفاتيح المتخطاة): تسليم خارج الترتيب، ومفاتيح متخطاة عبر خطوات DH، وتلاعب وإعادة إرسال، وحد التخطي 1000، وX3DH بدون مفتاح لمرة واحدة.
- يعيد iOS (XCTest، المخطط `CryptoInterop`) وAndroid (JUnit) تشغيل النصوص نفسها، وكل منهما يصدّر النصوص بمفاتيح عشوائية؛ فيعيد الآخر والمرجع تشغيلها في `.github/workflows/crypto-tests.yml`.
- مقارنة libsignal في CI فقط: انظر `libsignal-compare/README.md`.
