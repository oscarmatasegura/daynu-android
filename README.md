# Daynu — Privacy-First Android App for Goals & Photo Memories

![Daynu banner](docs/media/banner.png)

> **Every day, something nu.**  
> Native Android app for daily goals, gentle routines, photo-documented streaks, and private shared milestones with close friends — **offline-first, ad-free, and privacy-first by design**.

**Live site:** [daynu.app](https://daynu.app) · **Platform:** Android 8+ (API 26–35) · **Languages:** English, Spanish, Catalan

![Kotlin](https://img.shields.io/badge/Kotlin-2.1.20-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-BOM%202025.04-4285F4?logo=jetpackcompose&logoColor=white)
![Room](https://img.shields.io/badge/Room-2.7.1%20(v8)-3DDC84?logo=android&logoColor=white)
![Glance](https://img.shields.io/badge/Glance%20Widget-1.1.1-FFD447)
![Supabase](https://img.shields.io/badge/Supabase-RLS%20%2B%20Edge%20Functions-3ECF8E?logo=supabase&logoColor=white)

> **Portfolio Repository Notice:** This repository is a clean, sanitized portfolio snapshot of Daynu with zero production credentials, user data, or internal operational history. The Android core compiles and passes its test suite completely offline without any backend or secrets. See [`LICENSE`](LICENSE) for evaluation terms.

---

## Product Demo (28s · Audio & Voiceover)

- **[Watch `daynu-demo-16x9-en.mp4`](docs/media/daynu-demo-16x9-en.mp4)** (`1920×1080`, 30 fps, 3.16 MB, H.264/AAC) — narrated walkthrough covering the 4:00 AM logical day cut-off, photo-documented streaks, flexible weekly/monthly goals, and the privacy-first Android home widget, with custom felt-piano/guitar/cello music and subtle UI sound effects.
- **[English Subtitles (`daynu-demo-16x9-en.srt`)](docs/media/daynu-demo-16x9-en.srt)**

---

## Screenshots

*All screenshots use synthetic demo data.*

| Today & Custom Day Cut-Off | Privacy-First Home Widget | Weekly, Monthly & Shared Goals |
| :---: | :---: | :---: |
| ![Today screen](docs/media/01_today.png) | ![Widget screen](docs/media/02_widget.png) | ![Goals screen](docs/media/03_goals.png) |

| Photo Memories & Calendar | Nu Avatar Vector Editor | Private Profile & Offline-First |
| :---: | :---: | :---: |
| ![Memories screen](docs/media/04_memories.png) | ![Nu Avatar editor](docs/media/05_avatar.png) | ![Privacy and profile](docs/media/06_privacy.png) |

---

## What Daynu Does

- **Custom Logical Day Cut-Off (`Today`):** Set when your day starts (e.g., `04:00 AM`). Finishing a goal at `02:15 AM` still counts as today without breaking your rhythm.
- **Gentle Skippable Routines (`Habituales`):** Recurring habits that can be skipped on rest days with no guilt, no backlog, and no retroactive penalty.
- **Honest Photo-Documented Streaks:** Activity days, photo memories, and the documented streak are tracked independently. A documented streak day requires completing a daily goal and attaching a photo within the same logical day interval.
- **Weekly, Monthly & Shared Goals (`Goals`):** Track quantitative progress (`−1` / `+1`), schedule upcoming periods, attach period memories, and collaborate on shared goals with accepted friends.
- **Story & Calendar (`Profile`):** Monthly timeline of days and periodic goals, explicit historical corrections (*"Done"*, *"Not done"*, *"Cancelled"*), and up to three curated highlights per month.
- **Nu Avatar:** Fully procedural vector avatar editor rendered directly on Compose `Canvas` (skin tones, hairstyles, face shapes, clothes, accessories, and presets).
- **Interactive Glance Widget:** Shows today's sun and progress right on the launcher with per-instance privacy mode (hide goal titles with one tap) and `ViewFlipper` rotation for pending goals.
- **Optional Private Social & Sync:** Connect only via accepted friend invitations (no public algorithmic feed), share selected achievements, chat privately, and opt into cross-device private cloud sync or manual ZIP v8 backups.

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
        PG[("PostgreSQL + RLS\n(22 SQL Migrations)")]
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

### Repository Map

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
| `supabase/migrations/` | 22 PostgreSQL migrations with strict Row-Level Security (RLS) and RPC-based mutation contracts |
| `supabase/functions/` | Deno Edge Functions for server-side EXIF-stripping media handling and FCM push dispatch |
| `supabase/tests/` | pgTAP database security tests + Python end-to-end concurrency & race-condition smoke tests |
| `site/` | Zero-dependency trilingual static site powering [daynu.app](https://daynu.app) |

Deep dive: [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)

---

## Engineering Decisions & Solved Challenges

1. **Logical Day Boundaries & DST Safety (`Calendar.kt`)**  
   Days are represented as absolute instant intervals `[start, end)` anchored to the user's reference timezone captured on first launch. Changing the cut-off time only affects future days—never retroactively rewriting history. DST spring-forward gaps snap to the transition instant; fall-back overlaps pick the first offset; `latestDay` guards against backwards clock changes.

2. **Honest Photo-Documented Streaks (`Documentation.kt`)**  
   Activity, photo memories, and the documented streak are intentionally separate metrics. Historical corrections (`Done`, `Not done`, `Cancelled`) never fabricate completion timestamps or inflate streaks. Late photos remain attached to their intended day as memories without backdating streak eligibility.

3. **Per-Account Local Space Isolation & Backwards-Compatible Backups (`AccountSpaces.kt`, `Archive.kt`)**  
   Local (signed-out) data lives in `daynu.db` while each authenticated account gets an isolated database, photo directory, and reminder store (`daynu_acct_<uuid>.db`). Signing out returns cleanly to the local space without deleting either dataset. ZIP v8 archives validate CRCs, remain backwards-compatible with v1–v7 backups, and restore cleanly into empty installs.

4. **Privacy-First Interactive Home-Screen Widget (`DaynuWidget.kt`)**  
   Glance renders from Room with per-instance privacy settings so sensitive goal titles can be hidden on one widget instance while remaining visible on another. Tapping to complete a goal from the launcher re-validates logical date, goal ID, revision number, completion state, and privacy setting inside a transaction before writing.

5. **Deny-by-Default Social Backend & Server-Side EXIF Stripping (`supabase/`)**  
   All social tables deny direct client access by default and expose narrow RPCs backed by RLS. Uploaded JPEGs pass through the `daynu-social` Edge Function, which decodes raw pixels and re-encodes both the photo and thumbnail—**discarding all EXIF and GPS metadata** before storing them in a private bucket. Concurrency smoke tests verify idempotent cheers, unfriend/block races, and optimistic version checks on shared goals.

---

## Build & Run Locally (Independent of Production)

### Prerequisites
- **JDK 17**
- **Android SDK Platform 35** & **Build Tools 35.0.0**
- Optional (for local backend only): **Docker Desktop**, **Node.js 24**, **Python 3**

### 1. Android App (Offline — No Backend or Secrets Required)

```bash
# Option A: set ANDROID_HOME, or copy local.properties.example -> local.properties
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

On Windows PowerShell, use `.\gradlew.bat`. The debug APK is output to `app/build/outputs/apk/debug/app-debug.apk`.

### 2. Optional Local Supabase Backend

Copy the placeholder templates (never commit real secrets):
- `gradle-dev.properties.example` → store values in `~/.gradle/gradle.properties` or pass `-P` flags
- `supabase/.env.example` → `supabase/.env`
- `google-services.json.example` → keep outside Git

```bash
npx --yes supabase@3.4.0 start
npx --yes supabase@3.4.0 test db
python supabase/tests/social_smoke.py --open-registration
python supabase/tests/shared_goals_smoke.py
```

### 3. Optional Static Site Check

```bash
node --check site/app.js
npx --yes wrangler@4.171.0 pages dev site --port 8794 --ip 127.0.0.1 --compatibility-date 2026-12-01
node scripts/test-site.mjs http://127.0.0.1:8794
```

Full setup instructions: [`docs/DEVELOPMENT.md`](docs/DEVELOPMENT.md)

---

## Quality, Testing & Security

- **Android CI (`.github/workflows/android.yml`):** builds debug APK, runs all **84 unit & Robolectric tests**, and enforces `lintDebug`.
- **Web CI (`.github/workflows/web.yml`):** syntax checks + local `wrangler pages dev` route/header/locale verification (no production deploy job).
- **Secret Scanning (`.github/workflows/secret-scan.yml`):** runs Gitleaks `8.30.1` against both the working tree and full Git history using [`.gitleaks.toml`](.gitleaks.toml).
- **Optional Local Pre-Commit Hook:** [`scripts/pre-commit-secrets.sh`](scripts/pre-commit-secrets.sh).
- **Zero Embedded Secrets:** Production credentials, signing keystores, Firebase configs, and real user data are excluded from this repository.

---

## License & Notices

- Original source code & brand assets: **All Rights Reserved** — see [`LICENSE`](LICENSE).
- Open-source fonts (`Nunito Sans`, `Fraunces`) and third-party dependencies: see [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
