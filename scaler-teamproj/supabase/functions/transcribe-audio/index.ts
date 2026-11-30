import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const MAX_AUDIO_BYTES = 10 * 1024 * 1024; // 10 MB
const ALLOWED_WAV_MIME_TYPES = new Set([
  "audio/wav",
  "audio/wave",
  "audio/x-wav",
  "audio/vnd.wave",
]);

function jsonResponse(body: Record<string, unknown>, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function isValidWavHeader(bytes: Uint8Array): boolean {
  if (bytes.byteLength < 44) return false;
  const riff = String.fromCharCode(bytes[0], bytes[1], bytes[2], bytes[3]);
  const wave = String.fromCharCode(bytes[8], bytes[9], bytes[10], bytes[11]);
  return riff === "RIFF" && wave === "WAVE";
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") {
    return jsonResponse(
      { success: false, errorCode: "METHOD_NOT_ALLOWED", message: "POST required." },
      405,
    );
  }

  const authHeader = req.headers.get("Authorization");
  if (!authHeader || !authHeader.startsWith("Bearer ")) {
    return jsonResponse(
      { success: false, errorCode: "AUTH_REQUIRED", message: "Missing bearer token." },
      401,
    );
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL");
  const supabaseAnonKey = Deno.env.get("SUPABASE_ANON_KEY");
  if (!supabaseUrl || !supabaseAnonKey) {
    return jsonResponse(
      { success: false, errorCode: "SUPABASE_UNAVAILABLE", message: "Supabase auth environment missing." },
      500,
    );
  }

  const supabase = createClient(supabaseUrl, supabaseAnonKey, {
    global: { headers: { Authorization: authHeader } },
  });
  const { data: userData, error: userError } = await supabase.auth.getUser();
  if (userError || !userData?.user) {
    return jsonResponse(
      { success: false, errorCode: "AUTH_REQUIRED", message: "Invalid or expired session." },
      401,
    );
  }

  const openAiKey = Deno.env.get("OPENAI_API_KEY")?.trim();
  const sttModel = Deno.env.get("OPENAI_STT_MODEL")?.trim() || "gpt-transcribe";
  if (!openAiKey) {
    return jsonResponse(
      {
        success: false,
        errorCode: "OPENAI_CONFIGURATION_MISSING",
        message: "Speech transcription configuration is missing on the server.",
      },
      503,
    );
  }

  const contentType = req.headers.get("content-type") ?? "";
  if (!contentType.toLowerCase().includes("multipart/form-data")) {
    return jsonResponse(
      { success: false, errorCode: "STT_FAILED", message: "Expected multipart/form-data request." },
      400,
    );
  }

  let formData: FormData;
  try {
    formData = await req.formData();
  } catch {
    return jsonResponse(
      { success: false, errorCode: "STT_FAILED", message: "Malformed multipart payload." },
      400,
    );
  }

  const fileEntry = formData.get("file");
  if (!(fileEntry instanceof File)) {
    return jsonResponse(
      { success: false, errorCode: "STT_FAILED", message: "Audio file field 'file' is required." },
      400,
    );
  }

  if (fileEntry.size === 0) {
    return jsonResponse(
      { success: false, errorCode: "EMPTY_TRANSCRIPT", message: "Audio file is empty." },
      400,
    );
  }

  if (fileEntry.size > MAX_AUDIO_BYTES) {
    return jsonResponse(
      { success: false, errorCode: "STT_FAILED", message: "Audio file exceeds 10 MB limit." },
      413,
    );
  }

  const normalizedMime = fileEntry.type.split(";")[0].trim().toLowerCase();
  if (!ALLOWED_WAV_MIME_TYPES.has(normalizedMime)) {
    return jsonResponse(
      { success: false, errorCode: "STT_FAILED", message: "Only WAV audio files are accepted." },
      415,
    );
  }

  const audioBytes = new Uint8Array(await fileEntry.arrayBuffer());
  if (!isValidWavHeader(audioBytes)) {
    return jsonResponse(
      { success: false, errorCode: "STT_FAILED", message: "Invalid WAV container header." },
      400,
    );
  }

  const openAiForm = new FormData();
  openAiForm.append(
    "file",
    new Blob([audioBytes], { type: "audio/wav" }),
    "speech.wav",
  );
  openAiForm.append("model", sttModel);
  openAiForm.append("language", "en");
  openAiForm.append("response_format", "json");

  const controller = new AbortController();
  const timeoutId = setTimeout(() => controller.abort(), 30_000);

  try {
    const response = await fetch("https://api.openai.com/v1/audio/transcriptions", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${openAiKey}`,
      },
      body: openAiForm,
      signal: controller.signal,
    });

    if (!response.ok) {
      return jsonResponse(
        {
          success: false,
          errorCode: "STT_FAILED",
          message: `Speech transcription provider failed (${response.status}).`,
        },
        502,
      );
    }

    const payload = await response.json();
    const transcript = typeof payload?.text === "string" ? payload.text.trim() : "";

    if (!transcript) {
      return jsonResponse(
        {
          success: false,
          errorCode: "EMPTY_TRANSCRIPT",
          message: "No speech detected in audio segment.",
        },
        422,
      );
    }

    // Intentionally ignore any language metadata and do not log audio or transcript.
    return jsonResponse({
      success: true,
      transcript,
    });
  } catch (err) {
    const isTimeout = err instanceof DOMException && err.name === "AbortError";
    return jsonResponse(
      {
        success: false,
        errorCode: "STT_FAILED",
        message: isTimeout ? "Speech transcription timed out." : "Speech transcription request failed.",
      },
      isTimeout ? 504 : 502,
    );
  } finally {
    clearTimeout(timeoutId);
  }
});
