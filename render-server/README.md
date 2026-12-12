# Assistant 89 — Render Python Server (`assistant89-render-server`)

Stateless FastAPI relay server for the **Spontic Assistant 89** Android app (`com.spontic.assistant89`).
No Gemini API key is stored or hardcoded on this server — every `/chat` request receives the user's own API key, selected Gemini 3.x model (`gemini-3.1`, `gemini-3.5`, `gemini-3.6`), message, and per-chat context directly from the Android app.

## Endpoints

- `GET /health` — Health check returning `{"status": "ok", "service": "assistant89-render-server", "version": "1.0.0"}`
- `POST /chat` — Accepts `api_key`, `model`, `message`, `sender`, `history`, and `system_instruction`, calls Google Gemini API, and returns `{"reply": "...", "status": "ok", "model_used": "..."}`

## Step-by-Step Deployment Guide (GitHub + Render)

1. **Push `render-server/` to GitHub**
   - Create a GitHub repository named `assistant89-render-server` (or keep `render-server/` inside a monorepo).
   - Commit and push `app.py`, `requirements.txt`, `Procfile`, `render.yaml`, and `README.md`.

2. **Deploy on Render**
   - Sign in to [Render](https://render.com) and click **New +** -> **Web Service**.
   - Connect your `assistant89-render-server` GitHub repository (if using a monorepo, set **Root Directory** to `render-server`).
   - Use these settings (or import via `render.yaml`):
     - **Runtime**: `Python 3`
     - **Build Command**: `pip install -r requirements.txt`
     - **Start Command**: `uvicorn app:app --host 0.0.0.0 --port $PORT`
   - Click **Create Web Service** and wait for the deploy status to turn **Live**.

3. **Connect to Assistant 89 Android App**
   - Copy your live Render URL (for example: `https://assistant89-render-server.onrender.com`).
   - Open **Assistant 89** on your phone.
   - Paste your **Google Gemini API Key** and your **Render Server URL**.
   - Select your Gemini 3.x model (`gemini-3.1`, `gemini-3.5`, or `gemini-3.6`).
   - Tap **Save Configuration** and **Test Server** to confirm `Connected`.
   - Enable **Accessibility Settings** and **Notification Access**, then tap **Start Auto-Reply** (or say *"Start"* using the Mic button).
