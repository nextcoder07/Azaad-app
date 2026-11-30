const state = {
  sessionActive: false,
  listening: true,
  activeApp: "launcher",
  history: ["launcher"],
  youtubeQuery: "",
  youtubeVideos: [],
  youtubePlayingId: null,
  youtubeLoading: false,
  chromeTabs: [{ title: "Google", url: "https://www.google.com", results: [], article: null }],
  activeChromeTab: 0,
  chromeQuery: "",
  chromeLoading: false,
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
  testAiBtn: document.getElementById("testAiBtn"),
  apiTestNote: document.getElementById("apiTestNote"),
  keyLabelText: document.getElementById("keyLabelText"),
  ttsSpeedRange: document.getElementById("ttsSpeedRange"),
  ttsSpeedVal: document.getElementById("ttsSpeedVal"),
  silenceRange: document.getElementById("silenceRange"),
  silenceVal: document.getElementById("silenceVal"),
  deleteHistoryBtn: document.getElementById("deleteHistoryBtn"),
  clearTempBtn: document.getElementById("clearTempBtn"),
  activeAppLine: document.getElementById("activeAppLine"),
  taskStateLine: document.getElementById("taskStateLine"),
  ttsToggle: document.getElementById("ttsToggle"),
  toggleListeningBtn: document.getElementById("toggleListeningBtn"),
  sessionBadge: document.getElementById("sessionBadge"),
  apkDownloadBtn: document.getElementById("apkDownloadBtn"),
  ctaWrap: document.querySelector(".cta-wrap"),
  homeStatusBadge: document.getElementById("homeStatusBadge"),
  homeMicSubtitle: document.getElementById("homeMicSubtitle"),
  startVoiceSessionBtn: document.getElementById("startVoiceSessionBtn"),
  startVoiceSessionLabel: document.getElementById("startVoiceSessionLabel"),
  homeChecklistBtn: document.getElementById("homeChecklistBtn"),
  homeAiStatus: document.getElementById("homeAiStatus"),
  homeViewAllActivityBtn: document.getElementById("homeViewAllActivityBtn"),
  homeRecentActivityList: document.getElementById("homeRecentActivityList"),
  backToHomeBtn: document.getElementById("backToHomeBtn"),
  endSessionBtn: document.getElementById("endSessionBtn"),
};

function speak(text) {
  if (!state.ttsEnabled || !("speechSynthesis" in window)) return;
  try {
    window.speechSynthesis.cancel();
    const utter = new SpeechSynthesisUtterance(text);
    utter.rate = Number(els.ttsSpeedRange?.value || 1.0);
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
    els.keyStatusPill.textContent = "API Key Active";
    els.keyStatusPill.className = "status-pill pill-ok";
    if (els.keyLabelText) els.keyLabelText.textContent = "Change OpenAI API Key (Active)";
    if (els.homeAiStatus) {
      els.homeAiStatus.textContent = "Configured";
      els.homeAiStatus.className = "status-pill pill-ok";
    }
  } else {
    els.keyStatusPill.textContent = "Key not set";
    els.keyStatusPill.className = "status-pill pill-warn";
    if (els.keyLabelText) els.keyLabelText.textContent = "Enter OpenAI API Key (sk-...)";
    if (els.homeAiStatus) {
      els.homeAiStatus.textContent = "Check setup";
      els.homeAiStatus.className = "status-pill pill-warn";
    }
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

function renderHomeRecentActivity() {
  if (!els.homeRecentActivityList) return;
  const topThree = state.activity.slice(0, 3);
  if (topThree.length === 0) {
    els.homeRecentActivityList.innerHTML = '<li class="muted-note">No operations recorded yet.</li>';
    return;
  }
  els.homeRecentActivityList.innerHTML = topThree
    .map((item) => {
      const failed = item.outcome.toLowerCase().includes("fail") || item.outcome.toLowerCase().includes("not set");
      return `
      <li class="readiness-row">
        <span>${escapeHtml(item.command)}</span>
        <span class="status-pill ${failed ? "pill-warn" : "pill-ok"}">${failed ? "Check" : "Done"}</span>
      </li>`;
    })
    .join("");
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
    renderHomeRecentActivity();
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
  renderHomeRecentActivity();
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
  if (els.activeAppLine) els.activeAppLine.textContent = `Current application: ${state.activeApp}`;
  if (els.taskStateLine) els.taskStateLine.textContent = `Task state: COMPLETED`;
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
    const playerHtml = state.youtubePlayingId
      ? `<iframe class="sim-iframe" src="https://www.youtube.com/embed/${encodeURIComponent(state.youtubePlayingId)}?autoplay=1" allow="autoplay; encrypted-media" allowfullscreen></iframe>`
      : state.youtubeQuery
        ? `<iframe class="sim-iframe" src="https://www.youtube.com/embed?listType=search&list=${encodeURIComponent(state.youtubeQuery)}" allow="autoplay; encrypted-media" allowfullscreen></iframe>`
        : "";
    const videosHtml = state.youtubeLoading
      ? `<div class="sim-card"><strong>Loading real YouTube results...</strong><span>Fetching videos for "${escapeHtml(q)}"</span></div>`
      : state.youtubeVideos.length > 0
        ? state.youtubeVideos
            .slice(state.scrollOffset)
            .map(
              (v) => `
            <div class="sim-card sim-video-card" data-play-yt="${escapeHtml(v.videoId)}">
              <img class="sim-thumb" src="${escapeHtml(v.thumbnail)}" alt="" />
              <div>
                <strong>${escapeHtml(v.title)}</strong>
                <span>${escapeHtml(v.channel)} ${v.views ? "• " + escapeHtml(v.views) : ""}</span>
              </div>
            </div>`
            )
            .join("")
        : `<div class="sim-card"><strong>${state.youtubeQuery ? `YouTube Search: ${escapeHtml(q)}` : "Trending on YouTube"}</strong><span>${state.youtubeQuery ? "Live player embedded above. Tap a video or say 'scroll down'." : "Try 'Open YouTube and search MrBeast'."}</span></div>`;
    html = `
      <div class="sim-header"><span>YouTube (Live)</span><span>${state.youtubeQuery ? "Results" : "Home"}</span></div>
      <div class="sim-searchbar">Search YouTube: ${escapeHtml(q)}</div>
      ${playerHtml}
      ${videosHtml}
    `;
  } else if (state.activeApp === "chrome") {
    const tab = state.chromeTabs[state.activeChromeTab] || state.chromeTabs[0];
    let bodyHtml = "";
    if (state.chromeLoading) {
      bodyHtml = `<div class="sim-card"><strong>Loading live web results...</strong><span>Fetching "${escapeHtml(state.chromeQuery)}"</span></div>`;
    } else if (tab.article) {
      bodyHtml = `
        <div class="sim-article">
          ${tab.article.thumbnail ? `<img src="${escapeHtml(tab.article.thumbnail)}" alt="" />` : ""}
          <h3>${escapeHtml(tab.article.title)}</h3>
          <p>${escapeHtml(tab.article.extract)}</p>
          <a class="btn btn-sm btn-outline" href="${escapeHtml(tab.article.url)}" target="_blank" rel="noopener">Open Full Page</a>
        </div>
      `;
    } else if (tab.results && tab.results.length > 0) {
      bodyHtml = tab.results
        .slice(state.scrollOffset)
        .map(
          (r, idx) => `
          <div class="sim-card sim-link-card" data-open-wiki="${escapeHtml(r.title)}">
            <strong>${idx + 1 + state.scrollOffset}. ${escapeHtml(r.title)}</strong>
            <span>${escapeHtml(r.snippet)}</span>
          </div>`
        )
        .join("");
    } else {
      bodyHtml = `
        <div class="sim-card"><strong>Chrome Ready</strong><span>Try "Search operating systems" or "Create new tab".</span></div>
      `;
    }
    html = `
      <div class="sim-header"><span>Chrome (Live)</span><span>Tabs: ${state.chromeTabs.length}</span></div>
      <div class="sim-searchbar">${escapeHtml(tab.url)}</div>
      ${bodyHtml}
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
    fetchLiveYouTube(q);
    return {
      goal: `Search YouTube for "${q}"`,
      steps: [
        { label: "YouTube becomes active", status: "COMPLETED" },
        { label: `YouTube loads live results for "${q}"`, status: "COMPLETED" },
      ],
      reply: `Searched YouTube for ${q}.`,
    };
  }

  m = norm.match(/^(?:open|launch|go to|switch to) chrome (?:and|then) search (?:for )?(.+)$/);
  if (m) {
    const q = m[1].trim();
    setApp("chrome");
    state.chromeQuery = q;
    fetchLiveWebSearch(q);
    return {
      goal: `Search Chrome for "${q}"`,
      steps: [
        { label: "Chrome becomes active", status: "COMPLETED" },
        { label: `Chrome loads live results for "${q}"`, status: "COMPLETED" },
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
      fetchLiveYouTube(q);
      return {
        goal: `Search YouTube for "${q}"`,
        steps: [{ label: `YouTube loads live results for "${q}"`, status: "COMPLETED" }],
        reply: `Searched YouTube for ${q}.`,
      };
    }
    setApp("chrome");
    state.chromeQuery = q;
    fetchLiveWebSearch(q);
    return {
      goal: `Search Chrome for "${q}"`,
      steps: [{ label: `Chrome loads live results for "${q}"`, status: "COMPLETED" }],
      reply: `Searched Chrome for ${q}.`,
    };
  }

  // Chrome tabs
  if (["new tab", "create tab", "create new tab", "open new tab", "open a new tab"].includes(norm)) {
    setApp("chrome");
    state.chromeTabs.push({ title: "New Tab", url: "chrome://newtab", results: [], article: null });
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

function showView(viewName) {
  document.querySelectorAll(".tab-btn").forEach((b) => b.classList.remove("active"));
  document.querySelectorAll(".tab-pane").forEach((p) => p.classList.remove("active"));
  const navTab = viewName === "session" ? "home" : viewName;
  document.querySelector(`.tab-btn[data-tab="${navTab}"]`)?.classList.add("active");
  document.getElementById(`tab-${viewName}`)?.classList.add("active");
  if (els.ctaWrap) {
    els.ctaWrap.classList.toggle("hidden", viewName !== "session");
  }
}

function updateHomeSessionUI() {
  if (state.sessionActive) {
    if (els.homeStatusBadge) {
      els.homeStatusBadge.textContent = "Session Active";
      els.homeStatusBadge.className = "status-pill pill-info";
    }
    if (els.homeMicSubtitle) {
      els.homeMicSubtitle.textContent = "Voice session is active. Tap below to return to controls.";
    }
    if (els.startVoiceSessionLabel) {
      els.startVoiceSessionLabel.textContent = "Open Active Session";
    }
  } else {
    if (els.homeStatusBadge) {
      els.homeStatusBadge.textContent = "Ready to start";
      els.homeStatusBadge.className = "status-pill pill-ok";
    }
    if (els.homeMicSubtitle) {
      els.homeMicSubtitle.textContent = "Microphone remains off until you start a session.";
    }
    if (els.startVoiceSessionLabel) {
      els.startVoiceSessionLabel.textContent = "START VOICE SESSION";
    }
  }
}

document.querySelectorAll(".tab-btn").forEach((btn) => {
  btn.addEventListener("click", () => {
    showView(btn.dataset.tab);
  });
});

els.startVoiceSessionBtn?.addEventListener("click", () => {
  state.sessionActive = true;
  updateHomeSessionUI();
  showView("session");
});

els.backToHomeBtn?.addEventListener("click", () => {
  showView("home");
});

els.endSessionBtn?.addEventListener("click", () => {
  state.sessionActive = false;
  updateHomeSessionUI();
  showView("home");
});

els.homeChecklistBtn?.addEventListener("click", () => {
  showView("settings");
});

els.homeViewAllActivityBtn?.addEventListener("click", () => {
  showView("activity");
});

document.getElementById("openSettingsBtn")?.addEventListener("click", () => {
  showView("settings");
});

document.querySelectorAll(".app-tile[data-open]").forEach((tile) => {
  tile.addEventListener("click", () => {
    state.sessionActive = true;
    updateHomeSessionUI();
    showView("session");
    runCommand(`Open ${tile.dataset.open}`);
  });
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
  renderHomeRecentActivity();
});

els.toggleListeningBtn.addEventListener("click", () => {
  const pendingText = els.commandInput.value.trim();
  if (pendingText) {
    els.commandInput.value = "";
    runCommand(pendingText);
    return;
  }
  state.listening = !state.listening;
  els.sessionBadge.textContent = state.listening ? "Done Speaking (Interpret Now)" : "Start Listening";
});

els.ttsSpeedRange?.addEventListener("input", () => {
  if (els.ttsSpeedVal) els.ttsSpeedVal.textContent = `${Number(els.ttsSpeedRange.value).toFixed(1)}x`;
});

els.silenceRange?.addEventListener("input", () => {
  if (els.silenceVal) els.silenceVal.textContent = `${els.silenceRange.value} ms`;
});

els.testAiBtn?.addEventListener("click", async () => {
  if (!state.apiKey && !state.serverHasKey) {
    if (els.apiTestNote) els.apiTestNote.textContent = "OpenAI API key not set.";
    return;
  }
  if (els.apiTestNote) els.apiTestNote.textContent = "Testing AI connection...";
  const res = await fetch("/api/interpret", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ transcript: "Say Azaad AI test passed.", activeApp: "azaad", apiKey: state.apiKey }),
  }).then((r) => r.json()).catch(() => ({ ok: false, message: "Connection failed." }));
  if (els.apiTestNote) els.apiTestNote.textContent = res.ok ? `AI ready: ${res.outputText}` : res.message;
});

els.deleteHistoryBtn?.addEventListener("click", () => {
  state.activity = [];
  els.activityList.innerHTML = '<li class="activity-empty">No recent activity.</li>';
  renderHomeRecentActivity();
});

els.clearTempBtn?.addEventListener("click", () => {
  state.youtubeQuery = "";
  state.youtubeVideos = [];
  state.youtubePlayingId = null;
  state.chromeQuery = "";
  state.whatsappDraft = "";
  renderPhone();
});

document.querySelectorAll("[data-theme]").forEach((btn) => {
  btn.addEventListener("click", () => {
    document.querySelectorAll("[data-theme]").forEach((b) => b.classList.remove("active-chip"));
    btn.classList.add("active-chip");
    document.body.classList.toggle("light-theme", btn.dataset.theme === "light");
  });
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

async function fetchLiveYouTube(query) {
  state.youtubeLoading = true;
  state.youtubePlayingId = null;
  state.youtubeVideos = [];
  renderPhone();
  try {
    const res = await fetch(`/api/youtube?q=${encodeURIComponent(query)}`);
    const data = await res.json();
    if (data.ok && Array.isArray(data.videos)) {
      state.youtubeVideos = data.videos;
      if (data.videos.length > 0) {
        state.youtubePlayingId = data.videos[0].videoId;
      }
    }
  } catch {
    // Fallback to embedded search iframe if backend API is absent (e.g. static Vercel)
  } finally {
    state.youtubeLoading = false;
    renderPhone();
  }
}

async function fetchLiveWebSearch(query) {
  state.chromeLoading = true;
  const tab = state.chromeTabs[state.activeChromeTab];
  tab.title = `${query} - Search`;
  tab.url = `https://en.wikipedia.org/w/index.php?search=${encodeURIComponent(query)}`;
  tab.results = [];
  tab.article = null;
  renderPhone();
  try {
    const url = `https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=${encodeURIComponent(query)}&format=json&origin=*`;
    const data = await fetch(url).then((r) => r.json());
    const items = (data?.query?.search || []).slice(0, 6).map((item) => ({
      title: item.title,
      snippet: item.snippet.replace(/<[^>]+>/g, ""),
    }));
    tab.results = items;
  } catch {
    tab.results = [{ title: query, snippet: "Could not fetch live search results offline." }];
  } finally {
    state.chromeLoading = false;
    renderPhone();
  }
}

async function openLiveWikiArticle(title) {
  state.chromeLoading = true;
  const tab = state.chromeTabs[state.activeChromeTab];
  tab.title = title;
  tab.url = `https://en.wikipedia.org/wiki/${encodeURIComponent(title.replaceAll(" ", "_"))}`;
  renderPhone();
  try {
    const data = await fetch(
      `https://en.wikipedia.org/api/rest_v1/page/summary/${encodeURIComponent(title)}`
    ).then((r) => r.json());
    tab.article = {
      title: data.title || title,
      extract: data.extract || "Article loaded.",
      thumbnail: data.thumbnail?.source || null,
      url: data.content_urls?.desktop?.page || tab.url,
    };
  } catch {
    tab.article = { title, extract: "Unable to load article summary.", thumbnail: null, url: tab.url };
  } finally {
    state.chromeLoading = false;
    renderPhone();
  }
}

els.phoneScreen.addEventListener("click", (e) => {
  const ytCard = e.target.closest("[data-play-yt]");
  if (ytCard) {
    state.youtubePlayingId = ytCard.dataset.playYt;
    renderPhone();
    return;
  }
  const wikiCard = e.target.closest("[data-open-wiki]");
  if (wikiCard) {
    openLiveWikiArticle(wikiCard.dataset.openWiki);
  }
});

renderPhone();
updateKeyUI();
updateHomeSessionUI();
renderHomeRecentActivity();
showView("home");
