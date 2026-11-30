const http = require("http");
const fs = require("fs");
const path = require("path");

const PORT = Number(process.env.PORT || 3000);
const WEB_DIR = __dirname;
const APK_DIRS = [
  path.resolve(WEB_DIR, "..", "apk"),
  path.resolve(WEB_DIR, "..", "scaler-teamproj", "apk"),
];

const MIME_TYPES = {
  ".html": "text/html; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".js": "application/javascript; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".apk": "application/vnd.android.package-archive",
};

function sendJson(res, statusCode, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(statusCode, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": Buffer.byteLength(body),
  });
  res.end(body);
}

function resolveApkFile(filename) {
  const safeName = path.basename(filename);
  for (const dir of APK_DIRS) {
    const candidate = path.join(dir, safeName);
    if (fs.existsSync(candidate) && fs.statSync(candidate).isFile()) {
      return candidate;
    }
  }
  return null;
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    let raw = "";
    req.on("data", (chunk) => {
      raw += chunk;
      if (raw.length > 1024 * 64) {
        reject(new Error("Request body too large"));
      }
    });
    req.on("end", () => {
      try {
        resolve(raw ? JSON.parse(raw) : {});
      } catch {
        reject(new Error("Invalid JSON"));
      }
    });
    req.on("error", reject);
  });
}

async function handleInterpret(req, res) {
  let body;
  try {
    body = await readJsonBody(req);
  } catch (err) {
    return sendJson(res, 400, { ok: false, message: err.message });
  }

  const transcript = String(body.transcript || "").trim();
  const activeApp = String(body.activeApp || "launcher");
  const apiKey = String(body.apiKey || process.env.OPENAI_API_KEY || "").trim();

  if (!apiKey) {
    return sendJson(res, 200, {
      ok: false,
      code: "KEY_NOT_SET",
      message: "OpenAI API key not set. Add a key in Settings to use AI fallback, or try a local deterministic command.",
    });
  }

  try {
    const response = await fetch("https://api.openai.com/v1/responses", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${apiKey}`,
      },
      body: JSON.stringify({
        model: "gpt-4.1-mini",
        input: [
          {
            role: "system",
            content:
              "You are Azaad, a concise voice-accessibility assistant. Given the user's voice command and active Android app, reply with a short JSON object: {\"action\": string, \"reply\": string, \"targetApp\": \"youtube\"|\"chrome\"|\"whatsapp\"|\"settings\"|\"files\"|\"launcher\"}.",
          },
          {
            role: "user",
            content: `Active app: ${activeApp}\nCommand: ${transcript}`,
          },
        ],
      }),
    });

    if (!response.ok) {
      const errText = await response.text();
      return sendJson(res, 200, {
        ok: false,
        code: "AI_ERROR",
        message: `OpenAI API returned ${response.status}: ${errText.slice(0, 160)}`,
      });
    }

    const data = await response.json();
    const outputText =
      data.output_text ||
      data.output?.flatMap((o) => o.content || []).map((c) => c.text).filter(Boolean).join("\n") ||
      "";
    return sendJson(res, 200, { ok: true, outputText });
  } catch (err) {
    return sendJson(res, 200, {
      ok: false,
      code: "NETWORK_ERROR",
      message: `AI request failed: ${err.message}`,
    });
  }
}

async function handleYouTubeSearch(req, res, query) {
  if (!query) return sendJson(res, 200, { ok: true, videos: [] });
  try {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 5000);
    const html = await fetch(
      `https://www.youtube.com/results?search_query=${encodeURIComponent(query)}`,
      {
        headers: { "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64)" },
        signal: controller.signal,
      }
    ).then((r) => r.text());
    clearTimeout(timer);

    const match = html.match(/var ytInitialData = (\{.*?\});<\/script>/);
    if (!match) return sendJson(res, 200, { ok: false, videos: [] });

    const data = JSON.parse(match[1]);
    const contents =
      data?.contents?.twoColumnSearchResultsRenderer?.primaryContents
        ?.sectionListRenderer?.contents?.[0]?.itemSectionRenderer?.contents || [];

    const videos = [];
    for (const item of contents) {
      const v = item.videoRenderer;
      if (!v || !v.videoId) continue;
      videos.push({
        videoId: v.videoId,
        title: v.title?.runs?.map((r) => r.text).join("") || "YouTube Video",
        channel: v.ownerText?.runs?.map((r) => r.text).join("") || "",
        views: v.shortViewCountText?.simpleText || "",
        duration: v.lengthText?.simpleText || "",
        thumbnail: `https://i.ytimg.com/vi/${v.videoId}/hqdefault.jpg`,
      });
      if (videos.length >= 6) break;
    }
    return sendJson(res, 200, { ok: true, videos });
  } catch (err) {
    return sendJson(res, 200, { ok: false, videos: [], error: err.message });
  }
}

const server = http.createServer((req, res) => {
  const parsedUrl = new URL(req.url || "/", `http://${req.headers.host || "localhost"}`);
  const urlPath = parsedUrl.pathname;

  if (req.method === "GET" && urlPath === "/api/youtube") {
    return handleYouTubeSearch(req, res, parsedUrl.searchParams.get("q") || "");
  }

  if (req.method === "GET" && urlPath === "/api/health") {
    return sendJson(res, 200, {
      ok: true,
      hasServerKey: Boolean(process.env.OPENAI_API_KEY),
      hasReleaseApk: Boolean(resolveApkFile("azaad-release.apk")),
      hasDebugApk: Boolean(resolveApkFile("azaad-debug.apk")),
    });
  }

  if (req.method === "POST" && urlPath === "/api/interpret") {
    return handleInterpret(req, res);
  }

  if (req.method === "GET" && urlPath.startsWith("/apk/")) {
    const apkPath = resolveApkFile(urlPath.slice("/apk/".length));
    if (!apkPath) {
      res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
      return res.end("APK not found locally.");
    }
    const stat = fs.statSync(apkPath);
    res.writeHead(200, {
      "Content-Type": MIME_TYPES[".apk"],
      "Content-Length": stat.size,
      "Content-Disposition": `attachment; filename="${path.basename(apkPath)}"`,
    });
    return fs.createReadStream(apkPath).pipe(res);
  }

  const relativePath = urlPath === "/" ? "index.html" : urlPath.replace(/^\/+/, "");
  const filePath = path.resolve(WEB_DIR, relativePath);
  if (!filePath.startsWith(WEB_DIR) || !fs.existsSync(filePath) || fs.statSync(filePath).isDirectory()) {
    const fallback = path.join(WEB_DIR, "index.html");
    res.writeHead(200, { "Content-Type": MIME_TYPES[".html"] });
    return fs.createReadStream(fallback).pipe(res);
  }

  const ext = path.extname(filePath).toLowerCase();
  res.writeHead(200, { "Content-Type": MIME_TYPES[ext] || "application/octet-stream" });
  return fs.createReadStream(filePath).pipe(res);
});

server.listen(PORT, "0.0.0.0", () => {
  console.log(`Azaad Web App listening on http://localhost:${PORT}`);
});
