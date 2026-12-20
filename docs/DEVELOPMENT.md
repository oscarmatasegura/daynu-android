# Local Development Guide

This guide explains how to build, test, and run Daynu locally without connecting to any production backend or holding production secrets.

## Requirements

- **Git**
- **JDK 17** (Eclipse Temurin recommended)
- **Android SDK Platform 35** and **Build Tools 35.0.0**
- **Android 8.0+ (API 26)** device or emulator (optional for building and unit tests)
- **Node.js 24**, **Python 3**, and **Docker Desktop** (only for optional backend / static site checks)

## 1. Android Build & Tests (Offline)

Configure the Android SDK via `ANDROID_HOME` or by copying `local.properties.example` to `local.properties` (gitignored).

```bash
# Linux / macOS
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug

# Windows PowerShell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

No Supabase, Firebase, Google OAuth, or signing credentials are needed to compile, run the 84 unit/Robolectric tests, or run `lintDebug`.

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## 2. Optional Social / Cloud Sync / FCM Configuration

Keep all real keys and keystores **outside** this repository. See [`gradle-dev.properties.example`](../gradle-dev.properties.example) and [`google-services.json.example`](../google-services.json.example) for the exact property names accepted by `app/build.gradle`.

You can pass properties either via `~/.gradle/gradle.properties` or directly on the command line using `-P`:

```bash
./gradlew :app:assembleDebug \
  -PdaynuSocialUrl=http://127.0.0.1:54321 \
  -PdaynuSocialPublishableKey=sb_publishable_REPLACE_ME
```

## 3. Optional Local Supabase Stack

Start the disposable local stack using Docker Desktop:

```bash
# Copy placeholder env template for Edge Functions if needed
cp supabase/.env.example supabase/.env

# Start local Supabase (API :54321, DB :54322, Studio :54323, Mailpit :54324)
npx --yes supabase@3.4.0 start

# Run pgTAP database & RLS tests
npx --yes supabase@3.4.0 test db

# Run Python end-to-end concurrency & privacy smoke tests
python supabase/tests/auth_smoke.py
python supabase/tests/social_smoke.py --open-registration
python supabase/tests/shared_goals_smoke.py
```

When finished:

```bash
npx --yes supabase@3.4.0 stop
```

## 4. Optional Static Site Verification

```bash
node --check site/app.js
node --check scripts/test-site.mjs
npx --yes wrangler@4.171.0 pages dev site --port 8794 --ip 127.0.0.1 --compatibility-date 2026-12-01
node scripts/test-site.mjs http://127.0.0.1:8794
```

## 5. Secret Scanning

Install [Gitleaks](https://github.com/gitleaks/gitleaks/releases) and run:

```bash
gitleaks dir --no-banner --verbose --redact --config .gitleaks.toml .
gitleaks git --no-banner --verbose --redact --config .gitleaks.toml .
```

You can also wire the included pre-commit check:

```bash
cp scripts/pre-commit-secrets.sh .git/hooks/pre-commit
chmod +x .git/hooks/pre-commit
```
