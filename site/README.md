# Daynu Companion Static Site

Static HTML, CSS, and JavaScript with zero runtime dependencies. Powers the official trilingual (`en` / `es` / `ca`) companion site at [daynu.app](https://daynu.app).

> **Note:** `site/.well-known/assetlinks.json` intentionally ships with an all-zero placeholder SHA-256 certificate fingerprint in this repository. Replace it with your own signing certificate fingerprint when deploying Android App Links for a fork or custom build.

## Local verification

```bash
node --check site/app.js
npx --yes wrangler@4.171.0 pages dev site --port 8794 --ip 127.0.0.1 --compatibility-date 2026-12-01
node scripts/test-site.mjs http://127.0.0.1:8794
```
