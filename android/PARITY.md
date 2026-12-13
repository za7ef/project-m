# Project M — iOS ↔ Android feature parity
Checked against project-m-2.8/ios before each Android zip. Features only; Android bugs are fixed as found in testing.

| Feature (iOS version) | Android |
|---|---|
| Account, profile, @handle (2.2–2.3) | ✅ 1.0 |
| Contacts, requests, block | ✅ 1.0 |
| 1:1 E2E (PM1), safety number | ✅ 1.0 (QR: ⏳ 2.8 pass) |
| Encrypted backup iPhone↔Android | ✅ 1.0 |
| Attachments, voice notes, location (2.1) | ✅ 1.2 |
| Edit 30 s / delete for everyone 48 h | ✅ 1.0 |
| Groups (Sender Keys) + broadcast lists (2.4) | ✅ 1.3 |
| Statuses «التحديثات» (2.5) | ✅ 1.4 (CI pending) |
| Voice calls (2.0) | ✅ 1.5 (CI pending) |
| Screen share (2.6) | ✅ 1.5 send + view (CI pending) |
| Games in «+»: XO, Connect 4, chess (2.7) | ⏳ A6 |
| In-app camera + editor (text, filters, drawing, emoji, crop) | ⏳ A6 |
| Map location sheet | ⚠️ drawn card + geo: (no map SDK) |
| Typing indicator (3-dot bubble) | ⏳ 2.8 pass |
| Settings: المظهر / الخصوصية / المحادثات | ⏳ 2.8 pass (partial) |
| Per-chat wallpaper / chat theme | ⏳ 2.8 pass |
| Contact info page (status, @handle, voice/video/search) | ⏳ 2.8 pass |
| Media / links / docs browser | ⏳ 2.8 pass |
| Starred messages | ⏳ 2.8 pass |
| Mute chat | ⏳ 2.8 pass |
| Save to photos | ⏳ 2.8 pass |
| Disappearing messages | ⏳ 2.8 pass |
| Chat lock + hidden chats | ⏳ 2.8 pass |
| Restricted chat | ⏳ 2.8 pass |
| Clear / block / delete chat | ⏳ 2.8 pass (delete ✅) |
| Presence (متصل الآن / last seen) | ⏳ 2.8 pass |
| Stickers + GIF | ⏳ 2.8 pass |
| Video calls | ⏳ 2.8 pass |
| Send sounds / fly-in animation | ✅ 1.2 (ghost-morph: ⏳) |
| Liquid-glass «+» menu, all menus/dialogs/sheets | ✅ 1.6 |
| Screen layouts = iOS 2.8 SwiftUI (Updates, Chats, Contacts, Calls, Settings, chat header, status viewer, call screen, tab bar) | ✅ 1.6 |
| Media bubble 3dp border, map 240×150 (2.8 fix) | ✅ 1.6 |

| 2.8 1:1 video calls (invite media, started source byte, camera 720×1280 portrait 24 fps unmirrored, PiP preview drag/snap/swap, voice↔video, Android PiP, camera FGS) | ✅ 1.5 |
| In-app updater (GitHub releases android-vX-bN, sha256 digest + signing-cert check, PackageInstaller) | Android-only ✅ 1.6 |
| 1.6.1: camera rotation fix (ST matrix first, no double sensor rotation), reliable hangup + 10 s media watchdog | Android ✅ 1.6.1 |
