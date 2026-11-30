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
Open **`http://localhost:3000`** in your browser.
- Starts with **no `.env` file** and **no secret keys**.
- Deterministic local commands (`FAST_LOCAL`) work immediately; open-ended AI fallback shows `"OpenAI API key not set"` unless you optionally add a key in Settings.

### Fallback (If Docker Is Not Installed — Node.js 18+)
```bash
cd Azaad-app
node web/server.js
```
Open **`http://localhost:3000`**.

---

## 2. Install the Android App on a Phone

Prebuilt APKs (with preset demo configuration ready to use — no manual key entry required) are in [`scaler-teamproj/apk/`](./scaler-teamproj/apk/):

| Priority | Option | Command / Steps |
| :--- | :--- | :--- |
| **Best (USB / Laptop)** | Release APK via ADB | `adb install -r scaler-teamproj/apk/azaad-release.apk` |
| **Best (No Laptop / Shareable)** | Direct Release APK on Phone | Download [`azaad-release.apk`](./scaler-teamproj/apk/azaad-release.apk) (or click **Download Android APK** on `http://localhost:3000`), open from **Files → Downloads**, enable **Install unknown apps**, and tap **More details → Install anyway** if Play Protect prompts. |
| **Fallback (Debug APK)** | Debug APK via ADB | `adb install -r scaler-teamproj/apk/azaad-debug.apk` *(less reliable when shared directly via Chrome/WhatsApp because it is `debuggable=true`)* |
| **Fallback (Build from Source)** | Gradle Build | `cd scaler-teamproj && ./gradlew assembleDebug && adb install -r app/build/outputs/apk/debug/app-debug.apk` |

> **Important:** If an older debug-signed Azaad app is already installed on the phone, uninstall it first (`adb uninstall com.azaad.app` or uninstall from Phone Settings) before installing `azaad-release.apk`.

---

## 3. Repository Structure

| Path | Description |
| :--- | :--- |
| [`docker-compose.yml`](./docker-compose.yml) / [`Dockerfile`](./Dockerfile) | One-command container setup exposing port `3000` |
| [`web/`](./web/) | Interactive Azaad Web Demo & Android Accessibility Simulator |
| [`.env.example`](./.env.example) | Optional environment variable placeholders (`PORT`, `OPENAI_API_KEY`) |
| [`vercel.json`](./vercel.json) | Static hosting configuration for Vercel (`web/`) |
| [`scaler-teamproj/`](./scaler-teamproj/README.md) | Native Android (Kotlin + Jetpack Compose) app source & APKs |
