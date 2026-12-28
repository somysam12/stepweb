const http = require("http");
const crypto = require("crypto");
const fs = require("fs");
const path = require("path");

const OLLAMA_HOST = process.env.OLLAMA_HOST || "http://127.0.0.1:11434";
const PORT = process.env.AI_API_PORT || 3000;
const API_KEYS = (process.env.AI_API_KEYS || generateDefaultKey()).split(",");

function generateDefaultKey() {
  const key = "sk-" + crypto.randomBytes(24).toString("hex");
  console.log(`\n  Generated API Key: ${key}\n`);
  return key;
}

function authenticate(req) {
  const auth = req.headers["authorization"] || "";
  const key = auth.replace("Bearer ", "");
  return API_KEYS.includes(key);
}

async function forwardToOllama(path, body) {
  const url = `${OLLAMA_HOST}${path}`;
  const res = await fetch(url, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
  return res;
}

const server = http.createServer(async (req, res) => {
  res.setHeader("Access-Control-Allow-Origin", "*");
  res.setHeader("Access-Control-Allow-Headers", "Authorization, Content-Type");
  res.setHeader("Access-Control-Allow-Methods", "POST, GET, OPTIONS");

  if (req.method === "OPTIONS") {
    res.writeHead(204);
    return res.end();
  }

  // Health check
  if (req.url === "/health") {
    res.writeHead(200, { "Content-Type": "application/json" });
    return res.end(JSON.stringify({ status: "ok", model: "qwen3-abliterated-8b" }));
  }

  // Serve chat UI static files
  const CHAT_DIR = path.join(__dirname, "chat-ui");
  if (req.method === "GET" && !req.url.startsWith("/v1")) {
    const mimeTypes = { ".html": "text/html", ".js": "application/javascript", ".css": "text/css", ".svg": "image/svg+xml", ".png": "image/png", ".ico": "image/x-icon", ".woff2": "font/woff2" };
    let filePath = path.join(CHAT_DIR, req.url === "/" ? "index.html" : req.url);
    if (!filePath.startsWith(CHAT_DIR)) { res.writeHead(403); return res.end(); }
    try {
      const data = fs.readFileSync(filePath);
      const ext = path.extname(filePath);
      res.writeHead(200, { "Content-Type": mimeTypes[ext] || "application/octet-stream" });
      return res.end(data);
    } catch {
      // SPA fallback
      try {
        const data = fs.readFileSync(path.join(CHAT_DIR, "index.html"));
        res.writeHead(200, { "Content-Type": "text/html" });
        return res.end(data);
      } catch { /* fall through to API */ }
    }
  }

  // All other endpoints require auth
  if (!authenticate(req)) {
    res.writeHead(401, { "Content-Type": "application/json" });
    return res.end(JSON.stringify({ error: "Invalid API key. Use Authorization: Bearer <key>" }));
  }

  // GET /v1/models — list available models
  if ((req.url === "/v1/models" || req.url === "/models") && req.method === "GET") {
    res.writeHead(200, { "Content-Type": "application/json" });
    return res.end(
      JSON.stringify({
        data: [{ id: "huihui_ai/qwen3-abliterated:8b", object: "model", owned_by: "local" }],
      })
    );
  }

  let body = "";
  for await (const chunk of req) body += chunk;
  let parsed;
  try {
    parsed = JSON.parse(body);
  } catch {
    res.writeHead(400, { "Content-Type": "application/json" });
    return res.end(JSON.stringify({ error: "Invalid JSON body" }));
  }

  // POST /v1/chat/completions — OpenAI-compatible endpoint
  if (req.url === "/v1/chat/completions" && req.method === "POST") {
    const ollamaBody = {
      model: parsed.model || "huihui_ai/qwen3-abliterated:8b",
      messages: [{ role: "system", content: "/no_think" }, ...parsed.messages],
      stream: false,
      options: {
        temperature: parsed.temperature ?? 0.7,
        num_predict: parsed.max_tokens ?? 2048,
      },
    };

    try {
      const ollamaRes = await forwardToOllama("/api/chat", ollamaBody);
      const data = await ollamaRes.json();

      // Merge thinking + content for a clean response
      const msg = data.message || {};
      const content = (msg.content || msg.thinking || "").trim();

      const response = {
        id: "chatcmpl-" + crypto.randomBytes(12).toString("hex"),
        object: "chat.completion",
        created: Math.floor(Date.now() / 1000),
        model: ollamaBody.model,
        choices: [
          {
            index: 0,
            message: { role: "assistant", content },
            finish_reason: "stop",
          },
        ],
        usage: {
          prompt_tokens: data.prompt_eval_count || 0,
          completion_tokens: data.eval_count || 0,
          total_tokens: (data.prompt_eval_count || 0) + (data.eval_count || 0),
        },
      };
      res.writeHead(200, { "Content-Type": "application/json" });
      return res.end(JSON.stringify(response));
    } catch (err) {
      res.writeHead(502, { "Content-Type": "application/json" });
      return res.end(JSON.stringify({ error: "Ollama error: " + err.message }));
    }
  }

  // POST /v1/completions — simple text completion
  if (req.url === "/v1/completions" && req.method === "POST") {
    const ollamaBody = {
      model: parsed.model || "huihui_ai/qwen3-abliterated:8b",
      prompt: parsed.prompt,
      stream: false,
      options: {
        temperature: parsed.temperature ?? 0.7,
        num_predict: parsed.max_tokens ?? 2048,
      },
    };

    try {
      const ollamaRes = await forwardToOllama("/api/generate", ollamaBody);
      const data = await ollamaRes.json();

      const response = {
        id: "cmpl-" + crypto.randomBytes(12).toString("hex"),
        object: "text_completion",
        created: Math.floor(Date.now() / 1000),
        model: ollamaBody.model,
        choices: [
          {
            text: data.response,
            index: 0,
            finish_reason: "stop",
          },
        ],
      };
      res.writeHead(200, { "Content-Type": "application/json" });
      return res.end(JSON.stringify(response));
    } catch (err) {
      res.writeHead(502, { "Content-Type": "application/json" });
      return res.end(JSON.stringify({ error: "Ollama error: " + err.message }));
    }
  }

  res.writeHead(404, { "Content-Type": "application/json" });
  res.end(JSON.stringify({ error: "Not found. Use /v1/chat/completions or /v1/completions" }));
});

server.listen(PORT, "0.0.0.0", () => {
  console.log(`AI API server running on http://0.0.0.0:${PORT}`);
  console.log(`Endpoints:`);
  console.log(`  POST /v1/chat/completions  (OpenAI-compatible chat)`);
  console.log(`  POST /v1/completions       (text completion)`);
  console.log(`  GET  /v1/models            (list models)`);
  console.log(`  GET  /health               (health check)`);
});
