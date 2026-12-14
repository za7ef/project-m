# Project M — iOS ↔ Android feature parity
Checked against project-m-2.8/ios before each Android zip. Features only; Android bugs are fixed as found in testing.

| Feature (iOS version) | Android |
|---|---|
| Account, profile, @handle (2.2–2.3) | ✅ 1.0; onboarding = iOS OnboardingView 1.7.6 |
| Contacts, requests, block | ✅ 1.0 |
| 1:1 E2E (PM1), safety number + QR | ✅ 1.7.4 |
| Encrypted backup iPhone↔Android | ✅ 1.0 |
| Attachments, voice notes, location (2.1) | ✅ 1.2 |
| Edit 30 s / delete for everyone 48 h | ✅ 1.0 |
| Groups (Sender Keys) + broadcast lists (2.4) | ✅ 1.3; screens re-matched to iOS GroupViews 1.7.6 (2-step new group with photo, «المشرف», wallpaper, «قرأها» list, delete dialog) |
| Statuses «التحديثات» (2.5) | ✅ 1.4; privacy list + reply quote re-matched 1.7.6 |
| Voice calls (2.0) | ✅ 1.5 (CI pending) |
| Screen share (2.6) | ✅ 1.5 send + view (CI pending) |
| Games in «+»: XO, Connect 4, chess (2.7) | ✅ 1.7.4 |
| In-app camera + editor (text, filters, drawing, emoji, crop) | ✅ 1.7.7 CameraX; video: caption only (no burn-in) |
| Map location sheet + viewer | ✅ 1.7.7 own OSM tile map, Geocoder search, Overpass nearby |
| Typing indicator (3-dot bubble) | ✅ 1.7.4 |
| Settings: المظهر / الخصوصية / المحادثات | ⏳ 2.8 pass (partial) |
| Wallpaper (default + per chat, iOS JSON) / chat theme | ✅ 1.7.6 |
| Contact info page (status, @handle, voice/video/search) | ✅ 1.7.4 |
| Media / links / docs / audio browser | ✅ 1.7.6 |
| Starred messages | ✅ 1.7.4 |
| Mute chat | ✅ 1.7.4 |
| Save to photos (viewer, auto-save, per chat) | ✅ 1.7.7 |
| Disappearing messages | ✅ 1.7.4 |
| Chat lock + hidden chats | ✅ 1.7.4 |
| Restricted chat | ✅ 1.7.4 |
| Clear / block / delete chat | ✅ 1.7.7 |
| Presence (متصل الآن / last seen) | ✅ 1.7.4 |
| Stickers + GIF; subject cut-out (in-house), GIF from video (own encoder), tag search/edit, library in backup | ✅ 1.7.6 |
| Video calls | ✅ 1.7.4 |
| Send sounds / fly-in animation | ✅ 1.2 (ghost-morph: ⏳) |
| Liquid-glass «+» menu, all menus/dialogs/sheets | ✅ 1.6 |
| Screen layouts = iOS 2.8 SwiftUI (Updates, Chats, Contacts, Calls, Settings, chat header, status viewer, call screen, tab bar) | ✅ 1.6 |
| Media bubble 3dp border, map 240×150 (2.8 fix) | ✅ 1.6 |

| 2.8 1:1 video calls (invite media, started source byte, camera 720×1280 portrait 24 fps unmirrored, PiP preview drag/snap/swap, voice↔video, Android PiP, camera FGS) | ✅ 1.5 |
| In-app updater (GitHub releases android-vX-bN, sha256 digest + signing-cert check, PackageInstaller) | Android-only ✅ 1.6 |
| 1.6.1: camera rotation fix (ST matrix first, no double sensor rotation), reliable hangup + 10 s media watchdog | Android ✅ 1.6.1 |
| New-call sheet (searchable, voice/video per row) | ✅ 1.7.7 / iOS 2.8.8 |
