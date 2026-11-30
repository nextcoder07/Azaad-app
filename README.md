# Azaad — Voice-Operated Android Accessibility Assistant

Azaad lets users control Android apps hands-free by voice using a fast local deterministic command engine (`FAST_LOCAL`) with optional AI fallback (`AI_FALLBACK`).

> **Note:** Azaad is a native Android app (`azaad-release.apk`). The web app on port `3000` is an **interactive web demo** that demonstrates Azaad's voice-to-action routing and step execution in the browser without requiring an Android phone or any API keys.

---

## 1. Run the Web Demo (`http://localhost:3000`)

### Best (One Command via Docker)

```bash
git clone https://github.com/nextcoder07/Azaad-app.git
cd Azaad-app
docker compose up --build
```

| Command | What it does |
| :--- | :--- |
| `git clone https://github.com/nextcoder07/Azaad-app.git` | Downloads the repository from GitHub. |
| `cd Azaad-app` | Moves into the repo root containing `docker-compose.yml` and `Dockerfile`. |
| `docker compose up --build` | Builds the lightweight `node:20-alpine` image from `Dockerfile`, copies `web/` and `scaler-teamproj/apk/`, starts `node web/server.js`, and exposes port `3000:3000`. |
| `docker-compose up --build` *(legacy v1)* | Same as above for older Docker Compose v1 installations. |
| `docker compose down` | Stops and removes the running container. |

### Fallback (If Docker Is Not Installed — Node.js 18+)

```bash
cd Azaad-app
node web/server.js
```

- `node web/server.js` starts the same web server directly on **`http://localhost:3000`** without Docker.

### How the Web Demo Works
1. Open **`http://localhost:3000`** in your browser (starts with **no `.env` file** and **no secret keys**).
2. Type a command in the input bar, click **Mic** to speak via browser voice recognition, or click any **sample command chip** (e.g. `"Open YouTube and search MrBeast"`, `"Open Chrome"`, `"Create new tab"`, `"Open chat with Rahul"`).
3. Watch **Current Task** (`FAST_LOCAL` vs `AI_FALLBACK`), **Latest Outcome**, and the live **simulated Android phone screen** update on the right.
4. Open-ended AI commands show **`"OpenAI API key not set"`** unless a key is optionally added in the **Settings** tab or via `OPENAI_API_KEY`.
5. Click **Download Android APK** in the top bar to download `azaad-release.apk` for a real Android phone.

---

## 2. Install the Android App on a Phone

Prebuilt APKs (with preset demo configuration ready to use — no manual key entry required) are in [`scaler-teamproj/apk/`](./scaler-teamproj/apk/):

| Priority | Option | Command / Steps | What it does |
| :--- | :--- | :--- | :--- |
| **Best (USB / Laptop)** | Release APK via ADB | `adb install -r scaler-teamproj/apk/azaad-release.apk` | Installs the signed release APK (`v2`/`v3`, non-debuggable) over USB. |
| **Best (No Laptop / Shareable)** | Direct Release APK on Phone | Open [`azaad-release.apk`](./scaler-teamproj/apk/azaad-release.apk) from **Files → Downloads** (or via **Download Android APK** on `http://localhost:3000`) | Installs directly on any Android 8+ phone: enable **Install unknown apps**; when Play Protect prompts, tap **More details → Install anyway** (tapping OK/Got it aborts). If Play Protect blocks silently, open **Google Play Store → Profile icon → Play Protect → Settings (gear) →** turn **Scan apps with Play Protect** OFF, install `azaad-release.apk`, then turn Play Protect back ON. |
| **Fallback (Debug APK)** | Debug APK via ADB | `adb install -r scaler-teamproj/apk/azaad-debug.apk` | Installs the debuggable APK over USB. |
| **Fallback (Build from Source)** | Gradle Build | `cd scaler-teamproj && ./gradlew assembleDebug && adb install -r app/build/outputs/apk/debug/app-debug.apk` | Compiles and installs the debug APK from Kotlin source (`.\gradlew.bat` on Windows). |

> **Important:** If an older debug-signed Azaad app is already installed on the phone, uninstall it first (`adb uninstall com.azaad.app` or uninstall from Phone Settings) before installing `azaad-release.apk`.

### Phone Settings Required for Installation & Setup:

1. **Before Installing (Avoid "App not installed" errors):**
   - **Uninstall any previous version:** If you previously had `azaad-debug.apk` or an older version installed, uninstall it first to prevent signature mismatch conflicts.
   - **Allow Unknown Apps:** Go to **Phone Settings → Apps → Special app access → Install unknown apps**, select **Chrome** or **Files**, and toggle **Allow from this source** to **ON**.
   - **Play Protect Bypass (if blocked):** Open **Google Play Store → Profile icon → Play Protect → Settings (gear icon)** and temporarily switch **Scan apps with Play Protect** to **OFF** (or tap **More details → Install anyway** on the prompt).

2. **During Install:**
   - Tap `azaad-release.apk` in **Downloads** → tap **Install** → tap **More details → Install anyway**.

3. **After Installing (Android 13 / 14 / 15):**
   - **Allow Restricted Settings:** Go to **Phone Settings → Apps → Azaad**, tap the **⋮ (three dots)** menu in the top-right corner, and tap **Allow restricted settings** (confirm with PIN/fingerprint).
   - **Enable Accessibility:** Go to **Phone Settings → Accessibility → Installed Apps** (or *Downloaded Apps*) **→ Azaad Accessibility Control** and toggle it **ON**.
   - **Grant App Permissions:** Open the Azaad app and allow **Microphone** (`RECORD_AUDIO`) and **Notifications**.
   - *(Optional: Turn Play Protect back ON in the Play Store).*

---

## 3. Repository Structure

| Path | Description |
| :--- | :--- |
| [`docker-compose.yml`](./docker-compose.yml) / [`Dockerfile`](./Dockerfile) | One-command container setup exposing port `3000` |
| [`web/`](./web/) | Interactive Azaad Web Demo & Android Accessibility Simulator |
| [`.env.example`](./.env.example) | Optional environment variable placeholders (`PORT`, `OPENAI_API_KEY`) |
| [`vercel.json`](./vercel.json) | Static hosting configuration for Vercel (`web/`) |
| [`scaler-teamproj/`](./scaler-teamproj/README.md) | Native Android (Kotlin + Jetpack Compose) app source & APKs |
