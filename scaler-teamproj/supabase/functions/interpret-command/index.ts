import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const ALLOWED_WORKFLOW_IDS = new Set([
  "OPEN_APP",
  "CHROME_SEARCH",
  "CHROME_OPEN_URL",
  "CHROME_SHOW_TABS",
  "CHROME_SELECT_TAB",
  "CHROME_FIND_LINK",
  "CHROME_OPEN_LINK",
  "CHROME_SCROLL",
  "CHROME_BACK",
  "FORM_FILL",
  "SETTINGS_NAVIGATE",
  "SETTINGS_TOGGLE",
  "FILES_NAVIGATE",
  "FILES_OPEN",
  "WHATSAPP_FIND_CONTACT",
  "WHATSAPP_OPEN_CONTACT",
  "WHATSAPP_COMPOSE",
  "WHATSAPP_SEND",
]);

const ALLOWED_APPLICATIONS = new Set([
  "CHROME",
  "ANDROID_SETTINGS",
  "FILES",
  "WHATSAPP",
]);

const ALLOWED_STATUSES = new Set([
  "PARSED",
  "NEEDS_CLARIFICATION",
  "UNSUPPORTED",
]);

const MAX_WORKFLOW_REQUESTS = 5;

const RESPONSE_SCHEMA = {
  type: "object",
  additionalProperties: false,
  required: ["status", "workflowRequests", "clarification"],
  properties: {
    status: {
      type: "string",
      enum: ["PARSED", "NEEDS_CLARIFICATION", "UNSUPPORTED"],
    },
    workflowRequests: {
      type: "array",
      items: {
        type: "object",
        additionalProperties: false,
        required: [
          "workflowId",
          "application",
          "targetName",
          "literalPayload",
          "direction",
          "ordinal",
        ],
        properties: {
          workflowId: {
            type: "string",
            enum: Array.from(ALLOWED_WORKFLOW_IDS),
          },
          application: {
            type: "string",
            enum: Array.from(ALLOWED_APPLICATIONS),
          },
          targetName: {
            type: ["string", "null"],
          },
          literalPayload: {
            type: ["string", "null"],
          },
          direction: {
            anyOf: [
              { type: "string", enum: ["UP", "DOWN", "LEFT", "RIGHT"] },
              { type: "null" },
            ],
          },
          ordinal: {
            type: ["integer", "null"],
          },
        },
      },
    },
    clarification: {
      type: ["string", "null"],
    },
  },
};

function jsonResponse(body: Record<string, unknown>, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function validateParsedOutput(raw: unknown, transcript: string): Record<string, unknown> | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  const obj = raw as Record<string, unknown>;
  const keys = Object.keys(obj);
  if (keys.some((k) => k !== "status" && k !== "workflowRequests" && k !== "clarification")) {
    return null;
  }

  const status = obj.status;
  if (typeof status !== "string" || !ALLOWED_STATUSES.has(status)) return null;
  if (!Array.isArray(obj.workflowRequests) || obj.workflowRequests.length > MAX_WORKFLOW_REQUESTS) {
    return null;
  }
  if (obj.clarification !== null && typeof obj.clarification !== "string") return null;

  const lowerTranscript = transcript.toLowerCase();

  for (const item of obj.workflowRequests) {
    if (!item || typeof item !== "object" || Array.isArray(item)) return null;
    const reqObj = item as Record<string, unknown>;
    const reqKeys = Object.keys(reqObj);
    const allowedReqKeys = new Set([
      "workflowId",
      "application",
      "targetName",
      "literalPayload",
      "direction",
      "ordinal",
    ]);
    if (reqKeys.some((k) => !allowedReqKeys.has(k))) return null;

    if (typeof reqObj.workflowId !== "string" || !ALLOWED_WORKFLOW_IDS.has(reqObj.workflowId)) {
      return null;
    }
    if (typeof reqObj.application !== "string" || !ALLOWED_APPLICATIONS.has(reqObj.application)) {
      return null;
    }
    if (reqObj.targetName !== null && typeof reqObj.targetName !== "string") return null;
    if (reqObj.literalPayload !== null && typeof reqObj.literalPayload !== "string") return null;
    if (
      reqObj.direction !== null &&
      reqObj.direction !== "UP" &&
      reqObj.direction !== "DOWN" &&
      reqObj.direction !== "LEFT" &&
      reqObj.direction !== "RIGHT"
    ) {
      return null;
    }
    if (
      reqObj.ordinal !== null &&
      (typeof reqObj.ordinal !== "number" || !Number.isInteger(reqObj.ordinal) || reqObj.ordinal < 1)
    ) {
      return null;
    }

    if (typeof reqObj.literalPayload === "string" && reqObj.literalPayload.trim().length > 0) {
      const normalizedLiteral = reqObj.literalPayload.trim().toLowerCase();
      if (!lowerTranscript.includes(normalizedLiteral)) {
        return {
          status: "NEEDS_CLARIFICATION",
          workflowRequests: [],
          clarification: "Please repeat the exact phrase or address you want me to use.",
        };
      }
    }
  }

  return obj;
}

function extractOutputText(responsePayload: Record<string, unknown>): string | null {
  if (typeof responsePayload.output_text === "string" && responsePayload.output_text.trim()) {
    return responsePayload.output_text;
  }
  const output = responsePayload.output;
  if (!Array.isArray(output)) return null;
  for (const item of output) {
    if (!item || typeof item !== "object") continue;
    const content = (item as Record<string, unknown>).content;
    if (!Array.isArray(content)) continue;
    for (const part of content) {
      if (!part || typeof part !== "object") continue;
      const text = (part as Record<string, unknown>).text;
      if (typeof text === "string" && text.trim()) {
        return text;
      }
    }
  }
  return null;
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") {
    return jsonResponse(
      { errorCode: "METHOD_NOT_ALLOWED", message: "POST required." },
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
      { errorCode: "SUPABASE_UNAVAILABLE", message: "Supabase environment missing." },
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

  const openAiKey = Deno.env.get("OPENAI_API_KEY")?.trim();
  const taskModel = Deno.env.get("OPENAI_TASK_MODEL")?.trim() || "gpt-6.2-sol";
  const reasoningEffort = Deno.env.get("OPENAI_REASONING_EFFORT")?.trim() || "low";

  if (!openAiKey) {
    return jsonResponse(
      {
        errorCode: "OPENAI_CONFIGURATION_MISSING",
        message: "AI interpreter configuration is missing on the server.",
      },
      503,
    );
  }

  let body: Record<string, unknown>;
  try {
    body = await req.json();
  } catch {
    return jsonResponse(
      { errorCode: "INVALID_WORKFLOW_REQUEST", message: "Invalid JSON request body." },
      400,
    );
  }

  const transcript = typeof body.transcript === "string" ? body.transcript.trim() : "";
  const activePackage = typeof body.activePackage === "string" ? body.activePackage.trim() : null;
  const catalogueVersion =
    typeof body.workflowCatalogueVersion === "string" ? body.workflowCatalogueVersion.trim() : "1.0";

  if (!transcript || transcript.length > 1000) {
    return jsonResponse(
      { errorCode: "INVALID_WORKFLOW_REQUEST", message: "Valid non-empty transcript required." },
      400,
    );
  }

  const systemPrompt = [
    "You are Azaad's constrained English command interpreter.",
    "Map the user's English instruction into at most 5 ordered high-level workflow requests from the allowed catalogue.",
    "Never invent unsupported apps, passwords/OTP/payment actions, or screen-reading/summarization tasks.",
    "If the request asks to read webpage articles, PDFs, documents, or WhatsApp messages, return status UNSUPPORTED.",
    "If a target or search query is missing or ambiguous, return status NEEDS_CLARIFICATION with a short English question in clarification.",
    "Preserve exact words from the transcript for literalPayload without rewriting or translating.",
    `Catalogue version: ${catalogueVersion}.`,
    "Allowed applications: CHROME, ANDROID_SETTINGS, FILES, WHATSAPP.",
    "Allowed workflows:",
    Array.from(ALLOWED_WORKFLOW_IDS).join(", "),
  ].join("\n");

  const userPrompt = JSON.stringify({
    transcript,
    activePackage,
  });

  const controller = new AbortController();
  const timeoutId = setTimeout(() => controller.abort(), 25_000);

  try {
    const response = await fetch("https://api.openai.com/v1/responses", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${openAiKey}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        model: taskModel,
        reasoning: { effort: reasoningEffort },
        input: [
          { role: "system", content: systemPrompt },
          { role: "user", content: userPrompt },
        ],
        text: {
          format: {
            type: "json_schema",
            name: "azaad_command_interpretation",
            strict: true,
            schema: RESPONSE_SCHEMA,
          },
        },
      }),
      signal: controller.signal,
    });

    if (!response.ok) {
      return jsonResponse(
        {
          errorCode: "AI_INTERPRETATION_FAILED",
          message: `AI interpreter provider returned ${response.status}.`,
        },
        502,
      );
    }

    const rawPayload = await response.json();
    const outputText = extractOutputText(rawPayload);
    if (!outputText) {
      return jsonResponse(
        {
          errorCode: "INVALID_WORKFLOW_REQUEST",
          message: "AI interpreter returned an empty response.",
        },
        502,
      );
    }

    let parsedJson: unknown;
    try {
      parsedJson = JSON.parse(outputText);
    } catch {
      return jsonResponse(
        {
          errorCode: "INVALID_WORKFLOW_REQUEST",
          message: "AI interpreter returned malformed JSON.",
        },
        502,
      );
    }

    const validated = validateParsedOutput(parsedJson, transcript);
    if (!validated) {
      return jsonResponse(
        {
          errorCode: "INVALID_WORKFLOW_REQUEST",
          message: "AI interpreter response failed schema validation.",
        },
        422,
      );
    }

    return jsonResponse(validated);
  } catch (err) {
    const isTimeout = err instanceof DOMException && err.name === "AbortError";
    return jsonResponse(
      {
        errorCode: "AI_INTERPRETATION_FAILED",
        message: isTimeout ? "AI interpretation timed out." : "AI interpretation request failed.",
      },
      isTimeout ? 504 : 502,
    );
  } finally {
    clearTimeout(timeoutId);
  }
});
