# Azaad (MVP 1.0)

**Azaad** is a native Android accessibility-first, voice-operated assistant (`com.azaad.app`) built with Kotlin, Jetpack Compose, Material 3, Android `AccessibilityService`, continuous `AudioRecord` + local VAD, Supabase (Auth, PostgreSQL with RLS, Edge Functions), and OpenAI (`gpt-transcribe` + `gpt-6.2-sol`).

## Core Architecture & Guardrails

- **Deterministic Kotlin Control**: Kotlin owns microphone state, speech lifecycle, command routing, workflow planning, accessibility inspection, target matching, validation, confirmation rules, and postcondition verification.
- **No Visual Reading**: Never uses screenshots, OCR, image recognition, or coordinate-based taps/swipes. Operates strictly on system-exposed interactive accessibility controls.
- **English-Only MVP**: Audio segments are transcribed with `gpt-transcribe` (`language=en`, no auto language detection/translation). Spoken feedback uses native Android `TextToSpeech`.
- **AI Fallback Only**: Unfamiliar or multi-step instructions that the local `CommandParser` cannot match deterministically are sent to `interpret-command` (`gpt-6.2-sol`, structured JSON output, max 5 workflows, no accessibility snapshots sent to AI).
- **Privacy by Design**: Audio, transcripts, dictated form values, and accessibility snapshots remain strictly in memory during an active session and are cleared on End Session. Only minimal operational metadata is stored in Supabase (`task_sessions`, `task_events`).

## Supported Integrations

1. **Google Chrome** (`com.android.chrome`, Primary): Open Chrome, address-bar search, URL navigation (with dangerous-scheme rejection), tab switcher & tab selection, accessible link discovery/activation, vertical accessibility scroll, back navigation, and sequential one-by-one empty form-field entry (skipping passwords, OTPs, PINs, captchas, and payment fields).
2. **Android Settings**: Open Settings, navigate accessible rows, inspect & toggle switches after confirmation.
3. **Files by Google** (`com.google.android.apps.nbu.files`): Open Files, navigate accessible folders, open accessible files without reading contents.
4. **WhatsApp** (`com.whatsapp`, Limited): Contact search, open unique contact, dictate into an empty composer (never reads conversation history or overwrites drafts), and send only after explicit confirmation.

## Project Structure

- `app/` — Native Android application (`minSdk = 26`, `compileSdk = 36`, `targetSdk = 36`)
- `supabase/migrations/001_initial_schema.sql` — PostgreSQL schema (`user_preferences`, `task_sessions`, `task_events`), explicit `REVOKE`/`GRANT`, and RLS policies
- `supabase/tests/database_rls_test.sql` — Transaction-wrapped RLS & permission test script
- `supabase/functions/` — Deno Edge Functions (`transcribe-audio`, `interpret-command`, `health-check`)

## Setup Instructions

### Local-Only Mode (Default Active Build)
Azaad currently runs in **100% local-only mode** with **no Supabase project or hosted credentials required**:
- All preferences and minimal operational activity history are stored locally on-device in Android `DataStore`.
- On first use, open **Setup** (or **Settings → AI and connectivity**) and enter your **OpenAI API key (`sk-...`)**.
- The key is encrypted using **Android Keystore (`AES-256-GCM`)** on your device and never compiled into the APK.
- Speech-to-text (`gpt-transcribe`, `language=en`) and fallback command interpretation (`gpt-6.2-sol`) call OpenAI directly from the device during active voice sessions.

*(The Supabase SQL migration, RLS test suite, and Edge Functions remain in `supabase/` if you decide to switch to hosted backend mode later.)*

### 1. Android Studio & SDK Requirements
- JDK 17
- Android SDK Platform 36 (`compileSdk = 36`, `targetSdk = 36`) and Build-Tools 36.0.0

### 2. Supabase Project & Database Setup
1. Create a new Supabase project and note your **Project URL** and **Publishable (anon) Key**.
2. Apply the database migration:
   ```bash
   supabase db push
   # Or run supabase/migrations/001_initial_schema.sql in the Supabase SQL Editor
   ```
3. Verify RLS and grants by running `supabase/tests/database_rls_test.sql` against your database.
4. In **Supabase Dashboard → Authentication → Users**, manually create the single private owner account (email + password). Public sign-up is disabled.

### 3. Edge Function Secrets & Deployment
Set the OpenAI secrets on Supabase (never place `OPENAI_API_KEY` in Android):
```bash
supabase secrets set \
  OPENAI_API_KEY=sk-... \
  OPENAI_STT_MODEL=gpt-transcribe \
  OPENAI_TASK_MODEL=gpt-6.2-sol \
  OPENAI_REASONING_EFFORT=low
```
Deploy the three Edge Functions:
```bash
supabase functions deploy transcribe-audio
supabase functions deploy interpret-command
supabase functions deploy health-check
```

### 4. Android Client Configuration
Add your Supabase URL and Publishable Key to `local.properties` in the project root (gitignored):
```properties
sdk.dir=C\:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
SUPABASE_URL=https://your-project-ref.supabase.co
SUPABASE_PUBLISHABLE_KEY=your-supabase-publishable-key
```
If credentials are omitted, Azaad still compiles and launches, showing an actionable setup notice on the Sign-In screen.

### 5. Build, Unit Test, and Install APK
```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

## First-Use & Device Testing Checklist

1. **Sign In**: Launch Azaad and sign in with your private owner account.
2. **Permissions & Accessibility**:
   - Grant **Microphone** (`RECORD_AUDIO`) and **Notifications** (`POST_NOTIFICATIONS`).
   - Enable **Azaad Accessibility Control** in Android Accessibility Settings (for sideloaded builds on Android 13+, open **App Info → ⋮ → Allow restricted settings** first).
   - Run the **Check**, **Test STT**, **Test AI**, and **Test Voice** checks on the Setup screen.
3. **Lifecycle Verification**:
   - Verify microphone is OFF on Home, Applications, Activity, and Settings.
   - Tap **START VOICE SESSION** and confirm the persistent notification appears.
   - Switch to Chrome; say `"Search for React documentation"`, `"Show tabs"`, `"Scroll down"`, `"Go back"`.
   - Test **Pause**, **Resume**, **Cancel task**, and **End Session** from both the active screen and notification.
4. **Known Third-Party Limitations**:
   - Websites using custom non-accessible canvas/JS widgets or Chrome builds that omit tab titles from accessibility cannot be guessed; Azaad reports the limitation instead of fabricating success.
   - OEM battery savers (Samsung, Xiaomi, OnePlus) may stop background services unless Azaad is set to **Unrestricted** battery usage.
