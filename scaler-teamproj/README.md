# Azaad (MVP 1.0)

**Azaad** is a native Android accessibility-first, voice-operated assistant (`com.azaad.app`) built with Kotlin, Jetpack Compose, Material 3, Android `AccessibilityService`, continuous on-device Voice Activity Detection (`AudioRecord` + local VAD), and OpenAI (`gpt-transcribe` + `gpt-6.2-sol`).

### Prerequisites

Before running the Web Demo, ensure you have:

- **Docker Desktop** installed and running.
- **Docker Compose V2** available (included with Docker Desktop).
- **Git** installed.

**Install Docker:**
- Windows / macOS: https://www.docker.com/products/docker-desktop/
- Linux: https://docs.docker.com/engine/install/

Verify your installation:

```bash
docker --version
docker compose version
```

Once both commands return version information, proceed with the Quick Start instructions.

### Quick Start (Web Demo & Android APKs)

**Option 1 — Install Docker & all dependencies, then run Web Demo:**
- **Windows (PowerShell):**
```powershell
winget install --id Git.Git -e; winget install --id Docker.DockerDesktop -e; git clone https://github.com/nextcoder07/Azaad-app.git; cd Azaad-app; docker compose up --build
```
- **macOS:**
```bash
brew install git && brew install --cask docker && open -a Docker && git clone https://github.com/nextcoder07/Azaad-app.git && cd Azaad-app && docker compose up --build
```
- **Linux (Debian/Ubuntu):**
```bash
sudo apt-get update && sudo apt-get install -y git curl && curl -fsSL https://get.docker.com | sh && git clone https://github.com/nextcoder07/Azaad-app.git && cd Azaad-app && sudo docker compose up --build
```
*(Note: On Windows/macOS, ensure Docker Desktop finishes starting up before `docker compose up --build` runs.)*

**Option 2 — If Docker is already installed (one command):**
```bash
git clone https://github.com/nextcoder07/Azaad-app.git && cd Azaad-app && docker compose up --build
```
- If you already cloned the repository, just run `docker compose up --build` from the repo root.
- `docker compose up --build` (or `docker-compose up --build` for legacy v1) builds the `node:20-alpine` container, starts `node web/server.js` on port `3000`, and needs **no `.env` file or secret keys**.
- Open **`http://localhost:3000`** to use the interactive web demo (type/speak commands or click sample chips to see `FAST_LOCAL` routing, step checklists, and the simulated Android screen; AI fallback shows `"OpenAI API key not set"` unless a key is optionally added in Settings). Stop with `docker compose down`.
- **Fallback (no Docker):** Run `node web/server.js` from repo root and open `http://localhost:3000`.

**Install Android APK on Phone:**
- **Best (Release APK — shareable / direct or ADB):** [`apk/azaad-release.apk`](apk/azaad-release.apk) → `adb install -r apk/azaad-release.apk` (or open from **Files → Downloads** on phone).
- **Fallback (Debug APK via ADB):** [`apk/azaad-debug.apk`](apk/azaad-debug.apk) → `adb install -r apk/azaad-debug.apk`.

#### Phone Settings Required for Installation & First-Time Setup:

1. **Before Installing (Avoid "App not installed" errors):**
   - **Uninstall any previous version:** If you previously had `azaad-debug.apk` or any older version installed, uninstall it first. Android will reject the install if signatures differ between debug and release keys.
   - **Allow Unknown Apps:** Go to **Phone Settings → Apps → Special app access → Install unknown apps**, select **Chrome** or **Files**, and toggle **Allow from this source** to **ON**.
   - **Play Protect Bypass (if blocked):** Open **Google Play Store → Profile icon → Play Protect → Settings (gear icon)** and temporarily switch **Scan apps with Play Protect** to **OFF** (or tap **More details → Install anyway** on the popup).

2. **During Install:**
   - Tap `azaad-release.apk` in your phone's **Downloads** folder → tap **Install** → tap **More details → Install anyway**.

3. **After Installing (Crucial for Android 13 / 14 / 15):**
   - **Allow Restricted Settings:** Go to **Phone Settings → Apps → Azaad**, tap the **⋮ (three dots)** menu in the top-right corner, and tap **Allow restricted settings** (confirm with your fingerprint or PIN).
   - **Enable Accessibility:** Go to **Phone Settings → Accessibility → Installed Apps** (or *Downloaded Apps*) **→ Azaad Accessibility Control** and toggle it **ON**.
   - **Grant App Permissions:** Open the Azaad app and allow **Microphone** (`RECORD_AUDIO`) and **Notifications**.
   - *(Optional: Turn Play Protect back ON in the Play Store).*

---

## Key Features & Highlights

- **Ready Out of the Box:** The APK comes preconfigured with an embedded fallback OpenAI API key, allowing immediate testing without requiring manual key entry.
- **Privacy & Security:** The API key is masked (`••••••••`) across all screens (Settings, Setup, Sign-In) and is never displayed in plain text.
- **User Customizable:** You can override the preset key at any time by entering your own OpenAI API key in **Settings → AI and connectivity** or **Setup**; your custom key is encrypted on-device using **Android Keystore (AES-256-GCM)**.
- **Zero API Quota During Silence:** Continuous voice listening is processed **100% on-device** using local energy-based Voice Activity Detection (`VoiceActivityDetector`). As long as no speech is detected, **zero audio is sent over the network and zero STT tokens are consumed**.
- **Universal App Discovery:** Can discover and launch any installed launcher application on your device by name (`PackageManager.queryIntentActivities`), not just hardcoded presets.

---

## Core Architecture & Guardrails

- **Deterministic Kotlin Control:** Kotlin owns microphone state, speech segmentation, command routing, workflow planning, accessibility inspection, target matching, and verification.
- **No Visual Guessing / Scraping:** Operates strictly through Android `AccessibilityService` semantic nodes. Never relies on blind coordinates, screenshots, or OCR.
- **Local-First Fast Path:** Recognized spoken patterns (e.g. `"Open YouTube and search MrBeast"`, `"Scroll down"`, `"Go back"`, `"Open WhatsApp"`) execute instantly through deterministic Kotlin workflows in milliseconds without any cloud AI roundtrip.
- **AI Fallback for Complex Instructions:** Unfamiliar phrasing or multi-step compound commands that cannot be resolved deterministically fall back to `gpt-6.2-sol` using strict JSON schema output (max 5 atomic workflows). **Zero accessibility snapshots or personal screen contents are ever sent to the AI.**
- **Privacy by Design:** Audio buffers, transcripts, and accessibility snapshots exist only in memory during an active session and are wiped immediately upon ending the session.

---

## Supported Applications & Workflows

1. **YouTube** (`com.google.android.youtube`):
   - Native search via Android intents and compound speech: `"Open YouTube and search MrBeast"`, `"Search YouTube for space documentaries"`.
   - Intelligent vertical feed scrolling (automatically prioritizes primary video feeds over horizontal topic chip bars).
   - Direct web fallback (`https://m.youtube.com`) if the native app is not installed.

2. **Google Chrome** (`com.android.chrome`):
   - Omnibox search with a 5-tier robust submit pipeline (IME enter action, suggestion list tapping, UI search button, soft keyboard submit, and direct search navigation fallback).
   - URL navigation with dangerous scheme rejection (`javascript:`, `file:`, etc.).
   - Tab switcher inspection and switching to specific open tabs.
   - Accessible link discovery, scrolling, and navigation.
   - Sequential empty form field dictation (automatically skips passwords, OTPs, PINs, and payment fields).

3. **WhatsApp** (`com.whatsapp`):
   - Contact search and opening conversation threads.
   - Message dictation into empty message fields without overwriting existing drafts.
   - Explicit voice confirmation required before sending any message (`"Send message"`, `"Send it"`).

4. **Android Settings**:
   - Navigation to specific settings sections.
   - Inspecting and toggling accessibility-exposed setting switches (with voice confirmation).

5. **Files by Google** (`com.google.android.apps.nbu.files`):
   - Navigation through file categories and folders (Downloads, Documents, Images, etc.).
   - Opening accessible files without reading contents.

6. **Universal Apps**:
   - Launching any installed app on Android 11+ via launcher intent queries (`"Open Calculator"`, `"Launch Spotify"`).

---

## Quick Installation & Sideloading

You can install the prebuilt APK directly to your phone via USB debugging:

```bash
adb install -r apk/azaad-debug.apk
```

### First-Time Android Setup
1. **Allow Restricted Settings (Android 13+):**
   - Go to **Phone Settings → Apps → Azaad**.
   - Tap the **⋮ (three dots)** menu in the top-right corner and select **Allow restricted settings**.
2. **Enable Accessibility:**
   - Go to **Phone Settings → Accessibility → Installed Apps → Azaad Accessibility Control** and turn it **ON**.
3. **Grant Permissions:**
   - Open Azaad and grant **Microphone** (`RECORD_AUDIO`) and **Notifications** (`POST_NOTIFICATIONS`).
4. **Start Speaking:**
   - Tap **START VOICE SESSION**. You will see the persistent recording notification.
   - Try speaking: `"Open YouTube and search MrBeast"`, `"Open Chrome and search Mars rover"`, or `"Open Settings"`.

---

## Building from Source

### Requirements
- JDK 17
- Android SDK Platform 36 (`compileSdk = 36`, `targetSdk = 36`) and Build-Tools 36.0.0

### Local Configuration (Optional)
To provide your own default credentials at compile time, add them to `local.properties` (which is gitignored):

```properties
sdk.dir=C\:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
OPENAI_API_KEY=sk-...
```

### Build Commands
```bash
# Run all unit tests
./gradlew testDebugUnitTest

# Assemble the debug APK
./gradlew assembleDebug

# Install on connected device
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

---

## Project Structure

```
scaler-teamproj/
├── apk/
│   └── azaad-debug.apk          # Precompiled ready-to-test APK
├── app/
│   ├── src/main/
│   │   ├── java/com/azaad/app/
│   │   │   ├── accessibility/   # Actionable snapshot engine & AccessibilityService
│   │   │   ├── adapters/        # Chrome, YouTube, WhatsApp, Settings, Files adapters
│   │   │   ├── ai/              # OpenAI direct client, tools, & prompt framework
│   │   │   ├── core/            # CommandParser, CommandRouter, SessionManager
│   │   │   ├── runtime/         # Instruction segmentation & intelligence engines
│   │   │   ├── ui/              # Jetpack Compose screens (Home, Setup, Settings)
│   │   │   └── voice/           # Local VAD, AudioRecord capture, & STT provider
│   │   └── AndroidManifest.xml
│   └── build.gradle.kts
├── supabase/                    # Backend edge functions & schema (optional hosted mode)
├── build.gradle.kts
└── local.properties             # Local SDK and secrets (gitignored)
```
