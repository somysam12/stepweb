# Qwen3 Uncensored AI API

OpenAI-compatible API server wrapping Ollama + Qwen3 8B Abliterated.

## Setup

1. Install [Ollama](https://ollama.com)
2. Pull the model: `ollama pull huihui_ai/qwen3-abliterated:8b`
3. Start Ollama: `ollama serve`
4. Start the API: `node server.js`

## Environment Variables

| Variable | Default | Description |
|---|---|---|
| `AI_API_PORT` | `3000` | Port to listen on |
| `AI_API_KEYS` | auto-generated | Comma-separated API keys |
| `OLLAMA_HOST` | `http://127.0.0.1:11434` | Ollama server URL |

## Endpoints

All endpoints (except /health) require `Authorization: Bearer <API_KEY>`.

### POST /v1/chat/completions (OpenAI-compatible)
```bash
curl http://YOUR_SERVER:3000/v1/chat/completions \
  -H "Authorization: Bearer YOUR_API_KEY" \
  -H "Content-Type: application/json" \
  -d '{
    "messages": [{"role": "user", "content": "Hello!"}],
    "temperature": 0.7,
    "max_tokens": 1024
  }'
```

### POST /v1/completions
```bash
curl http://YOUR_SERVER:3000/v1/completions \
  -H "Authorization: Bearer YOUR_API_KEY" \
  -H "Content-Type: application/json" \
  -d '{"prompt": "Write a poem about AI", "max_tokens": 512}'
```

## Deploy on a VPS

```bash
# On any Ubuntu/Debian VPS with 16GB+ RAM:
curl -fsSL https://ollama.com/install.sh | sh
ollama pull huihui_ai/qwen3-abliterated:8b
AI_API_KEYS="your-secret-key" node server.js
```

Then connect from any device using `http://YOUR_VPS_IP:3000`.

## Use in your app

Works as a drop-in replacement for the OpenAI API:
```python
import openai
client = openai.OpenAI(base_url="http://YOUR_SERVER:3000/v1", api_key="YOUR_KEY")
response = client.chat.completions.create(
    model="huihui_ai/qwen3-abliterated:8b",
    messages=[{"role": "user", "content": "Hello!"}]
)
```
