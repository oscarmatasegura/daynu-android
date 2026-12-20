# Daynu Architecture

This document summarizes the technical architecture and core contracts of Daynu.

## High-Level Structure

Daynu is a single-module Android application (`app/`) paired with an optional Supabase backend (`supabase/`) and a static companion website (`site/`).

The Android core works **100% offline** with zero backend configuration. When optional build properties (`daynuSocialUrl`, `daynuSocialPublishableKey`, `daynuGoogleWebClientId`, `daynuFirebaseConfig`) are supplied outside Git, the app enables optional authentication, private social circles, shared goals, FCM push wakeups, and private cloud sync.

## Android Core (`app/`)

| Component | Entry Points | Responsibility |
| --- | --- | --- |
| App & Navigation | `DaynuApp.kt`, `MainActivity.kt` | Dependency wiring, 3-step onboarding, 4-tab navigation (`Today`, `Goals`, `Social`, `Profile`) |
| Logical Calendar | `data/Calendar.kt` | Custom day cut-off rules, timezone anchoring, DST gap/overlap handling, `latestDay` guard |
| Repository & DB | `data/Repository.kt`, `data/Database.kt`, `data/Documentation.kt` | Transactional writes, Room v8 schema & auto-migrations, documented streak calculation |
| Routines | `RoutinesSheet.kt`, `data/Database.kt` | Soft recurring habits (`Routine`, `RoutineSkip`) without guilt or retroactive backlog |
| Period Goals & Story | `MoreScreens.kt`, `PeriodEditor.kt`, `StoryScreen.kt`, `data/Story.kt` | Weekly/monthly/upcoming goals, calendar history, explicit past-day corrections, highlights |
| Photos & Backups | `MemoryEditor.kt`, `MemoryCollection.kt`, `data/Archive.kt`, `data/PeriodMemory.kt` | Camera/gallery ingestion, private JPEG storage, CRC-validated ZIP v8 export/restore |
| Account Isolation | `data/AccountSpaces.kt` | Separates `PersonalSpace.Local` from `PersonalSpace.Account(uuid)` DBs, photos & prefs |
| Cloud Sync | `sync/CloudSyncEngine.kt`, `sync/CloudSyncModels.kt`, `sync/CloudSyncWorker.kt` | Optional offline-first cross-device sync with conflict resolution |
| Home Widget | `widget/DaynuWidget.kt`, `widget/WidgetSettings.kt` | Glance AppWidget with `ViewFlipper` rotation, per-instance privacy & validated actions |
| Reminders | `reminders/ReminderPolicy.kt`, `ReminderWorker.kt`, `ReminderPreferences.kt` | Pure scheduling policy, max 3 reminders/day, quiet hours, optional title privacy |
| Nu Avatar | `data/Avatar.kt`, `AvatarDrawing.kt`, `NuAvatar.kt` | Procedural vector character renderer built on Compose `Canvas` |
| Design System | `DaynuTheme.kt`, `Typography.kt`, `DaynuIcons.kt` | Dark editorial palette (`#171720`, `#FFD447`, `#B4A0FF`), `Fraunces` + `Nunito Sans` |
| Localization | `AppLanguage.kt`, `res/values*/` | Runtime locale switching across English (base/fallback), Spanish, and Catalan |

## Key Invariants

### Logical Days & Streaks
- Each day is stored with explicit instant boundaries `[start, end)` in the user's anchored reference timezone.
- Changing the cut-off time applies only to future days; historical intervals are preserved.
- A documented streak day requires a daily goal completed with a valid timestamp **and** a linked photo saved inside the same `[start, end)` interval (or legacy undated photos anchored prior to timestamp tracking).
- Cancelling, marking "not done", or removing a goal never creates an achievement or inflates the streak.

### Room Schema & Migrations
- Exported schemas live in `app/schemas/app.daynu.data.DayDatabase/` (`1.json` through `8.json`).
- Schema v8 introduces `Routine` and `RoutineSkip` via `AutoMigration(from = 7, to = 8)`.
- ZIP v8 backups read legacy v1–v7 formats and include reminder preferences (kept disabled on restore until explicitly enabled on the new device).
- Android Auto Backup is disabled in `AndroidManifest.xml` so personal data and photos stay under explicit user control.

### Account Space Isolation
- `PersonalSpace.Local`: `daynu.db`, `files/photos/`, `daynu-reminders`.
- `PersonalSpace.Account(uuid)`: `daynu_acct_<uuid>.db`, `files/accounts/<uuid>/photos/`, `daynu-reminders-<uuid>`.
- Signing out switches back to `Local` without deleting either space. Copying local data into an empty account requires explicit user confirmation.

## Optional Social Backend (`supabase/`)

- **Schema & RLS (`supabase/migrations/`):** Deny-by-default PostgreSQL schema with 23 sequential migrations. All client mutations flow through validated RPC functions enforcing email verification, block lists, friendship status, and optimistic version checks on shared goals.
- **Media Edge Function (`supabase/functions/daynu-social/`):** Validates JPEG uploads, enforces size/dimension bounds, decodes raw pixels, and re-encodes photo + thumbnail using `jpeg-js` to strip EXIF and GPS metadata before writing to private storage.
- **Push Dispatch (`supabase/functions/daynu-social-push/`):** Authenticates via constant-time shared secret (`DAYNU_PUSH_SECRET`) and delivers minimal **data-only** FCM HTTP v1 payloads so message/post bodies stay inside Supabase.
- **Tests (`supabase/tests/`):** pgTAP RLS test suites plus Python HTTP smoke tests verifying OTP flows, privacy boundaries, concurrent idempotent cheers, unfriend/block races, and shared-goal version conflicts.

## Companion Site (`site/`)

Static HTML, CSS, and vanilla JavaScript with zero runtime dependencies. Provides trilingual product pages, invite link handoff (`/invite/<code>`), recovery/deletion help pages, strict CSP headers (`_headers`), and an Android App Links placeholder (`site/.well-known/assetlinks.json`).
