// Copyright © 2026 za7ef
// 2.11: offensive / reserved name filter for public @handles (authoritative on the server).
// The same rules ship in the apps (NameFilter.kt / NameFilter.swift) for nicknames and statuses,
// which stay end-to-end encrypted and never reach the server in plain text.
//
// Matching is on normalized tokens, not raw substrings, so normal words are not caught
// ("grape", "essex", "cockpit", "kosovo"). Only long, unambiguous words match inside a string.
// Extra words: /data/blocked-words.txt, one per line: "sub:word", "token:word" or "reserved:word" (# comments).
import { existsSync, readFileSync, statSync } from "node:fs";

// English: matched anywhere after leet normalization (long, unambiguous)
export const EN_SUB = ["fuck", "fuk", "fck", "fvck", "fock", "shit", "bitch", "nigger", "nigga", "faggot", "whore", "pussy", "asshole",
  "bastard", "porn", "penis", "vagina", "boobs", "horny", "hentai", "motherf", "dildo", "blowjob", "handjob", "cumshot",
  "killyourself", "hitler", "terrorist"];
// English: whole token only (short or ambiguous)
export const EN_TOKEN = ["cunt", "slut", "dick", "cock", "xxx", "rape", "sex", "sexy", "nude", "nudes", "naked", "milf",
  "kys", "nazi", "isis", "anal", "tits", "twat", "wank", "rapist", "pedo", "pedophile"];
// Arabizi (digits 2/3/5/6/7/8/9 kept as Arabic letters): anywhere
export const AZ_SUB = ["sharmoot", "sharmot", "sharmut", "sharmout", "manyak", "manyok", "manyook", "mnyok", "metnak", "mitnak",
  "mtnak", "gahba", "qahba", "ga7ba", "qa7ba", "9a7ba", "kosomak", "kosomk", "kusomak", "kusomk", "kosom", "kusom",
  "kosemak", "ksomk", "mo3ras", "m3ras", "m3rs", "dayooth", "dayoth", "dayou", "yakalb", "ibnalkalb", "ebnalkalb", "ibnelkalb",
  "yahmar", "ya7mar", "ya7ayawan", "yahayawan", "neekak", "nikomak"];
// Arabizi: whole token only
export const AZ_TOKEN = ["kos", "kus", "kuss", "koss", "zib", "zebi", "zby", "zbi", "teez", "tiz", "teze", "neek",
  "nayek", "khara", "5ara", "5ra", "khra", "3ars", "3rs", "khawal", "5awal", "loti", "louti", "lo6i", "zamel", "zaml",
  "gawad", "qawad", "gwad", "zg", "zig", "zeg", "nyk", "neej", "manyoj"];
// Reserved: the whole handle, any token, or a prefix
export const RESERVED = ["admin", "administrator", "support", "helpdesk", "official", "moderator", "security", "staff",
  "quest", "wasm", "wasmchat", "huawei", "appgallery", "apple", "google", "android", "developer", "za7ef", "verified"];
// Reserved only as the whole handle (common words that are fine inside a name)
export const RESERVED_EXACT = ["help", "mod", "system", "root", "team", "ios", "server", "owner", "dev", "service",
  "account", "info", "news", "null", "undefined", "test", "user", "anonymous"];

const LEET: Record<string, string> = { "0": "o", "1": "i", "3": "e", "4": "a", "5": "s", "7": "t", "8": "b", "9": "g", "@": "a", "$": "s", "!": "i" };
const AZ: Record<string, string> = { "0": "o", "1": "i", "@": "a", "$": "s", "!": "i" };

const collapse = (s: string) => s.replace(/(.)\1+/g, "$1");
const map = (s: string, m: Record<string, string>) => [...s].map((c) => m[c] ?? c).join("");
export const enNorm = (s: string) => collapse(map(s.toLowerCase(), LEET).replace(/[^a-z]/g, ""));
export const azNorm = (s: string) => collapse(map(s.toLowerCase(), AZ).replace(/[^a-z0-9]/g, ""));
const tokensOf = (s: string) => s.toLowerCase().split(/[_.\-\s]+/).filter(Boolean);

let extra = { sub: [] as string[], token: [] as string[], reserved: [] as string[] };
let extraFile = "";
let extraMtime = -1;
export function setExtraFile(path: string) { extraFile = path; }
function loadExtra() {
  if (!extraFile || !existsSync(extraFile)) { extra = { sub: [], token: [], reserved: [] }; return; }
  const m = statSync(extraFile).mtimeMs;
  if (m === extraMtime) return;
  extraMtime = m;
  const e = { sub: [] as string[], token: [] as string[], reserved: [] as string[] };
  for (const raw of readFileSync(extraFile, "utf8").split("\n")) {
    const l = raw.trim();
    if (!l || l.startsWith("#")) continue;
    const i = l.indexOf(":");
    const kind = i > 0 ? l.slice(0, i).trim() : "token";
    const w = (i > 0 ? l.slice(i + 1) : l).trim().toLowerCase();
    if (w && (kind === "sub" || kind === "token" || kind === "reserved")) (e as any)[kind].push(w);
  }
  extra = e;
}

/** null if fine, else "name_reserved" or "name_not_allowed". For ASCII handles/logins. */
export function checkHandle(handle: string): null | "name_reserved" | "name_not_allowed" {
  loadExtra();
  const h = handle.toLowerCase();
  const plain = h.replace(/[^a-z]/g, "");
  const toks = tokensOf(h);
  const plainToks = toks.map((t) => t.replace(/[^a-z]/g, "")).filter(Boolean);
  // 2.16: also compare with digits kept (za7ef) and with leet normalized (adm1n, supp0rt, 0fficial);
  // reserved words are normalized the same way, so "za7ef" and "zaef"/"zatef" forms all match
  const alnum = h.replace(/[^a-z0-9]/g, "");
  const leetOf = (x: string) => map(x.toLowerCase(), LEET).replace(/[^a-z]/g, "");   // no collapse: "stafford" stays fine
  const leet = leetOf(h);
  const alnumToks = toks.map((t) => t.replace(/[^a-z0-9]/g, "")).filter(Boolean);
  const leetToks = toks.map(leetOf).filter(Boolean);
  const forms = [[plain, plainToks], [alnum, alnumToks], [leet, leetToks]] as const;
  for (const r0 of [...RESERVED, ...extra.reserved]) {
    for (const r of new Set([r0, r0.replace(/[^a-z0-9]/g, ""), leetOf(r0)])) {
      if (!r) continue;
      for (const [whole, tk] of forms) if (whole === r || tk.includes(r) || whole.startsWith(r)) return "name_reserved";
    }
  }
  for (const r0 of RESERVED_EXACT) {
    const rn = leetOf(r0);
    if (plain === r0 || alnum === r0 || leet === rn) return "name_reserved";
  }
  const en = enNorm(h), az = azNorm(h);
  const enToks = new Set<string>([en, collapse(plain), ...toks.map(enNorm), ...plainToks.map(collapse)]);
  const azToks = new Set<string>([az, ...toks.map(azNorm), ...toks.map((t) => azNorm(t.replace(/\d+$/, "")))]);
  for (const w of [...EN_SUB, ...extra.sub]) { const n = enNorm(w); if (n && en.includes(n)) return "name_not_allowed"; }
  for (const w of [...AZ_SUB, ...extra.sub]) { const n = azNorm(w); if (n && az.includes(n)) return "name_not_allowed"; }
  for (const w of [...EN_TOKEN, ...extra.token]) if (enToks.has(enNorm(w))) return "name_not_allowed";
  for (const w of [...AZ_TOKEN, ...extra.token]) if (azToks.has(azNorm(w))) return "name_not_allowed";
  return null;
}

// ---- free text (nicknames, statuses): used by the apps; kept here as the reference + tests ----
export const AR_SUB = ["شرموط", "قحبه", "منيوك", "منيوج", "متناك", "معرص", "عاهره", "دعاره", "ديوث", "كسمك", "كسامك", "كساختك",
  "كسختك", "اباحي", "نياك", "ياكلب", "ابنالكلب", "يلعنابوك", "يلعنامك", "يلعندينك", "ابنالحرام", "ابنالشرموطه", "ياحيوان", "ياحمار"];
export const AR_TOKEN = ["كس", "كسك", "زب", "زبي", "زبه", "زبك", "طيز", "طيزك", "نيك", "نيج", "انيك", "ينيك", "عرص", "خول", "لوطي",
  "زامل", "خرا", "خره", "زق", "قواد", "مخنث", "شاذ", "سكس", "سكسي", "قحاب", "منيج", "كلب", "حمار", "حيوان"];
// tokens that are normal words alone ("dog", "donkey", "animal") and only insults after "يا" / "ابن"
const AR_ONLY_AFTER_YA = ["كلب", "حمار", "حيوان"];
const AR_PREFIXES = ["يال", "وال", "يا", "ال"];

export function arNorm(s: string): string {
  return collapse(s.replace(/[\u064B-\u0652\u0670\u0640]/g, "").replace(/[أإآٱ]/g, "ا").replace(/ة/g, "ه").replace(/ى/g, "ي")
    .replace(/ؤ/g, "و").replace(/ئ/g, "ي").replace(/ک/g, "ك").replace(/ی/g, "ي").replace(/[^\u0621-\u064A]/g, ""));
}
function latinBad(tok: string): boolean {
  const en = enNorm(tok), az = azNorm(tok);
  if (!en && !az) return false;
  for (const w of [...EN_SUB, ...extra.sub]) { const n = enNorm(w); if (n && en.includes(n)) return true; }
  for (const w of AZ_SUB) { const n = azNorm(w); if (n && az.includes(n)) return true; }
  if ([...EN_TOKEN, ...extra.token].some((w) => enNorm(w) === en)) return true;
  if (AZ_TOKEN.some((w) => azNorm(w) === az || azNorm(w) === azNorm(tok.replace(/\d+$/, "")))) return true;
  return false;
}
/** true if a nickname/status contains an offensive word (Arabic or Latin). */
export function textBad(text: string): boolean {
  loadExtra();
  const raw = text.toLowerCase();
  // Latin: per word, and all Latin letters joined (catches "f u c k", "f.u.c.k")
  const words = raw.split(/[\s،,;:!?؟()\[\]{}"'«»]+/).filter(Boolean);
  for (const w of words) for (const t of w.split(/[_.\-]+/).concat(w)) if (/[a-z0-9@$]/.test(t) && latinBad(t)) return true;
  const latinJoined = raw.replace(/[^a-z0-9@$]/g, "");
  if (latinJoined.length >= 4) {
    const en = enNorm(latinJoined), az = azNorm(latinJoined);
    if ([...EN_SUB, ...extra.sub].some((w) => en.includes(enNorm(w))) || AZ_SUB.some((w) => az.includes(azNorm(w)))) return true;
  }
  // Arabic: per token with prefixes, pairs, and the joined text for long words
  const ar = raw.split(/[^\u0621-\u0652\u0670\u0640أإآٱکی]+/).map(arNorm).filter(Boolean);
  const joined = ar.join("");
  if ([...AR_SUB, ...extra.sub].some((w) => { const n = arNorm(w); return n.length >= 3 && joined.includes(n); })) return true;
  const tokSet = [...AR_TOKEN, ...extra.token].map(arNorm).filter(Boolean);
  for (let i = 0; i < ar.length; i++) {
    const t = ar[i];
    const forms = [t];
    for (const p of AR_PREFIXES) if (t.startsWith(p) && t.length - p.length >= 2) forms.push(t.slice(p.length));
    if (t.startsWith("و") && t.length >= 4) forms.push(t.slice(1));
    const ya = t.startsWith("يا") || (i > 0 && (ar[i - 1] === "يا" || ar[i - 1] === "ابن" || ar[i - 1] === "بن" || ar[i - 1] === "ولد"));
    for (const f of forms) {
      if (!tokSet.includes(f)) continue;
      if (AR_ONLY_AFTER_YA.includes(f) && !ya) continue;
      return true;
    }
  }
  return false;
}
