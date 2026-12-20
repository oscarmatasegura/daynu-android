<div align="center">

![Daynu — Privacy-First Android App for Daily Goals & Photo Memories](docs/media/banner.png)

### Every day, something nu.

A privacy-first, offline-first **native Android app** that turns daily goals into photo memories — designed and built end-to-end with **Kotlin**, **Jetpack Compose**, **Room**, **Glance**, and **Supabase**.

[**Live Site (daynu.app)**](https://daynu.app) · [**Watch 28s Demo**](#product-demo) · [**App Tour**](#app-tour) · [**Engineering Highlights**](#engineering-highlights) · [**Architecture**](#architecture) · [**Run Locally**](#run-locally)

![Kotlin](https://img.shields.io/badge/Kotlin-2.1.20-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-BOM%202025.04-4285F4?logo=jetpackcompose&logoColor=white)
![Room](https://img.shields.io/badge/Room-2.7.1%20(v8)-3DDC84?logo=android&logoColor=white)
![Glance](https://img.shields.io/badge/Glance%20Widget-1.1.1-FFD447)
![Supabase](https://img.shields.io/badge/Supabase-RLS%20%2B%20Edge%20Functions-3ECF8E?logo=supabase&logoColor=white)
![Android](https://img.shields.io/badge/Android-API%2026%E2%80%9335-3DDC84?logo=android&logoColor=white)
![Languages](https://img.shields.io/badge/i18n-EN%20%C2%B7%20ES%20%C2%B7%20CA-B4A0FF)

[![Android CI](https://github.com/oscarmatasegura/daynu-android/actions/workflows/android.yml/badge.svg)](https://github.com/oscarmatasegura/daynu-android/actions/workflows/android.yml)
[![Web CI](https://github.com/oscarmatasegura/daynu-android/actions/workflows/web.yml/badge.svg)](https://github.com/oscarmatasegura/daynu-android/actions/workflows/web.yml)
[![Secret Scan](https://github.com/oscarmatasegura/daynu-android/actions/workflows/secret-scan.yml/badge.svg)](https://github.com/oscarmatasegura/daynu-android/actions/workflows/secret-scan.yml)

</div>

---

## At a Glance

| | |
| --- | --- |
| **Role & Ownership** | **Solo end-to-end product** — native Android client, PostgreSQL/RLS backend, Deno Edge Functions, and trilingual companion site ([daynu.app](https://daynu.app)) |
| **Product Pillars** | Custom logical day cut-off (up to `4:00 AM`) · guilt-free skippable routines · honest photo-documented streaks · per-widget privacy mode · optional private friend circle & shared goals |
| **Codebase & Verification** | `53` Kotlin source files · `18` Android test suites (`84` JUnit/Robolectric tests) · `8` exported Room schemas (`v1–v8`) · `23` PostgreSQL migrations · `12` pgTAP RLS suites · `3` Python concurrency smoke suites |
| **Privacy & Security** | 100% offline core · zero ads or trackers · deny-by-default RLS · server-side EXIF/GPS stripping · Android Keystore encrypted sessions · automated Gitleaks CI |

---

## Product Demo

<div align="center">

[![Watch the 28-second Daynu product demo](docs/media/demo-poster.png)](docs/media/daynu-demo-16x9-en.mp4)

*`28s · 1920×1080 · 30 fps · Lo-fi soundtrack · 100% English live Android capture`*  
Click the preview above (or [**open `daynu-demo-16x9-en.mp4` directly**](docs/media/daynu-demo-16x9-en.mp4)) to see the 4:00 AM cut-off, photo-sealed streak, calendar story, weekly/monthly goals, and privacy-first home widget in action.

</div>

---

## App Tour

*All screenshots use synthetic demo data.*

| **Today & Custom Cut-Off** | **Privacy-First Home Widget** | **Weekly, Monthly & Shared Goals** |
| :---: | :---: | :---: |
| ![Today screen](docs/media/01_today.png) | ![Widget screen](docs/media/02_widget.png) | ![Goals screen](docs/media/03_goals.png) |
| Finish at 2:18 AM and it still counts as today — plus gentle, skippable routines. | Complete tasks from the launcher or hide sensitive titles with one tap. | Quantitative progress (`−1` / `+1`), scheduled periods, and optional shared goals. |

| **Photo Memories & Story** | **Nu Avatar Vector Editor** | **Private Profile & Offline-First** |
| :---: | :---: | :---: |
| ![Memories screen](docs/media/04_memories.png) | ![Nu Avatar editor](docs/media/05_avatar.png) | ![Privacy and profile](docs/media/06_privacy.png) |
| Monthly calendar, curated highlights, and honest historical corrections. | Procedural vector character renderer built directly on Compose `Canvas`. | Use with zero account, keep local ZIP v8 backups, or opt into private cloud sync. |

---

## Engineering Highlights

Key engineering decisions you can inspect directly in the source tree:

1. **Logical Day Engine & DST Safety** — [`Calendar.kt`](app/src/main/java/app/daynu/data/Calendar.kt) · [`CalendarTest.kt`](app/src/test/java/app/daynu/CalendarTest.kt)  
   Days are stored as absolute instant intervals `[start, end)` anchored to the user's reference timezone captured on first launch. Changing the cut-off time only affects future days—never retroactively rewriting history. DST spring-forward gaps snap to the transition instant, fall-back overlaps select the first offset, and `latestDay` guards against backwards clock changes.

2. **Honest Photo-Documented Streaks** — [`Documentation.kt`](app/src/main/java/app/daynu/data/Documentation.kt) · [`DocumentationTest.kt`](app/src/test/java/app/daynu/data/DocumentationTest.kt)  
   Activity days, photo memories, and the documented streak are strictly separated contracts. Explicit past-day corrections (*Done*, *Not done*, *Cancelled*) never fabricate completion timestamps or inflate streaks, and late photos remain preserved as memories without backdating streak eligibility.

3. **Per-Account Space Isolation, ZIP v8 Backups & Offline-First Sync** — [`AccountSpaces.kt`](app/src/main/java/app/daynu/data/AccountSpaces.kt) · [`Archive.kt`](app/src/main/java/app/daynu/data/Archive.kt) · [`CloudSyncEngine.kt`](app/src/main/java/app/daynu/sync/CloudSyncEngine.kt)  
   Signed-out data lives in `daynu.db` while every authenticated account receives an isolated Room database, photo directory, and reminder store (`daynu_acct_<uuid>.db`). Signing out returns cleanly to the local space without deleting either dataset. ZIP v8 archives validate CRCs, remain backwards-compatible with v1–v7 backups, and restore cleanly into empty installs.

4. **Privacy-First Interactive Home-Screen Widget** — [`DaynuWidget.kt`](app/src/main/java/app/daynu/widget/DaynuWidget.kt)  
   Built with Jetpack Glance and native `ViewFlipper` rotation for pending goals. Per-instance privacy settings let sensitive titles stay hidden on one widget while visible on another. Every tap from the launcher re-validates logical date, goal ID, revision, state, and privacy setting inside a transaction before writing.

5. **Deny-by-Default Social Backend & Server-Side EXIF Stripping** — [`daynu-social/index.ts`](supabase/functions/daynu-social/index.ts) · [`daynu-social-push/dispatch.ts`](supabase/functions/daynu-social-push/dispatch.ts) · [`supabase/migrations/`](supabase/migrations/)  
   All social tables deny direct client access by default and expose narrow RPCs backed by Row-Level Security (RLS). Uploaded JPEGs pass through the `daynu-social` Edge Function, which decodes raw pixels and re-encodes both full photo and thumbnail—**discarding all EXIF and GPS metadata** before storing them in a private bucket. Python smoke tests validate idempotent cheers, unfriend/block races, and optimistic version checks on shared goals.

---

## Architecture

```mermaid
flowchart LR
    subgraph Android["Android App (app/) — Offline-First"]
        UI["Jetpack Compose UI\n(Today · Goals · Social · Profile)"]
        VM["Repository & Logical Calendar\n(Calendar.kt · Documentation.kt)"]
        DB[("Room DB v8\n(Per-Account Spaces)")]
        ZIP["ZIP v8 Backup/Restore\n(Archive.kt)"]
        WIDGET["Glance Widget\n(DaynuWidget.kt)"]
        WORK["WorkManager\n(Reminders · Cloud Sync)"]
        UI --> VM
        VM --> DB
        VM --> ZIP
        WIDGET --> DB
        WORK --> DB
    end

    subgraph Backend["Optional Backend (supabase/) — Deny-by-Default"]
        AUTH["Supabase Auth\n(OTP · Password · Google)"]
        PG[("PostgreSQL + RLS\n(23 SQL Migrations)")]
        EDGE["Edge Function: daynu-social\n(JPEG Re-encode & EXIF Strip)"]
        PUSH["Edge Function: daynu-social-push\n(FCM HTTP v1 Dispatch)"]
        PG --- AUTH
        EDGE --> PG
        PUSH --> PG
    end

    subgraph Web["Companion Site (site/)"]
        SITE["Static HTML/CSS/JS\n(en / es / ca · daynu.app)"]
    end

    WORK -. "Optional Sync & Auth" .-> AUTH
    UI -. "Optional Social RPCs" .-> EDGE
    PUSH -. "Data-only Push" .-> WORK
```

<details>
<summary><strong>Explore repository map</strong></summary>

| Path | Description |
| --- | --- |
| `app/src/main/java/app/daynu/` | Compose screens, theme, editorial typography (`Fraunces` + `Nunito Sans`), procedural Nu Avatar, routines |
| `app/src/main/java/app/daynu/data/` | Room v8 schema, logical calendar engine, documented streak contract, ZIP v8 archive, per-account space isolation |
| `app/src/main/java/app/daynu/widget/` | Glance home-screen widget with per-instance privacy mode and validated `markFromWidget` actions |
| `app/src/main/java/app/daynu/reminders/` | Pure reminder policy, quiet hours, local preferences, and WorkManager scheduler |
| `app/src/main/java/app/daynu/social/` | Optional Auth client (Android Keystore-encrypted session), feed, comments, chat, shared goals, FCM push |
| `app/src/main/java/app/daynu/sync/` | Offline-first private cloud sync engine and conflict handling |
| `app/schemas/` | Exported Room database schemas (`1.json` through `8.json`) for deterministic migration verification |
| `app/src/test/` | 84 JUnit & Robolectric unit/regression tests covering DST, streaks, migrations, archives, social & sync |
| `supabase/migrations/` | 23 PostgreSQL migrations with strict Row-Level Security (RLS) and RPC-based mutation contracts |
| `supabase/functions/` | Deno Edge Functions for server-side EXIF-stripping media handling and FCM push dispatch |
| `supabase/tests/` | 12 pgTAP database security tests + 3 Python end-to-end concurrency & race-condition smoke tests |
| `site/` | Zero-dependency trilingual static site powering [daynu.app](https://daynu.app) |

</details>

Deep dive: [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)

---

## Run Locally

The Android app compiles and passes all **84 unit & Robolectric tests completely offline** — no backend, accounts, or secrets required.

**Prerequisites:** JDK 17 · Android SDK Platform 35 · Build Tools 35.0.0

```bash
# Set ANDROID_HOME (or copy local.properties.example -> local.properties)
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

*On Windows PowerShell, use `.\gradlew.bat`. Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`.*

<details>
<summary><strong>Optional: local Supabase stack & static site checks</strong></summary>

Copy placeholder templates (never commit real secrets): `gradle-dev.properties.example`, `supabase/.env.example`, `google-services.json.example`.

```bash
# Local Supabase backend (requires Docker Desktop & Python 3)
npx --yes supabase@3.4.0 start
npx --yes supabase@3.4.0 test db
python supabase/tests/social_smoke.py --open-registration
python supabase/tests/shared_goals_smoke.py

# Static companion site check (requires Node.js 24)
node --check site/app.js
npx --yes wrangler@4.171.0 pages dev site --port 8794 --ip 127.0.0.1 --compatibility-date 2026-12-01
node scripts/test-site.mjs http://127.0.0.1:8794
```

</details>

Full setup guide: [`docs/DEVELOPMENT.md`](docs/DEVELOPMENT.md)

---

## Portfolio Notice & License

- **Sanitized Portfolio Snapshot:** Contains zero production credentials, signing keystores, Firebase configs, real user data, or internal operational history. Continuously verified by automated **Gitleaks** secret scanning ([`.github/workflows/secret-scan.yml`](.github/workflows/secret-scan.yml)).
- **License:** Original source code & brand assets — **All Rights Reserved** ([`LICENSE`](LICENSE)). Open-source fonts (`Nunito Sans`, `Fraunces`), dependencies, and demo music (*Sleepy Cat*, Mixkit) — see [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
- **Live Product:** [daynu.app](https://daynu.app)
