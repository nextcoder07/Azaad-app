import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

function jsonResponse(body: Record<string, unknown>, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

Deno.serve(async (req: Request) => {
  if (req.method !== "GET" && req.method !== "POST") {
    return jsonResponse(
      { errorCode: "METHOD_NOT_ALLOWED", message: "GET or POST required." },
      405,
    );
  }

  const authHeader = req.headers.get("Authorization");
  if (!authHeader || !authHeader.startsWith("Bearer ")) {
    return jsonResponse(
      { errorCode: "AUTH_REQUIRED", message: "Missing bearer token." },
      401,
    );
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL");
  const supabaseAnonKey = Deno.env.get("SUPABASE_ANON_KEY");
  if (!supabaseUrl || !supabaseAnonKey) {
    return jsonResponse(
      {
        supabase: "UNAVAILABLE",
        sttConfiguration: "UNAVAILABLE",
        aiConfiguration: "UNAVAILABLE",
      },
      500,
    );
  }

  const supabase = createClient(supabaseUrl, supabaseAnonKey, {
    global: { headers: { Authorization: authHeader } },
  });
  const { data: userData, error: userError } = await supabase.auth.getUser();
  if (userError || !userData?.user) {
    return jsonResponse(
      { errorCode: "AUTH_REQUIRED", message: "Invalid or expired session." },
      401,
    );
  }

  const openAiKey = Deno.env.get("OPENAI_API_KEY")?.trim() ?? "";
  const sttModel = Deno.env.get("OPENAI_STT_MODEL")?.trim() ?? "";
  const taskModel = Deno.env.get("OPENAI_TASK_MODEL")?.trim() ?? "";
  const reasoningEffort = Deno.env.get("OPENAI_REASONING_EFFORT")?.trim() ?? "";

  const hasApiKey = openAiKey.length > 0;
  const sttConfigured = hasApiKey && (sttModel === "" || sttModel === "gpt-transcribe");
  const aiConfigured =
    hasApiKey &&
    (taskModel === "" || taskModel === "gpt-6.2-sol") &&
    (reasoningEffort === "" || ["low", "medium", "high"].includes(reasoningEffort));

  // Never return or log secret values.
  return jsonResponse({
    supabase: "REACHABLE",
    sttConfiguration: sttConfigured
      ? "CONFIGURED"
      : hasApiKey
      ? "INVALID_CONFIGURATION"
      : "UNAVAILABLE",
    aiConfiguration: aiConfigured
      ? "CONFIGURED"
      : hasApiKey
      ? "INVALID_CONFIGURATION"
      : "UNAVAILABLE",
  });
});
