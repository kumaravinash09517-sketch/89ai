# Assistant 89 (Spontic)

Standalone on-device Android AI Assistant (`com.spontic.assistant89`) with **zero external backend or Render server required**.

## Key Capabilities
- **Direct On-Device Gemini API + Auto Model Discovery & Fallback**: Paste your Google Gemini API key directly in the app (stored encrypted on-device via Android Keystore AES-256-GCM). Automatically queries `listModels` and falls back across available Gemini models if any model is unavailable or rate-limited.
- **Floating Screen Overlay**: Draggable floating bubble and live command panel over other apps (`SYSTEM_ALERT_WINDOW`), supporting both end-of-utterance voice capture and typed text commands.
- **Multi-Step Task Planner & Hands-Free Executor**: Converts a single spoken or typed command into an ordered queue of steps executed automatically via `AccessibilityService` and app intents (e.g., opening YouTube, searching a channel, subscribing, selecting a Long or Short video, liking, posting an exact or AI-generated comedy comment, sending WhatsApp messages, or running a continuous WhatsApp chat loop).
- **Permissions & Step Log**: Dedicated Setup checklist (Overlay, Accessibility, Notification Listener, Microphone) and live step-by-step execution log.
