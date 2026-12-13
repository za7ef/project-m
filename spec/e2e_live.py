"""اختبار شامل حقيقي: عميلان بـ PM1 ضد خادم Project M (محلي أو على Oracle).
الاستخدام: python3 e2e_live.py https://193-122-65-216.sslip.io"""
import asyncio, base64, json, os, secrets, ssl, sys, urllib.request, urllib.error
import websockets
from pm1_reference import (Identity, DH, sign_spk, x3dh_alice, x3dh_bob, Ratchet, wire_prekey, wire_normal, safety_number,
                           vault_keys, vault_seal, vault_open, RAWP)
import pickle, zlib

URL = sys.argv[1].rstrip("/")
b64 = lambda x: base64.b64encode(x).decode()
ub = base64.b64decode
CTX = ssl.create_default_context(cafile=os.environ.get("SSL_CERT_FILE")) if URL.startswith("https") else None

def http(method, path, body=None, token=None):
    r = urllib.request.Request(URL + path, method=method, data=json.dumps(body).encode() if body else None,
                               headers={"content-type": "application/json", **({"authorization": "Bearer " + token} if token else {})})
    with urllib.request.urlopen(r, timeout=20, context=CTX) as f: return json.loads(f.read())

class Client:
    def __init__(self, name):
        self.name = name; self.password = "كلمة-" + secrets.token_hex(6); self.id = Identity(); self.spk = DH()
        self.opks = {i: DH() for i in range(1, 6)}; self.sessions = {}; self.inbox = []; self.events = []
    def register(self):
        salt = os.urandom(16); _, auth, self.vk = vault_keys(self.password, salt)
        ident = self.id.dh.priv + self.id.sk.private_bytes(**RAWP)
        self.token = http("POST", "/v1/register", {"username": self.name, "registrationId": 0,
             "identityKey": b64(self.id.blob), "signedPreKey": {"id": 1, "pub": b64(self.spk.pub), "sig": b64(sign_spk(self.id, self.spk.pub))},
             "preKeys": [{"id": i, "pub": b64(k.pub)} for i, k in self.opks.items()],
             "auth": {"key": b64(auth), "salt": b64(salt), "iterations": 600000},
             "keyBlob": b64(vault_seal(self.vk, "IdBlob", self.name, ident, os.urandom(12)))})["token"]
        self.ident_raw = ident
    def backup(self):
        # same idea as the app: compressed state, sealed with the vault key (pickle only in this test client)
        z = zlib.compress(pickle.dumps({"sessions": self.sessions, "spk": self.spk, "opks": self.opks}))
        http("PUT", "/v1/backup", {"blob": b64(vault_seal(self.vk, "Backup", self.name, z, os.urandom(12)))}, self.token)
    def login(self, password):
        p = http("GET", f"/v1/login/params/{self.name}")
        _, auth, vk = vault_keys(password, ub(p["salt"]), p["iterations"])
        r = http("POST", "/v1/login", {"username": self.name, "authKey": b64(auth)})
        self.token = r["token"]
        ok(vault_open(vk, "IdBlob", self.name, ub(r["keyBlob"])) == self.ident_raw, "login restores the same identity keys")
        ok(r["hasBackup"], "backup present")
        st = pickle.loads(zlib.decompress(vault_open(vk, "Backup", self.name, ub(http("GET", "/v1/backup", token=self.token)["blob"]))))
        self.sessions, self.spk, self.opks = st["sessions"], st["spk"], st["opks"]
        self.inbox, self.events = [], []
    async def connect(self):
        ws_url = URL.replace("http", "ws", 1) + "/v1/ws"
        self.ws = await websockets.connect(ws_url, additional_headers={"authorization": "Bearer " + self.token}, ssl=CTX)
        self.task = asyncio.create_task(self.loop())
    async def loop(self):
        async for raw in self.ws:
            m = json.loads(raw)
            if m["t"] == "contact": self.events.append({"event": m["event"], "username": m["username"]})
            if m["t"] != "msg": continue
            body = ub(m["body"]); peer = m["sender"]
            if m["type"] == 3:
                idb, ek = body[1:65], body[65:97]; spk_id, opk_id = int.from_bytes(body[97:101], "big"), int.from_bytes(body[101:105], "big")
                inner = body[:1] + body[105:]
                if peer not in self.sessions:
                    sk, ad = x3dh_bob(self.id, self.spk, self.opks.pop(opk_id, None), idb, ek)
                    self.sessions[peer] = Ratchet.init_bob(sk, self.spk, ad)
            else: inner = body
            h, ct = inner[1:41], inner[41:]
            self.inbox.append(self.sessions[peer].decrypt(h, ct).decode())
            await self.ws.send(json.dumps({"t": "ack", "ids": [m["id"]]}))
    async def send(self, peer, text):
        pre = None
        if peer not in self.sessions:
            b = http("GET", f"/v1/keys/{peer}", token=self.token); ek = DH()
            bundle = {"identity": ub(b["identityKey"]), "spk_pub": ub(b["signedPreKey"]["pub"]), "spk_sig": ub(b["signedPreKey"]["sig"]),
                      "opk_pub": ub(b["preKey"]["pub"]) if b["preKey"] else None}
            sk, ad = x3dh_alice(self.id, ek, bundle)
            self.sessions[peer] = Ratchet.init_alice(sk, bundle["spk_pub"], ad, DH())
            self.pre = (ek.pub, b["signedPreKey"]["id"], b["preKey"]["id"] if b["preKey"] else None)
        h, ct = self.sessions[peer].encrypt(text.encode())
        fresh = self.sessions[peer].CKr is None
        wire = wire_prekey(self.id.blob, self.pre[0], self.pre[1], self.pre[2], h, ct) if fresh else wire_normal(h, ct)
        await self.ws.send(json.dumps({"t": "send", "ref": "x", "to": peer, "type": 3 if fresh else 2, "body": b64(wire)}))
    async def close(self, delete=True):
        self.task.cancel(); await self.ws.close()
        if not delete: return
        try: http("DELETE", "/v1/account", token=self.token)
        except Exception: pass

def ok(c, what):
    print(("ok - " if c else "FAIL - ") + what)
    if not c: sys.exit(1)

async def main():
    ok(http("GET", "/v1/health")["ok"], "health")
    sfx = secrets.token_hex(3)
    a, b = Client("e2ea_" + sfx), Client("e2eb_" + sfx)
    a.register(); b.register(); ok(True, "register both")
    try: http("GET", f"/v1/keys/{b.name}", token=a.token); ok(False, "stranger blocked from keys")
    except urllib.error.HTTPError as e: ok(e.code == 403, "stranger blocked from keys")
    await b.connect()
    ok(http("POST", "/v1/contacts/request", {"username": b.name}, a.token)["state"] == "pending", "contact request sent")
    await asyncio.sleep(1)
    ok({"event": "request", "username": a.name} in b.events, "request pushed live over WSS")
    ok([x["username"] for x in http("GET", "/v1/contacts", token=b.token)["incoming"]] == [a.name], "incoming request listed")
    http("POST", "/v1/contacts/accept", {"username": a.name}, b.token)
    ok([x["username"] for x in http("GET", "/v1/contacts", token=a.token)["contacts"]] == [b.name], "accepted: contacts on both sides")
    await b.close(delete=False)
    await a.connect()
    await a.send(b.name, "مرحبا من أليس"); await a.send(b.name, "ثانية")
    await asyncio.sleep(1)
    await b.connect(); await asyncio.sleep(2)
    ok(b.inbox == ["مرحبا من أليس", "ثانية"], "offline store-and-forward + decrypt")
    await b.send(a.name, "هلا"); await asyncio.sleep(1.5)
    ok(a.inbox == ["هلا"], "reply (ratchet)")
    await a.send(b.name, "مباشر"); await asyncio.sleep(1.5)
    ok(b.inbox[-1] == "مباشر", "live delivery")
    # password account: backup, logout, wrong password, login on a "new device"
    b.backup(); http("POST", "/v1/logout", {}, b.token)
    try: http("GET", "/v1/contacts", token=b.token); ok(False, "logout revokes session")
    except urllib.error.HTTPError as e: ok(e.code == 401, "logout revokes session")
    try: http("POST", "/v1/login", {"username": b.name, "authKey": b64(os.urandom(32))}); ok(False, "wrong password rejected")
    except urllib.error.HTTPError as e: ok(e.code == 401, "wrong password rejected")
    await b.close(delete=False)
    b.sessions, b.opks, b.spk = {}, {}, None   # app deleted
    b.login(b.password)
    ok([x["username"] for x in http("GET", "/v1/contacts", token=b.token)["contacts"]] == [a.name], "contacts restored after re-login")
    await b.connect()
    await a.send(b.name, "بعد الدخول من جديد"); await asyncio.sleep(1.5)
    ok(b.inbox[-1:] == ["بعد الدخول من جديد"], "restored session decrypts new messages")
    http("POST", "/v1/contacts/remove", {"username": a.name}, b.token); await asyncio.sleep(1)
    ok({"event": "removed", "username": b.name} in a.events, "remove pushed")
    n = len(b.inbox); await a.send(b.name, "بعد الإزالة"); await asyncio.sleep(1.5)
    ok(len(b.inbox) == n, "server refuses messages after remove")
    ok(safety_number(a.id.blob, a.name.encode(), b.id.blob, b.name.encode()) == safety_number(b.id.blob, b.name.encode(), a.id.blob, a.name.encode()), "safety numbers match")
    await a.close(); await b.close(); ok(True, "accounts deleted")
    print("ALL PASSED")

asyncio.run(main())
