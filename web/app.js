const state = {
  listening: true,
  activeApp: "launcher",
  history: ["launcher"],
  youtubeQuery: "",
  chromeTabs: [{ title: "Google", url: "https://www.google.com" }],
  activeChromeTab: 0,
  chromeQuery: "",
  whatsappChat: null,
  whatsappDraft: "",
  whatsappMessages: {
    Rahul: ["Hey, are you free for the demo?"],
    Mom: ["Call me when you reach home."],
    "Team Scaler": ["Pitch deck + APK link ready!"],
  },
  wifiEnabled: false,
  bluetoothEnabled: true,
  scrollOffset: 0,
  apiKey: sessionStorage.getItem("azaad_openai_key") || "",
  serverHasKey: false,
  ttsEnabled: true,
  activity: [],
};

const PACKAGE_NAMES = {
  launcher: "com.azaad.launcher",
  youtube: "com.google.android.youtube",
  chrome: "com.android.chrome",
  whatsapp: "com.whatsapp",
  settings: "com.android.settings",
  files: "com.google.android.apps.nbu.files",
};

const els = {
  commandForm: document.getElementById("commandForm"),
  commandInput: document.getElementById("commandInput"),
  micBtn: document.getElementById("micBtn"),
  sampleChips: document.getElementById("sampleChips"),
  taskGoal: document.getElementById("taskGoal"),
  stepList: document.getElementById("stepList"),
  routeUsedPill: document.getElementById("routeUsedPill"),
  outcomeBadge: document.getElementById("outcomeBadge"),
  outcomeText: document.getElementById("outcomeText"),
  phoneActivePkg: document.getElementById("phoneActivePkg"),
  phoneStatusIcons: document.getElementById("phoneStatusIcons"),
  phoneScreen: document.getElementById("phoneScreen"),
  activityList: document.getElementById("activityList"),
  clearActivityBtn: document.getElementById("clearActivityBtn"),
  keyStatusPill: document.getElementById("keyStatusPill"),
  apiKeyInput: document.getElementById("apiKeyInput"),
  saveKeyBtn: document.getElementById("saveKeyBtn"),
  clearKeyBtn: document.getElementById("clearKeyBtn"),
  ttsToggle: document.getElementById("ttsToggle"),
  toggleListeningBtn: document.getElementById("toggleListeningBtn"),
  sessionBadge: document.getElementById("sessionBadge"),
  apkDownloadBtn: document.getElementById("apkDownloadBtn"),
};

function speak(text) {
  if (!state.ttsEnabled || !("speechSynthesis" in window)) return;
  try {
    window.speechSynthesis.cancel();
    const utter = new SpeechSynthesisUtterance(text);
    utter.rate = 1.05;
    window.speechSynthesis.speak(utter);
  } catch {
    // Ignore browser TTS restrictions
  }
}

function setApp(appName) {
  if (state.activeApp !== appName) {
    state.history.push(appName);
    state.activeApp = appName;
    state.scrollOffset = 0;
  }
}

function updateKeyUI() {
  const hasKey = Boolean(state.apiKey || state.serverHasKey);
  if (hasKey) {
    els.keyStatusPill.textContent = "API Key Active (AI fallback enabled)";
    els.keyStatusPill.className = "pill pill-ok";
  } else {
    els.keyStatusPill.textContent = "Key not set (Local mode active)";
    els.keyStatusPill.className = "pill pill-warn";
  }
}

function renderTask(goal, steps, routeLabel, outcomeStatus, outcomeMsg) {
  els.taskGoal.textContent = goal;
  els.routeUsedPill.textContent = routeLabel;
  els.stepList.innerHTML = steps
    .map(
      (s, i) => `
      <li class="step-item">
        <span>${i + 1}. ${escapeHtml(s.label)}</span>
        <span class="pill ${s.status === "FAILED" ? "pill-err" : "pill-ok"}">${s.status}</span>
      </li>`
    )
    .join("");

  els.outcomeBadge.textContent = outcomeStatus;
  els.outcomeBadge.className = `pill ${outcomeStatus === "FAILED" || outcomeStatus === "KEY_NOT_SET" ? "pill-warn" : "pill-ok"}`;
  els.outcomeText.textContent = outcomeMsg;
}

function logActivity(command, route, outcome) {
  state.activity.unshift({
    time: new Date().toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", second: "2-digit" }),
    command,
    route,
    outcome,
  });
  if (state.activity.length === 0) {
    els.activityList.innerHTML = '<li class="activity-empty">No commands executed yet.</li>';
    return;
  }
  els.activityList.innerHTML = state.activity
    .map(
      (item) => `
      <li class="activity-item">
        <strong>${escapeHtml(item.command)}</strong>
        <div class="muted-note">${item.time} &bull; ${item.route} &bull; ${escapeHtml(item.outcome)}</div>
      </li>`
    )
    .join("");
}

function escapeHtml(str) {
  return String(str)
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
}

function renderPhone() {
  els.phoneActivePkg.textContent = PACKAGE_NAMES[state.activeApp] || PACKAGE_NAMES.launcher;
  els.phoneStatusIcons.textContent = `${state.wifiEnabled ? "Wi-Fi" : "No Wi-Fi"} • ${state.bluetoothEnabled ? "BT" : "No BT"} • 86%`;

  let html = "";
  if (state.activeApp === "launcher") {
    html = `
      <div class="sim-header"><span>Android Home</span><span>Azaad Ready</span></div>
      <div class="apps-grid">
        <div class="sim-card"><strong>YouTube</strong><span>Video &amp; search</span></div>
        <div class="sim-card"><strong>Chrome</strong><span>Browser &amp; tabs</span></div>
        <div class="sim-card"><strong>WhatsApp</strong><span>Chats &amp; messages</span></div>
        <div class="sim-card"><strong>Settings</strong><span>Wi-Fi, Bluetooth</span></div>
      </div>
      <div class="sim-card"><strong>Tip</strong><span>Try "Open YouTube and search MrBeast" or "Open WhatsApp".</span></div>
    `;
  } else if (state.activeApp === "youtube") {
    const q = state.youtubeQuery || "Recommended Videos";
    const items = state.youtubeQuery
      ? [
          `${state.youtubeQuery} — Official Video`,
          `${state.youtubeQuery} Highlights (2026)`,
          `Top Moments: ${state.youtubeQuery}`,
          `Behind the Scenes: ${state.youtubeQuery}`,
        ]
      : ["Trending on YouTube", "Tech & Accessibility Demos", "Music Mix", "Live Coding"];
    html = `
      <div class="sim-header"><span>YouTube</span><span>${state.youtubeQuery ? "Search Results" : "Home"}</span></div>
      <div class="sim-searchbar">Search YouTube: ${escapeHtml(q)}</div>
      ${items.slice(state.scrollOffset).map((t) => `<div class="sim-card"><strong>${escapeHtml(t)}</strong><span>Tap or say "scroll down"</span></div>`).join("")}
    `;
  } else if (state.activeApp === "chrome") {
    const tab = state.chromeTabs[state.activeChromeTab] || state.chromeTabs[0];
    const items = state.chromeQuery
      ? [
          `${state.chromeQuery} - Wikipedia`,
          `Understanding ${state.chromeQuery}`,
          `${state.chromeQuery} Guide & Examples`,
          `Latest News on ${state.chromeQuery}`,
        ]
      : ["Google Search", "Top Headlines", "Bookmarks", "Downloads"];
    html = `
      <div class="sim-header"><span>Chrome</span><span>Tabs: ${state.chromeTabs.length}</span></div>
      <div class="sim-searchbar">${escapeHtml(tab.url)}</div>
      ${items.slice(state.scrollOffset).map((t) => `<div class="sim-card"><strong>${escapeHtml(t)}</strong><span>${escapeHtml(tab.title)}</span></div>`).join("")}
    `;
  } else if (state.activeApp === "whatsapp") {
    if (!state.whatsappChat) {
      const chats = Object.keys(state.whatsappMessages);
      html = `
        <div class="sim-header"><span>WhatsApp</span><span>Chats</span></div>
        ${chats
          .slice(state.scrollOffset)
          .map(
            (name) => `
          <div class="sim-card">
            <strong>${escapeHtml(name)}</strong>
            <span>${escapeHtml(state.whatsappMessages[name].slice(-1)[0])}</span>
          </div>`
          )
          .join("")}
      `;
    } else {
      const msgs = state.whatsappMessages[state.whatsappChat] || [];
      html = `
        <div class="sim-header"><span>${escapeHtml(state.whatsappChat)}</span><span>Online</span></div>
        ${msgs.map((m) => `<div class="sim-msg-sent">${escapeHtml(m)}</div>`).join("")}
        <div class="sim-composer">
          <span>${state.whatsappDraft ? escapeHtml(state.whatsappDraft) : "Type a message..."}</span>
          <span>Send</span>
        </div>
      `;
    }
  } else if (state.activeApp === "settings") {
    html = `
      <div class="sim-header"><span>Android Settings</span><span>System</span></div>
      <div class="sim-card"><strong>Wi-Fi</strong><span>${state.wifiEnabled ? "Connected (ON)" : "Disabled (OFF)"}</span></div>
      <div class="sim-card"><strong>Bluetooth</strong><span>${state.bluetoothEnabled ? "Mivi DuoPods A850 (ON)" : "Disabled (OFF)"}</span></div>
      <div class="sim-card"><strong>Accessibility</strong><span>Azaad Service Active</span></div>
    `;
  } else if (state.activeApp === "files") {
    html = `
      <div class="sim-header"><span>Files by Google</span><span>Storage</span></div>
      <div class="sim-card"><strong>Downloads</strong><span>azaad-release.apk (54.4 MB)</span></div>
      <div class="sim-card"><strong>Documents</strong><span>PitchDeck.pdf</span></div>
    `;
  }

  els.phoneScreen.innerHTML = html;
}

function parseAndExecuteLocal(raw) {
  const norm = raw.trim().toLowerCase().replace(/[.?!,;]+$/, "");
  if (!norm) return null;

  // Compound YouTube / Chrome search
  let m = norm.match(/^(?:open|launch|go to|switch to) you\s?tube (?:and|then) search (?:for )?(.+)$/);
  if (m) {
    const q = m[1].trim();
    setApp("youtube");
    state.youtubeQuery = q;
    return {
      goal: `Search YouTube for "${q}"`,
      steps: [
        { label: "YouTube becomes active", status: "COMPLETED" },
        { label: `YouTube searches "${q}"`, status: "COMPLETED" },
      ],
      reply: `Searched YouTube for ${q}.`,
    };
  }

  m = norm.match(/^(?:open|launch|go to|switch to) chrome (?:and|then) search (?:for )?(.+)$/);
  if (m) {
    const q = m[1].trim();
    setApp("chrome");
    state.chromeQuery = q;
    state.chromeTabs[state.activeChromeTab] = { title: `${q} - Search`, url: `https://www.google.com/search?q=${encodeURIComponent(q)}` };
    return {
      goal: `Search Chrome for "${q}"`,
      steps: [
        { label: "Chrome becomes active", status: "COMPLETED" },
        { label: `Chrome navigates to search results for "${q}"`, status: "COMPLETED" },
      ],
      reply: `Searched Chrome for ${q}.`,
    };
  }

  // Direct open apps
  if (/^(?:open|launch|go to|switch to) (?:the )?(youtube|you tube)(?: app)?$/.test(norm)) {
    setApp("youtube");
    return { goal: "Open YouTube", steps: [{ label: "YouTube opens", status: "COMPLETED" }], reply: "Opened YouTube." };
  }
  if (/^(?:open|launch|go to|switch to) (?:the )?(chrome|browser)(?: app)?$/.test(norm)) {
    setApp("chrome");
    return { goal: "Open Chrome", steps: [{ label: "Chrome opens", status: "COMPLETED" }], reply: "Opened Chrome." };
  }
  if (/^(?:open|launch|go to|switch to) (?:the )?whatsapp(?: app)?$/.test(norm)) {
    setApp("whatsapp");
    state.whatsappChat = null;
    return { goal: "Open WhatsApp", steps: [{ label: "WhatsApp opens", status: "COMPLETED" }], reply: "Opened WhatsApp." };
  }
  if (/^(?:open|launch|go to|switch to) (?:the )?settings(?: app)?$/.test(norm)) {
    setApp("settings");
    return { goal: "Open Settings", steps: [{ label: "Settings opens", status: "COMPLETED" }], reply: "Opened Settings." };
  }
  if (/^(?:open|launch|go to|switch to) (?:the )?files(?: app)?$/.test(norm)) {
    setApp("files");
    return { goal: "Open Files", steps: [{ label: "Files opens", status: "COMPLETED" }], reply: "Opened Files." };
  }

  // Search within active app or Chrome default
  m = norm.match(/^(?:search(?: for)?|google|look up) (.+)$/);
  if (m) {
    const q = m[1].trim();
    if (state.activeApp === "youtube") {
      state.youtubeQuery = q;
      return {
        goal: `Search YouTube for "${q}"`,
        steps: [{ label: `YouTube displays results for "${q}"`, status: "COMPLETED" }],
        reply: `Searched YouTube for ${q}.`,
      };
    }
    setApp("chrome");
    state.chromeQuery = q;
    state.chromeTabs[state.activeChromeTab] = { title: `${q} - Search`, url: `https://www.google.com/search?q=${encodeURIComponent(q)}` };
    return {
      goal: `Search Chrome for "${q}"`,
      steps: [{ label: `Chrome searches "${q}"`, status: "COMPLETED" }],
      reply: `Searched Chrome for ${q}.`,
    };
  }

  // Chrome tabs
  if (["new tab", "create tab", "create new tab", "open new tab", "open a new tab"].includes(norm)) {
    setApp("chrome");
    state.chromeTabs.push({ title: "New Tab", url: "chrome://newtab" });
    state.activeChromeTab = state.chromeTabs.length - 1;
    state.chromeQuery = "";
    return {
      goal: "Create new tab in Chrome",
      steps: [{ label: `Tab ${state.chromeTabs.length} opened`, status: "COMPLETED" }],
      reply: "Opened a new tab.",
    };
  }
  if (["show tabs", "open tabs"].includes(norm)) {
    setApp("chrome");
    return {
      goal: "Show Chrome tabs",
      steps: [{ label: `${state.chromeTabs.length} open tab(s)`, status: "COMPLETED" }],
      reply: `You have ${state.chromeTabs.length} tab open.`,
    };
  }

  // WhatsApp open chat / type / send
  m = norm.match(/^(?:open|click|tap) (?:chat with |conversation with )?([a-z0-9 ]+?)(?:'s)?(?: chat)?$/);
  if (m && state.activeApp === "whatsapp") {
    const target = m[1].trim();
    const matched = Object.keys(state.whatsappMessages).find((k) => k.toLowerCase().includes(target));
    if (matched) {
      state.whatsappChat = matched;
      return {
        goal: `Open WhatsApp chat with ${matched}`,
        steps: [{ label: `Chat with ${matched} opened`, status: "COMPLETED" }],
        reply: `Opened chat with ${matched}.`,
      };
    }
  }

  m = norm.match(/^(?:type|enter|write)(?: message)? (.+)$/);
  if (m) {
    const text = raw.trim().slice(raw.trim().toLowerCase().indexOf(m[1]));
    if (state.activeApp === "whatsapp") {
      if (!state.whatsappChat) state.whatsappChat = "Rahul";
      state.whatsappDraft = text;
      return {
        goal: `Type "${text}" into WhatsApp`,
        steps: [{ label: "Text placed into composer", status: "COMPLETED" }],
        reply: "Typed message.",
      };
    }
  }

  if (["send", "send it", "send message"].includes(norm) && state.activeApp === "whatsapp") {
    if (!state.whatsappChat) state.whatsappChat = "Rahul";
    const msg = state.whatsappDraft || "Hello!";
    state.whatsappMessages[state.whatsappChat].push(msg);
    state.whatsappDraft = "";
    return {
      goal: `Send message to ${state.whatsappChat}`,
      steps: [{ label: `Message "${msg}" sent`, status: "COMPLETED" }],
      reply: `Sent to ${state.whatsappChat}.`,
    };
  }

  // Settings toggles
  if (norm.includes("wi-fi") || norm.includes("wifi")) {
    setApp("settings");
    state.wifiEnabled = !norm.includes("off") && !norm.includes("disable");
    return {
      goal: `${state.wifiEnabled ? "Enable" : "Disable"} Wi-Fi`,
      steps: [{ label: `Wi-Fi turned ${state.wifiEnabled ? "ON" : "OFF"}`, status: "COMPLETED" }],
      reply: `Wi-Fi turned ${state.wifiEnabled ? "on" : "off"}.`,
    };
  }

  // Scroll & Navigation
  if (["scroll", "scroll down", "page down"].includes(norm)) {
    state.scrollOffset = Math.min(state.scrollOffset + 1, 2);
    return {
      goal: "Scroll down",
      steps: [{ label: "Scrolled vertical list down", status: "COMPLETED" }],
      reply: "Scrolled down.",
    };
  }
  if (["scroll up", "page up"].includes(norm)) {
    state.scrollOffset = Math.max(state.scrollOffset - 1, 0);
    return {
      goal: "Scroll up",
      steps: [{ label: "Scrolled vertical list up", status: "COMPLETED" }],
      reply: "Scrolled up.",
    };
  }
  if (["go back", "back"].includes(norm)) {
    if (state.activeApp === "whatsapp" && state.whatsappChat) {
      state.whatsappChat = null;
    } else if (state.history.length > 1) {
      state.history.pop();
      state.activeApp = state.history[state.history.length - 1];
    }
    return { goal: "Navigate back", steps: [{ label: "Returned to previous screen", status: "COMPLETED" }], reply: "Went back." };
  }
  if (["go home", "home"].includes(norm)) {
    setApp("launcher");
    return { goal: "Go to home screen", steps: [{ label: "Returned to launcher", status: "COMPLETED" }], reply: "Home screen." };
  }

  return null;
}

async function runCommand(raw) {
  const command = raw.trim();
  if (!command) return;

  const localResult = parseAndExecuteLocal(command);
  if (localResult) {
    renderTask(localResult.goal, localResult.steps, "FAST_LOCAL", "SUCCESS", localResult.reply);
    renderPhone();
    logActivity(command, "FAST_LOCAL", localResult.reply);
    speak(localResult.reply);
    return;
  }

  // AI Fallback when command is open-ended
  try {
    const res = await fetch("/api/interpret", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        transcript: command,
        activeApp: state.activeApp,
        apiKey: state.apiKey,
      }),
    });
    const data = await res.json();
    if (!data.ok) {
      renderTask(
        command,
        [{ label: "Local fast-path did not match; checked AI fallback", status: "FAILED" }],
        "AI_FALLBACK",
        data.code || "KEY_NOT_SET",
        data.message || "OpenAI API key not set."
      );
      logActivity(command, "AI_FALLBACK", data.message || "Key not set");
      return;
    }
    renderTask(
      command,
      [{ label: "Interpreted via OpenAI Responses API", status: "COMPLETED" }],
      "AI_FALLBACK",
      "SUCCESS",
      data.outputText || "Executed."
    );
    logActivity(command, "AI_FALLBACK", data.outputText || "Executed.");
    speak(data.outputText || "Done.");
  } catch {
    renderTask(
      command,
      [{ label: "AI fallback unavailable in static mode", status: "FAILED" }],
      "AI_FALLBACK",
      "KEY_NOT_SET",
      "OpenAI API key not set. Add a key in Settings or try a deterministic local command."
    );
  }
}

// Event wiring
els.commandForm.addEventListener("submit", (e) => {
  e.preventDefault();
  const val = els.commandInput.value;
  els.commandInput.value = "";
  runCommand(val);
});

els.sampleChips.addEventListener("click", (e) => {
  const chip = e.target.closest("[data-cmd]");
  if (chip) runCommand(chip.dataset.cmd);
});

document.querySelectorAll(".nav-dot[data-cmd]").forEach((btn) => {
  btn.addEventListener("click", () => runCommand(btn.dataset.cmd));
});

document.querySelectorAll(".tab-btn").forEach((btn) => {
  btn.addEventListener("click", () => {
    document.querySelectorAll(".tab-btn").forEach((b) => b.classList.remove("active"));
    document.querySelectorAll(".tab-pane").forEach((p) => p.classList.remove("active"));
    btn.classList.add("active");
    document.getElementById(`tab-${btn.dataset.tab}`).classList.add("active");
  });
});

document.querySelectorAll(".app-tile[data-open]").forEach((tile) => {
  tile.addEventListener("click", () => runCommand(`Open ${tile.dataset.open}`));
});

els.saveKeyBtn.addEventListener("click", () => {
  state.apiKey = els.apiKeyInput.value.trim();
  if (state.apiKey) {
    sessionStorage.setItem("azaad_openai_key", state.apiKey);
  } else {
    sessionStorage.removeItem("azaad_openai_key");
  }
  updateKeyUI();
});

els.clearKeyBtn.addEventListener("click", () => {
  state.apiKey = "";
  els.apiKeyInput.value = "";
  sessionStorage.removeItem("azaad_openai_key");
  updateKeyUI();
});

els.ttsToggle.addEventListener("change", () => {
  state.ttsEnabled = els.ttsToggle.checked;
});

els.clearActivityBtn.addEventListener("click", () => {
  state.activity = [];
  els.activityList.innerHTML = '<li class="activity-empty">No commands executed yet.</li>';
});

els.toggleListeningBtn.addEventListener("click", () => {
  state.listening = !state.listening;
  els.sessionBadge.textContent = state.listening ? "LISTENING" : "STANDBY";
  els.sessionBadge.className = `badge ${state.listening ? "badge-live" : "badge-muted"}`;
  els.toggleListeningBtn.textContent = state.listening ? "Pause" : "Resume";
});

// Browser Web Speech API mic input
const SpeechRecognition = window.SpeechRecognition || window.webkitSpeechRecognition;
if (SpeechRecognition) {
  const recognition = new SpeechRecognition();
  recognition.lang = "en-US";
  recognition.interimResults = false;
  els.micBtn.addEventListener("click", () => {
    els.micBtn.classList.add("recording");
    recognition.start();
  });
  recognition.onresult = (event) => {
    els.micBtn.classList.remove("recording");
    const transcript = event.results[0][0].transcript;
    els.commandInput.value = transcript;
    runCommand(transcript);
  };
  recognition.onerror = () => els.micBtn.classList.remove("recording");
  recognition.onend = () => els.micBtn.classList.remove("recording");
} else {
  els.micBtn.disabled = true;
  els.micBtn.title = "Speech recognition unavailable in this browser";
}

// Check Docker/Node backend health & local APK availability
fetch("/api/health")
  .then((r) => r.json())
  .then((health) => {
    state.serverHasKey = Boolean(health.hasServerKey);
    if (health.hasReleaseApk) {
      els.apkDownloadBtn.href = "/apk/azaad-release.apk";
      els.apkDownloadBtn.removeAttribute("target");
    } else if (health.hasDebugApk) {
      els.apkDownloadBtn.href = "/apk/azaad-debug.apk";
      els.apkDownloadBtn.removeAttribute("target");
    }
    updateKeyUI();
  })
  .catch(() => {
    // Pure static hosting (e.g. Vercel): local deterministic commands still work
    updateKeyUI();
  });

renderPhone();
updateKeyUI();
