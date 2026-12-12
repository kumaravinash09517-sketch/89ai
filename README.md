# Assistant 89 (Spontic) — Monorepo

Is ek hi repository mein **Assistant 89** (`com.spontic.assistant89`) Android app, **GitHub Actions Auto-APK Workflow**, aur **Render Python Server** (`render-server/`) sab kuch included hai.

## Project Structure

- `app/` — Assistant 89 Android App (Kotlin + Jetpack Compose, NotificationListenerService, AccessibilityService, Voice Commands)
- `.github/workflows/build-apk.yml` — GitHub par `push` karte hi automatic unit tests + APK build (Artifacts se `Assistant89-debug-apk` download karein)
- `render-server/` — FastAPI Gemini 3.x relay server (`app.py`, `requirements.txt`, `Procfile`, `runtime.txt`, `render.yaml`)
- `render.yaml` — Root Render Blueprint (`rootDir: render-server`) taaki aap isi single repo ko seedha Render par deploy kar sakein

## 1. GitHub Par Push Karne Par Automatic APK Build

1. Is poore project ko apne GitHub repository (`main` ya `master` branch) par push karein.
2. GitHub ke **Actions** tab mein **"Build Assistant 89 APK & Verify Render Server"** workflow apne aap run hoga.
3. Workflow complete hone par **Artifacts** section se **`Assistant89-debug-apk`** ZIP download karke `.apk` install kar lein.
   - *(Optional)* Release APK ke liye GitHub Repository Secrets mein `ANDROID_KEYSTORE_BASE64`, `STORE_PASSWORD`, aur `KEY_PASSWORD` add kar sakte hain.

## 2. Isi Repo Se Render Server Deploy Karein

1. [Render Dashboard](https://dashboard.render.com) par jayein -> **New +** -> **Blueprint** (ya **Web Service**) chunein aur apna GitHub repository connect karein.
2. Root `render.yaml` apne aap `render-server/` folder ko build aur start kar dega (manual Web Service mein **Root Directory** = `render-server`, **Build Command** = `pip install -r requirements.txt`, **Start Command** = `uvicorn app:app --host 0.0.0.0 --port $PORT`).
3. Deploy live hone par apna `https://....onrender.com` URL copy karein aur **Assistant 89** app ke andar apni **Google Gemini API Key** aur **Render Server URL** daalkar Save karein.
