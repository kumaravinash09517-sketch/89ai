import os
from typing import List, Literal, Optional

from fastapi import FastAPI, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from google import genai
from google.genai import types
from pydantic import BaseModel, Field

ALLOWED_MODELS = {
    "gemini-3.1",
    "gemini-3.5",
    "gemini-3.6",
}

DEFAULT_SYSTEM_INSTRUCTION = (
    "You are Assistant 89 by Spontic. Reply naturally, concisely, and politely "
    "in the exact same language (Hindi, Hinglish, or English) as the incoming WhatsApp message. "
    "Keep replies conversational and brief unless the sender asks for details."
)

app = FastAPI(
    title="Assistant 89 Render Server",
    version="1.0.0",
    description="Stateless Gemini 3.x relay for the Spontic Assistant 89 Android app.",
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["GET", "POST", "OPTIONS"],
    allow_headers=["*"],
)


class ChatHistoryItem(BaseModel):
    role: Literal["user", "model"]
    content: str = Field(..., min_length=1, max_length=4000)


class ChatRequest(BaseModel):
    api_key: str = Field(..., min_length=10, description="User-provided Google Gemini API key")
    model: str = Field(default="gemini-3.1")
    message: str = Field(..., min_length=1, max_length=4000)
    sender: str = Field(default="Contact", max_length=160)
    history: List[ChatHistoryItem] = Field(default_factory=list)
    system_instruction: Optional[str] = Field(default=None, max_length=2000)


class ChatResponse(BaseModel):
    reply: Optional[str] = None
    status: str
    model_used: Optional[str] = None
    error: Optional[str] = None


class HealthResponse(BaseModel):
    status: str
    service: str
    version: str


@app.get("/", response_model=HealthResponse)
@app.get("/health", response_model=HealthResponse)
def health_check() -> HealthResponse:
    return HealthResponse(
        status="ok",
        service="assistant89-render-server",
        version="1.0.0",
    )


@app.post("/chat", response_model=ChatResponse)
def generate_chat_reply(payload: ChatRequest) -> ChatResponse:
    api_key = payload.api_key.strip()
    if not api_key:
        raise HTTPException(status_code=400, detail="Missing Gemini API key.")

    requested_model = payload.model.strip()
    if requested_model not in ALLOWED_MODELS:
        raise HTTPException(
            status_code=400,
            detail=f"Unsupported model '{requested_model}'. Allowed models: {sorted(ALLOWED_MODELS)}",
        )

    system_prompt = (payload.system_instruction or "").strip() or DEFAULT_SYSTEM_INSTRUCTION
    full_system_instruction = (
        f"{system_prompt}\n"
        f"Active WhatsApp sender/chat: {payload.sender}. "
        "Do not output markdown formatting symbols unless natural for WhatsApp."
    )

    contents: List[types.Content] = []
    for turn in payload.history[-20:]:
        contents.append(
            types.Content(
                role=turn.role,
                parts=[types.Part.from_text(text=turn.content)],
            )
        )
    contents.append(
        types.Content(
            role="user",
            parts=[types.Part.from_text(text=payload.message.strip())],
        )
    )

    try:
        client = genai.Client(api_key=api_key)
        response = client.models.generate_content(
            model=requested_model,
            contents=contents,
            config=types.GenerateContentConfig(
                system_instruction=full_system_instruction,
                temperature=0.7,
                max_output_tokens=320,
            ),
        )
        reply_text = (response.text or "").strip()
        if not reply_text:
            raise HTTPException(status_code=502, detail="Gemini returned an empty response.")

        return ChatResponse(
            reply=reply_text,
            status="ok",
            model_used=requested_model,
        )
    except HTTPException:
        raise
    except Exception as exc:
        safe_error = str(exc).replace(api_key, "[REDACTED]")
        raise HTTPException(status_code=502, detail=f"Gemini request failed: {safe_error}") from exc


if __name__ == "__main__":
    import uvicorn

    port = int(os.environ.get("PORT", "10000"))
    uvicorn.run("app:app", host="0.0.0.0", port=port)
