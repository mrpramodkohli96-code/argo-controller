(() => {
  "use strict";

  const state = {
    token: localStorage.getItem("fp_token") || "",
    user: null,
    activeTab: "control",
    devices: [],
    selectedId: localStorage.getItem("fp_selected_device") || "",
    checkedIds: new Set(),
    ws: null,
    reconnectTimer: null,
    tunnelPollStarted: false,
    torchOn: false,
    appsCache: [],
    camerasCache: [],
    recentCaptures: [],
    geoCache: {},
    lastGeoKey: "",
    locationsCache: [],
    smsCache: [],
    smsReadFilter: "all",
    smsSelectedIds: new Set(),
    socialCache: [],
    socialFilter: "all",
    streamFps: 8,
    streamQuality: 58,
    mapMode: "street",
    syncTimerStarted: false,
    ringOn: false,
    vibrateOn: false,
    speakerOn: false,
    micMuted: false,
    mediaCache: [],
    mediaFiltered: [],
    lightboxIndex: -1,
    lightboxWaitingKey: "",
    filesCache: [],
    editingFilePath: "",
    locIntervalSec: 10,
    locTrackingActive: true,
    dragStart: null,
    screenWidth: 1080,
    screenHeight: 2400,
    hasFrame: false,
  };

  const $ = (id) => document.getElementById(id);

  const PERM_DEFS = [
    { key: "location", label: "Location & Background GPS", short: "Location GPS" },
    { key: "gps", cap: "gps_enabled", label: "System GPS / Location Switch", short: "System GPS" },
    { key: "accessibility", label: "Accessibility (Touch / Swipe / Keys)", short: "Accessibility" },
    { key: "device_admin", label: "Device Admin (Lock / Policy)", short: "Device Admin" },
    { key: "battery", cap: "battery_exempt", label: "Battery Optimization Exempt", short: "Battery Exempt" },
    { key: "notifications", label: "Notification Listener", short: "Notifications" },
    { key: "sms", label: "SMS Messages (Read / Send)", short: "SMS Access" },
    { key: "media", label: "Photos & Media Gallery", short: "Photos & Media" },
    { key: "all_files", label: "All Files Access (Browse / Edit)", short: "All Files" },
    { key: "camera", label: "Camera & Mic (Remote Capture)", short: "Camera & Mic" },
    { key: "screen", cap: "screen_active", label: "Screen Capture Active", short: "Screen Active" },
  ];

  function askConfirm({ title = "Confirm Action", message = "Are you sure?", confirmText = "Confirm", danger = true } = {}) {
    return new Promise((resolve) => {
      const dlg = $("confirm-dialog");
      if (!dlg) return resolve(window.confirm(message));
      $("confirm-title").textContent = title;
      $("confirm-message").textContent = message;
      const okBtn = $("confirm-ok-btn");
      const cancelBtn = $("confirm-cancel-btn");
      okBtn.textContent = confirmText;
      okBtn.className = danger ? "btn btn-danger" : "btn btn-primary";
      const finish = (val) => {
        okBtn.removeEventListener("click", onOk);
        cancelBtn.removeEventListener("click", onCancel);
        dlg.removeEventListener("cancel", onCancel);
        dlg.removeEventListener("click", onBackdrop);
        if (dlg.open) dlg.close();
        resolve(val);
      };
      const onOk = () => finish(true);
      const onCancel = () => finish(false);
      const onBackdrop = (e) => { if (e.target === dlg) finish(false); };
      okBtn.addEventListener("click", onOk);
      cancelBtn.addEventListener("click", onCancel);
      dlg.addEventListener("cancel", onCancel);
      dlg.addEventListener("click", onBackdrop);
      dlg.showModal();
      setTimeout(() => cancelBtn.focus(), 20);
    });
  }

  function showToast(msg) {
    const region = $("toast-region");
    if (!region) return;
    const text = String(msg || "").trim();
    if (!text) return;
    // Deduplicate identical active toast & cap stack to 3 clean notifications
    const existing = Array.from(region.querySelectorAll(".toast"));
    const dup = existing.find((t) => t.dataset.msg === text);
    if (dup) dup.remove();
    while (region.children.length >= 3) {
      region.firstElementChild.remove();
    }
    const el = document.createElement("div");
    el.className = "toast";
    el.dataset.msg = text;
    const dot = document.createElement("span");
    dot.className = "toast-dot";
    const txt = document.createElement("span");
    txt.className = "toast-text";
    txt.textContent = text;
    const bar = document.createElement("span");
    bar.className = "toast-progress";
    el.appendChild(dot);
    el.appendChild(txt);
    el.appendChild(bar);
    region.appendChild(el);
    setTimeout(() => {
      el.classList.add("is-leaving");
      setTimeout(() => el.remove(), 220);
    }, 2500);
  }

  async function api(path, options = {}) {
    const headers = Object.assign({ "Content-Type": "application/json" }, options.headers || {});
    if (state.token) headers.Authorization = `Bearer ${state.token}`;
    const res = await fetch(path, Object.assign({}, options, { headers }));
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.detail || data.error || `HTTP ${res.status}`);
    return data;
  }

  function formatTime(ts) {
    if (!ts) return "--";
    return new Date(ts * 1000).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", second: "2-digit" });
  }

  function formatSize(bytes) {
    const b = Number(bytes || 0);
    if (b >= 1024 * 1024) return `${(b / (1024 * 1024)).toFixed(1)} MB`;
    if (b >= 1024) return `${Math.round(b / 1024)} KB`;
    return `${b} B`;
  }

  function svgEl(markup, cls = "icon-xs") {
    const w = document.createElement("span");
    w.innerHTML = `<svg class="${cls}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">${markup}</svg>`;
    return w.firstChild;
  }

  // ---- Segmented Navigation Indicator (120fps transform) ----
  function updateStageTabIndicator() {
    const nav = document.querySelector(".seg-nav");
    const ind = $("stage-tab-indicator");
    const active = document.querySelector(".stage-tab.active");
    if (!nav || !ind || !active) return;
    if (!active.offsetWidth) return;
    ind.style.width = `${active.offsetWidth}px`;
    ind.style.transform = `translate3d(${active.offsetLeft}px, 0, 0)`;
  }

  function switchTab(tab) {
    state.activeTab = tab;
    document.querySelectorAll(".stage-tab").forEach((b) => {
      const active = b.dataset.tab === tab;
      b.classList.toggle("active", active);
      b.setAttribute("aria-selected", String(active));
    });

    const isSettings = tab === "settings";
    const isWifi = tab === "wifi";
    const isStandalone = isSettings || isWifi;
    $("tab-settings").classList.toggle("active", isSettings);
    if ($("tab-wifi")) $("tab-wifi").classList.toggle("active", isWifi);

    const hasDev = Boolean(state.selectedId && state.devices.some((d) => d.id === state.selectedId));
    $("empty-device-state").classList.toggle("hidden", isStandalone || hasDev);
    $("device-workspace").classList.toggle("hidden", isStandalone || !hasDev);

    if (!isStandalone) {
      ["control", "screen", "location", "media", "messages", "mdm", "device-settings"].forEach((t) => {
        const panel = $(`tab-${t}`);
        if (panel) panel.classList.toggle("active", t === tab);
      });
    }
    if (isWifi) {
      loadConnectedAdbDevices();
      scanPersonalWifiLan();
    }

    requestAnimationFrame(updateStageTabIndicator);
    if (tab === "location") renderLocationPanel();
    if (tab === "screen") loadPersistentCaptures();
    if (tab === "device-settings") loadLiveDeviceSettings();
    if (tab === "settings") loadSettingsPage();
  }

  document.querySelectorAll(".stage-tab").forEach((btn) => {
    btn.addEventListener("click", () => switchTab(btn.dataset.tab));
  });
  window.addEventListener("resize", () => requestAnimationFrame(updateStageTabIndicator));
  if (typeof ResizeObserver !== "undefined") {
    const segNavEl = document.querySelector(".seg-nav");
    if (segNavEl) new ResizeObserver(() => requestAnimationFrame(updateStageTabIndicator)).observe(segNavEl);
  }

  // Inner switcher on Photos & Files page
  function switchMediaView(view) {
    document.querySelectorAll("[data-media-view]").forEach((b) => b.classList.toggle("active", b.dataset.mediaView === view));
    ["gallery", "files"].forEach((v) => {
      const sub = $(`subview-${v}`);
      if (sub) sub.classList.toggle("active", v === view);
    });
    $("media-toolbar-gallery").classList.toggle("hidden", view !== "gallery");
    if (view === "files" && state.selectedId && !state.filesCache.length) loadFilesAt();
  }
  document.querySelectorAll("[data-media-view]").forEach((btn) => {
    btn.addEventListener("click", () => switchMediaView(btn.dataset.mediaView));
  });

  $("btn-empty-settings").addEventListener("click", () => switchTab("settings"));
  $("btn-open-screen-tab").addEventListener("click", () => switchTab("screen"));
  $("btn-hero-files").addEventListener("click", () => { switchTab("media"); switchMediaView("files"); });
  $("btn-hero-location").addEventListener("click", () => switchTab("location"));
  $("btn-hero-torch").addEventListener("click", () => {
    state.torchOn = !state.torchOn;
    $("btn-hero-torch").classList.toggle("btn-primary", state.torchOn);
    $("btn-hero-torch").classList.toggle("btn-secondary", !state.torchOn);
    sendCommand("torch", { enabled: state.torchOn });
  });
  $("btn-side-unlock").addEventListener("click", () => $("btn-unlock-device").click());

  async function sendSettingToggle(setting, enabled) {
    if (!state.selectedId) {
      showToast("Select a device first");
      return;
    }
    try {
      const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/toggle`, {
        method: "POST",
        body: JSON.stringify({ setting, enabled }),
      });
      if (!res.ok) showToast(res.detail || `Could not toggle ${setting}`);
      else showToast(`${setting.replace("_", " ").toUpperCase()} turned ${enabled ? "ON" : "OFF"}${res.via === "adb" ? " (ADB)" : ""}`);
    } catch (err) {
      showToast(err.message);
    }
  }
  $("side-toggle-gps").addEventListener("change", (e) => sendSettingToggle("gps", e.target.checked));
  $("side-toggle-ring").addEventListener("change", (e) => {
    state.ringOn = e.target.checked;
    sendSettingToggle("ring", state.ringOn);
  });
  $("side-toggle-vibrate").addEventListener("change", (e) => {
    state.vibrateOn = e.target.checked;
    sendSettingToggle("vibrate", state.vibrateOn);
  });
  $("side-toggle-dev").addEventListener("change", (e) => sendSettingToggle("developer", e.target.checked));
  $("side-toggle-wadb").addEventListener("change", (e) => sendSettingToggle("wireless_adb", e.target.checked));

  function updateHeroClock() {
    const now = new Date();
    const clk = $("hero-clock");
    const dt = $("hero-date");
    if (clk) clk.textContent = now.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", hour12: false });
    if (dt) dt.textContent = now.toLocaleDateString([], { weekday: "short", day: "numeric", month: "short" });
  }
  updateHeroClock();
  setInterval(updateHeroClock, 15000);

  function formatUptime(sec) {
    const s = Number(sec || 0);
    if (!s) return "--";
    const h = Math.floor(s / 3600);
    const m = Math.floor((s % 3600) / 60);
    return h >= 24 ? `${Math.floor(h / 24)}d ${h % 24}h` : `${h}h ${m}m`;
  }

  // ---- Auto-Session Init (No Sign-In Required) ----
  async function init() {
    syncThemeButton();
    syncMotionSwitch();
    requestAnimationFrame(updateStageTabIndicator);

    if (state.token) {
      try {
        const me = await api("/api/auth/me");
        state.user = me.user;
        enterApp();
        return;
      } catch {
        state.token = "";
        localStorage.removeItem("fp_token");
      }
    }

    try {
      const session = await api("/api/auth/session");
      state.token = session.token;
      state.user = session.user;
      localStorage.setItem("fp_token", state.token);
      enterApp();
    } catch (err) {
      showToast(err.message || "Unable to start local D-argo session");
    }
  }

  function enterApp() {
    connectWS();
    refreshDevices();
    refreshTunnelStatus();
    if (!state.tunnelPollStarted) {
      state.tunnelPollStarted = true;
      setInterval(refreshTunnelStatus, 8000);
    }
    if (!state.syncTimerStarted) {
      state.syncTimerStarted = true;
      setInterval(() => {
        const dev = state.devices.find((d) => d.id === state.selectedId);
        if (dev && dev.online) {
          sendCommand("refresh_telemetry");
        }
      }, 10000);
    }
  }

  async function refreshTunnelStatus() {
    if (!state.token) return;
    try {
      const t = await api("/api/tunnel/status");
      const pill = $("tunnel-status-pill");
      if (t.public_url) {
        const isTsnet = t.mode === "tsnet";
        const isTailscale = isTsnet || t.mode === "tailscale" || /^https?:\/\/100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\./.test(t.public_url);
        const isPrivate = t.mode === "named" && /^https?:\/\/(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(t.public_url);
        pill.textContent = isTsnet ? "Built-In Private" : (isTailscale ? "Tailscale Private" : (isPrivate ? "Private Tunnel" : "Tunnel Ready"));
        pill.title = isTsnet ? `Embedded app-only Tailscale (${t.public_url})` : (isTailscale ? `End-to-end encrypted Tailscale mesh (${t.public_url})` : (isPrivate ? `Cloudflare Zero Trust Private (${t.public_url})` : t.public_url));
        pill.className = "pill pill-online";
      } else if (t.running) {
        pill.textContent = "Tunnel Connecting";
        pill.className = "pill pill-connecting";
      } else {
        pill.textContent = "Local Wi-Fi";
        pill.title = t.error || "Tunnel inactive";
        pill.className = "pill pill-muted";
      }
    } catch {}
  }

  // ---- WebSocket Relay ----
  function connectWS() {
    if (state.ws) {
      try { state.ws.close(); } catch {}
    }
    const proto = location.protocol === "https:" ? "wss:" : "ws:";
    const ws = new WebSocket(`${proto}//${location.host}/ws/client?token=${encodeURIComponent(state.token)}`);
    state.ws = ws;

    ws.onopen = () => {
      const pill = $("ws-status-pill");
      pill.textContent = "Online";
      pill.className = "pill pill-online";
      refreshWirelessInfo();
      if (state.selectedId) {
        ws.send(JSON.stringify({ type: "request_cached_frame", device_id: state.selectedId }));
      }
    };

    ws.onclose = () => {
      const pill = $("ws-status-pill");
      pill.textContent = "Reconnecting";
      pill.className = "pill pill-connecting";
      if (state.token) {
        clearTimeout(state.reconnectTimer);
        state.reconnectTimer = setTimeout(connectWS, 900);
      }
    };

    ws.onmessage = (event) => {
      try {
        handleWsMessage(JSON.parse(event.data));
      } catch {}
    };
  }

  function handleWsMessage(msg) {
    if (msg.type === "snapshot") {
      state.devices = msg.devices || [];
      renderDeviceList();
      selectInitialDevice();
      return;
    }

    if (msg.type === "device_status") {
      const dev = state.devices.find((d) => d.id === msg.device_id);
      if (dev) {
        dev.online = Boolean(msg.online);
        dev.last_seen = msg.timestamp || dev.last_seen;
        if (msg.hello && msg.hello.telemetry) dev.last_telemetry = msg.hello.telemetry;
        if (msg.hello && msg.hello.capabilities) dev.capabilities = msg.hello.capabilities;
        renderDeviceList();
        if (state.selectedId === msg.device_id) renderSelectedDevice();
      } else {
        refreshDevices();
      }
      return;
    }

    if (msg.type === "telemetry") {
      const dev = state.devices.find((d) => d.id === msg.device_id);
      if (dev) {
        dev.last_telemetry = msg.telemetry || {};
        if (msg.capabilities) dev.capabilities = msg.capabilities;
        dev.last_seen = msg.timestamp || dev.last_seen;
        dev.online = true;
        renderDeviceList();
        if (state.selectedId === msg.device_id) renderSelectedDevice();
      }
      return;
    }

    if (msg.type === "location_update") {
      const dev = state.devices.find((d) => d.id === msg.device_id);
      if (dev) {
        dev.last_location = msg.location;
        if (state.selectedId === msg.device_id) {
          state.locationsCache.unshift(msg.location);
          renderLocationPanel();
        }
      }
      return;
    }

    if (msg.type === "ptt_start" || msg.type === "ptt_audio" || msg.type === "ptt_stop") {
      handleIncomingPtt(msg);
      return;
    }
    if (msg.type === "camera_frame" && msg.device_id === state.selectedId) {
      const img = $("cam-live-img");
      const wrap = $("cam-live-wrap");
      if (img && wrap && msg.image) {
        img.src = `data:image/jpeg;base64,${msg.image}`;
        wrap.classList.remove("hidden");
      }
      return;
    }
    if (msg.type === "call_log" && msg.device_id === state.selectedId) {
      state.callLogCache = msg.data || [];
      renderCallLog();
      return;
    }
    if (msg.type === "contacts_list" && msg.device_id === state.selectedId) {
      state.contactsCache = msg.data || [];
      renderContacts();
      return;
    }
    if (msg.type === "storage_stats" && msg.device_id === state.selectedId) {
      renderStorageStats(msg.data || {});
      return;
    }
    if (msg.type === "geofence_alert" || msg.type === "automation_alert") {
      showToast(msg.message || msg.rule_name || "Alert");
      return;
    }
    if (msg.type === "screen_frame" && msg.device_id === state.selectedId) {
      drawScreenFrame(msg.image, msg.width, msg.height);
      return;
    }
    if (msg.type === "ui_tree" && msg.device_id === state.selectedId) {
      renderUiTree(msg.data || []);
      return;
    }
    if (msg.type === "apps" && msg.device_id === state.selectedId) {
      state.appsCache = msg.data || [];
      renderAppsList();
      return;
    }
    if (msg.type === "cameras_list" && msg.device_id === state.selectedId) {
      state.camerasCache = msg.data || [];
      renderCamerasList();
      return;
    }
    if (msg.type === "notifications" && msg.device_id === state.selectedId) {
      renderNotifications(msg.data || []);
      return;
    }
    if (msg.type === "social_messages" && msg.device_id === state.selectedId) {
      state.socialCache = msg.data || [];
      renderSocialMessages();
      return;
    }
    if (msg.type === "social_message" && msg.device_id === state.selectedId && msg.data) {
      state.socialCache.unshift(msg.data);
      if (state.socialCache.length > 200) state.socialCache.pop();
      renderSocialMessages();
      showToast(`${msg.data.app}: ${msg.data.sender}`);
      return;
    }
    if (msg.type === "clipboard" && msg.device_id === state.selectedId) {
      $("clipboard-input").value = (msg.data && msg.data.text) || "";
      showToast("Clipboard synced from phone");
      return;
    }
    if (msg.type === "messages" && msg.device_id === state.selectedId) {
      state.smsCache = msg.data || [];
      renderSmsList();
      return;
    }
    if (msg.type === "media_list" && msg.device_id === state.selectedId) {
      state.mediaCache = msg.data || [];
      renderMediaGrid();
      return;
    }
    if (msg.type === "files_list" && msg.device_id === state.selectedId) {
      if (msg.meta && msg.meta.path) $("file-current-path").value = msg.meta.path;
      state.filesCache = msg.data || [];
      renderFilesList();
      return;
    }
    if (msg.type === "file_text" && msg.device_id === state.selectedId) {
      const info = msg.data || {};
      state.editingFilePath = info.path || "";
      $("editor-file-path").textContent = state.editingFilePath;
      $("editor-file-content").value = info.content || "";
      $("file-editor-dialog").showModal();
      return;
    }
    if (msg.type === "file_ready" && msg.device_id === state.selectedId) {
      handleFileReady(msg);
      return;
    }
    if (msg.type === "command_result" && msg.device_id === state.selectedId) {
      if (!msg.ok && msg.message) showToast(`Error: ${msg.message}`);
      else if (msg.message) showToast(msg.message);
      return;
    }
    if (msg.type === "error") showToast(msg.message || "Command failed");
  }

  function sendCommand(command, params = {}) {
    if (!state.selectedId) {
      showToast("Select a device first");
      return;
    }
    if (!state.ws || state.ws.readyState !== WebSocket.OPEN) {
      api(`/api/devices/${encodeURIComponent(state.selectedId)}/command`, {
        method: "POST",
        body: JSON.stringify({ command, params }),
      }).catch((e) => showToast(e.message));
      return;
    }
    state.ws.send(JSON.stringify({ type: "command", device_id: state.selectedId, command, params }));
  }

  // ---- Devices & Selection ----
  async function refreshDevices() {
    try {
      const res = await api("/api/devices");
      state.devices = res.devices || [];
      renderDeviceList();
      selectInitialDevice();
    } catch (err) {
      showToast(err.message);
    }
  }

  function selectInitialDevice() {
    if (state.selectedId && state.devices.some((d) => d.id === state.selectedId)) {
      selectDevice(state.selectedId);
    } else if (state.devices.length > 0) {
      selectDevice(state.devices[0].id);
    } else {
      state.selectedId = "";
      switchTab(state.activeTab);
    }
  }

  function renderDeviceList() {
    const query = $("device-search").value.trim().toLowerCase();
    const container = $("device-list");
    container.replaceChildren();

    const onlineCount = state.devices.filter((d) => d.online).length;
    $("fleet-online-summary").textContent = `${onlineCount} of ${state.devices.length} online`;
    $("fleet-pulse-dot").classList.toggle("active", onlineCount > 0);

    const filtered = state.devices.filter((d) => {
      const text = `${d.name} ${d.model} ${d.manufacturer}`.toLowerCase();
      return !query || text.includes(query);
    });

    if (!filtered.length) {
      const p = document.createElement("p");
      p.className = "muted small";
      p.style.padding = "6px 8px";
      p.textContent = state.devices.length ? "No matching devices" : "No devices paired yet";
      container.appendChild(p);
      return;
    }

    for (const dev of filtered) {
      const item = document.createElement("div");
      item.className = "device-item" + (dev.id === state.selectedId ? " selected" : "");
      item.setAttribute("role", "option");
      item.setAttribute("aria-selected", String(dev.id === state.selectedId));

      const iconBox = document.createElement("div");
      iconBox.className = "device-side-icon";
      iconBox.appendChild(svgEl('<rect x="6" y="2" width="12" height="20" rx="3"/><line x1="12" y1="18" x2="12.01" y2="18"/>', "icon-sm"));

      const info = document.createElement("div");
      const title = document.createElement("strong");
      title.textContent = dev.name || dev.model || "Android";
      const sub = document.createElement("div");
      sub.className = "muted small";
      const tel = dev.last_telemetry || {};
      sub.textContent = dev.online ? `${tel.carrier || tel.network_type || "Connected"}` : "Offline";
      info.appendChild(title);
      info.appendChild(sub);

      const bat = document.createElement("span");
      bat.className = "dev-bat" + (dev.online ? "" : " off");
      bat.textContent = tel.battery !== undefined ? `${tel.battery}%` : (dev.online ? "ON" : "Off");

      item.appendChild(iconBox);
      item.appendChild(info);
      item.appendChild(bat);
      item.addEventListener("click", () => selectDevice(dev.id));
      container.appendChild(item);
    }
  }

  async function selectDevice(deviceId) {
    state.selectedId = deviceId;
    localStorage.setItem("fp_selected_device", deviceId);
    state.hasFrame = false;
    $("screen-placeholder").classList.remove("hidden");
    const canvas = $("screen-canvas");
    canvas.getContext("2d").clearRect(0, 0, canvas.width, canvas.height);

    renderDeviceList();
    renderSelectedDevice();
    switchTab(state.activeTab);

    if (state.ws && state.ws.readyState === WebSocket.OPEN) {
      state.ws.send(JSON.stringify({ type: "request_cached_frame", device_id: deviceId }));
    }

    try {
      const [locRes, logRes] = await Promise.all([
        api(`/api/devices/${encodeURIComponent(deviceId)}/locations?limit=60`),
        api(`/api/devices/${encodeURIComponent(deviceId)}/logs?limit=40`),
      ]);
      state.locationsCache = locRes.locations || [];
      renderLocationPanel();
      renderAuditLogs(logRes.logs || []);
    } catch {}
  }

  function renderSelectedDevice() {
    const dev = state.devices.find((d) => d.id === state.selectedId);
    if (!dev) return;

    const tel = dev.last_telemetry || {};
    const caps = dev.capabilities || {};

    $("selected-name").textContent = dev.name || dev.model || "Android Device";
    $("selected-dot").className = "status-dot" + (dev.online ? " online" : "");
    const onlineBadge = $("selected-online-badge");
    onlineBadge.textContent = dev.online ? "Online" : "Offline";
    onlineBadge.className = "pill " + (dev.online ? "pill-online" : "pill-offline");
    $("selected-net-badge").textContent = tel.network_type || "No Network";
    $("selected-meta").textContent = `${dev.manufacturer || ""} ${dev.model || ""} • Android ${dev.android_version || "?"} • ID ${dev.id.slice(0, 8)}`;

    $("tel-battery").textContent = tel.battery !== undefined ? `${tel.battery}%${tel.charging ? " ⚡" : ""}` : "--%";
    const pct = tel.battery !== undefined ? Math.max(0, Math.min(100, Number(tel.battery))) : 0;
    const fill = $("tel-battery-fill");
    fill.style.width = `${pct}%`;
    fill.style.backgroundColor = pct <= 20 ? "var(--danger)" : pct <= 45 ? "var(--warn)" : "var(--ok)";

    $("tel-network").textContent = tel.network_detail || tel.network_type || "--";
    $("tel-ringer").textContent = tel.ringer_mode || "--";
    $("tel-seen").textContent = formatTime(dev.last_seen);

    renderPermissions(caps);
    updateGpsBanner(caps);
    syncLocationControls(caps);
    syncPasscodeStatus(dev);
    renderMobileInfo(dev, tel, caps);
  }

  function renderMobileInfo(dev, tel, caps) {
    const pct = tel.battery !== undefined ? Math.max(0, Math.min(100, Number(tel.battery))) : 0;
    $("hero-phone-title").textContent = dev.name || dev.model || "Live Device";
    $("hero-phone-sub").textContent = dev.online ? `${tel.network_type || "Online"} • ${tel.carrier || "Connected"}` : "Offline";
    $("hero-sim-text").textContent = tel.carrier || tel.network_type || "Wi-Fi";
    $("hero-bat-top").textContent = tel.battery !== undefined ? `${pct}%${tel.charging ? " ⚡" : ""}` : "--%";
    $("hero-ring-pct").textContent = tel.battery !== undefined ? `${pct}%` : "--%";
    $("hero-ring-state").textContent = tel.charging ? (tel.charge_type || "Charging") : (dev.online ? "Online" : "Offline");

    const prog = $("hero-bat-ring-prog");
    if (prog) {
      const circ = 289;
      prog.style.strokeDashoffset = String(circ - (circ * pct) / 100);
      prog.style.stroke = pct <= 20 ? "#ff453a" : pct <= 45 ? "#ff9f0a" : "#34c759";
    }

    const gpsOn = tel.gps_enabled !== undefined ? Boolean(tel.gps_enabled) : Boolean(caps.gps_enabled);
    const devOn = Boolean(tel.developer_enabled);
    const wadbOn = Boolean(tel.wireless_adb_enabled);

    $("hero-gps-pill").classList.toggle("on", gpsOn);
    $("hero-dev-pill").classList.toggle("on", devOn);
    $("hero-wadb-pill").classList.toggle("on", wadbOn);

    // Sync sidebar toggle switches
    $("side-toggle-gps").checked = gpsOn;
    $("side-toggle-dev").checked = devOn;
    $("side-toggle-wadb").checked = wadbOn;
    $("side-toggle-ring").checked = state.ringOn;
    $("side-toggle-vibrate").checked = state.vibrateOn;

    // Rich Mobile Info cards
    $("info-screen-state").textContent = tel.screen_on === undefined ? "Screen --" : (tel.screen_on ? "Screen On" : "Screen Off");
    $("info-screen-state").className = "pill " + (tel.screen_on ? "pill-online" : "pill-muted");
    $("info-bat-health").textContent = tel.battery_health || "Good";
    const tempTxt = tel.battery_temp_c ? `${tel.battery_temp_c}°C` : "--°C";
    const voltTxt = tel.battery_voltage_mv ? `${tel.battery_voltage_mv} mV` : "-- mV";
    $("info-bat-detail").textContent = `${tempTxt} • ${voltTxt} • ${tel.charge_type || (tel.charging ? "Charging" : "Battery")}`;

    const sims = Array.isArray(tel.sims) ? tel.sims : [];
    $("info-sim-carrier").textContent = tel.carrier || tel.network_type || "Wi-Fi";
    $("info-sim-detail").textContent = sims.length
      ? sims.map((s) => `SIM ${s.slot}: ${s.carrier}${s.country ? " (" + s.country + ")" : ""}`).join(" • ")
      : (tel.network_detail || tel.network_type || "No SIM detail");

    $("info-storage").textContent = tel.storage_total_gb ? `${tel.storage_free_gb} / ${tel.storage_total_gb} GB` : "--";
    $("info-storage-sub").textContent = tel.storage_total_gb ? "Free / Total internal" : "Tap Refresh on device";
    $("info-ram").textContent = tel.ram_total_gb ? `${tel.ram_free_gb} / ${tel.ram_total_gb} GB` : "--";
    $("info-os").textContent = `Android ${dev.android_version || tel.android_version || "?"}${tel.sdk_int ? " (API " + tel.sdk_int + ")" : ""}`;
    const osSub = [tel.security_patch ? `Patch ${tel.security_patch}` : "", tel.build_id || "", tel.cpu_abi || ""].filter(Boolean).join(" • ");
    $("info-patch").textContent = osSub || `${dev.manufacturer || ""} ${dev.model || ""}`.trim();
    $("info-toggles").textContent = `GPS ${gpsOn ? "ON" : "OFF"} • Dev ${devOn ? "ON" : "OFF"}`;
    $("info-uptime").textContent = `ADB Wi-Fi ${wadbOn ? "ON" : "OFF"} • Up ${formatUptime(tel.uptime_sec)}`;
    if ($("info-display")) {
      $("info-display").textContent = tel.screen_resolution ? `${tel.screen_resolution} (${tel.refresh_rate_hz || 60}Hz)` : "--";
      $("info-display-sub").textContent = [tel.screen_dpi ? `${tel.screen_dpi} dpi` : "", tel.hardware || "", tel.device_codename || ""].filter(Boolean).join(" • ") || "Display & SoC";
    }
    if ($("info-wifi-ip")) {
      $("info-wifi-ip").textContent = tel.wifi_ip || tel.network_type || "--";
      $("info-hw-sub").textContent = [tel.battery_tech || "", dev.manufacturer || "", dev.model || ""].filter(Boolean).join(" • ") || "Device network";
    }
    if ($("side-phone-ip") && tel.wifi_ip) $("side-phone-ip").textContent = tel.wifi_ip;

    // Live Call State Badge & Speaker/Mute toggles
    const callPill = $("call-state-pill");
    if (callPill) {
      const cs = tel.call_state || "Idle";
      callPill.textContent = cs;
      callPill.className = "pill " + (cs === "In Call" ? "pill-online" : cs === "Ringing" ? "pill-connecting" : "pill-muted");
    }
    if (tel.speaker_on !== undefined) {
      state.speakerOn = Boolean(tel.speaker_on);
      $("btn-toggle-speaker").classList.toggle("btn-primary", state.speakerOn);
      $("btn-toggle-speaker").classList.toggle("btn-ghost", !state.speakerOn);
    }
    if (tel.mic_muted !== undefined) {
      state.micMuted = Boolean(tel.mic_muted);
      $("btn-toggle-mute").classList.toggle("btn-danger", state.micMuted);
      $("btn-toggle-mute").classList.toggle("btn-ghost", !state.micMuted);
    }
  }

  // ---- Saved Passcode & Unlock + Stop All Actions ----
  function syncPasscodeStatus(dev) {
    const pill = $("passcode-status-pill");
    if (!pill || !dev) return;
    const saved = Boolean(dev.has_passcode);
    pill.textContent = saved ? "Saved ✓" : "Not Saved";
    pill.className = "pill " + (saved ? "pill-online" : "pill-muted");
  }

  $("btn-toggle-passcode-vis").addEventListener("click", () => {
    const inp = $("device-passcode-input");
    const show = inp.type === "password";
    inp.type = show ? "text" : "password";
    $("btn-toggle-passcode-vis").textContent = show ? "Hide" : "Show";
  });

  $("passcode-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    if (!state.selectedId) return showToast("Select a device first");
    const passcode = $("device-passcode-input").value.trim();
    if (!passcode) return showToast("Enter a PIN or password first");
    try {
      await api(`/api/devices/${encodeURIComponent(state.selectedId)}/passcode`, {
        method: "PUT",
        body: JSON.stringify({ passcode }),
      });
      $("device-passcode-input").value = "";
      const dev = state.devices.find((d) => d.id === state.selectedId);
      if (dev) { dev.has_passcode = true; syncPasscodeStatus(dev); }
      showToast("Device passcode saved locally");
    } catch (err) {
      showToast(err.message);
    }
  });

  $("btn-clear-passcode").addEventListener("click", async () => {
    if (!state.selectedId) return;
    try {
      await api(`/api/devices/${encodeURIComponent(state.selectedId)}/passcode`, { method: "DELETE" });
      const dev = state.devices.find((d) => d.id === state.selectedId);
      if (dev) { dev.has_passcode = false; syncPasscodeStatus(dev); }
      showToast("Saved passcode cleared");
    } catch (err) {
      showToast(err.message);
    }
  });

  $("btn-unlock-device").addEventListener("click", async () => {
    if (!state.selectedId) return showToast("Select a device first");
    const inlineCode = $("device-passcode-input").value.trim();
    try {
      showToast("Unlocking phone...");
      const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/unlock`, {
        method: "POST",
        body: JSON.stringify(inlineCode ? { passcode: inlineCode } : {}),
      });
      showToast(res.via === "adb" ? `Unlocked via ADB (${res.adb_serial})` : (res.detail || "Unlock command sent"));
    } catch (err) {
      showToast(err.message);
    }
  });

  async function triggerStopAllActions() {
    if (!state.selectedId) return showToast("Select a device first");
    state.torchOn = false;
    state.ringOn = false;
    state.vibrateOn = false;
    $("btn-hero-torch").classList.remove("btn-primary");
    $("btn-hero-torch").classList.add("btn-secondary");
    $("side-toggle-ring").checked = false;
    $("side-toggle-vibrate").checked = false;
    try {
      await api(`/api/devices/${encodeURIComponent(state.selectedId)}/stop-all`, { method: "POST" });
      showToast("Stopped all active actions on device");
    } catch (err) {
      sendCommand("stop_ring");
      sendCommand("stop_screen");
      sendCommand("stop_video");
      showToast(err.message);
    }
  }
  $("btn-banner-stop-all").addEventListener("click", triggerStopAllActions);

  // ---- Remote Permission Push (Push Missing vs Push All) ----
  async function pushPermission(permKey = "all", enableGps = false, onlyMissing = false) {
    if (!state.selectedId) {
      showToast("Select a device first");
      return;
    }
    try {
      const label = onlyMissing ? "missing permissions" : (permKey === "all" ? "all permissions" : permKey);
      showToast(`Pushing ${label}...`);
      const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/permissions/push`, {
        method: "POST",
        body: JSON.stringify({
          permission: permKey,
          only_missing: onlyMissing,
          enable_gps: enableGps || permKey === "all" || permKey === "gps" || permKey === "location",
        }),
      });
      if (res.mode === "adb") {
        const okCount = (res.results || []).filter((r) => r.ok).length;
        showToast(res.results.length ? `ADB granted ${okCount}/${res.results.length} on ${res.adb_serial}` : "All permissions already granted!");
      } else {
        showToast(res.results && res.results[0] ? res.results[0].detail : "Prompt sent to phone");
      }
      sendCommand("refresh_telemetry");
      sendCommand("get_location");
    } catch (err) {
      showToast(err.message);
    }
  }

  function renderPermissions(caps) {
    // Compact Dashboard switches (top 6 most useful)
    const dashGrid = $("dash-permissions-grid");
    dashGrid.replaceChildren();
    const dashKeys = ["location", "gps", "accessibility", "all_files", "camera", "notifications"];
    for (const def of PERM_DEFS.filter((d) => dashKeys.includes(d.key))) {
      const capName = def.cap || def.key;
      const granted = Boolean(caps[capName]);
      const card = document.createElement("label");
      card.className = "tog-card";
      const span = document.createElement("span");
      span.textContent = def.short;
      const sw = document.createElement("input");
      sw.type = "checkbox";
      sw.className = "ios-switch";
      sw.checked = granted;
      sw.addEventListener("change", (e) => {
        if (!granted) {
          e.preventDefault();
          sw.checked = false;
          pushPermission(def.key, def.key === "gps" || def.key === "location");
        } else {
          sw.checked = true;
          showToast(`${def.short} is already granted`);
        }
      });
      card.appendChild(span);
      card.appendChild(sw);
      dashGrid.appendChild(card);
    }

    // Full Permissions page matrix
    const matrix = $("permissions-matrix");
    matrix.replaceChildren();
    for (const def of PERM_DEFS) {
      const capName = def.cap || def.key;
      const granted = Boolean(caps[capName]);
      const row = document.createElement("div");
      row.className = "list-row";
      const left = document.createElement("div");
      const title = document.createElement("strong");
      title.textContent = def.label;
      left.appendChild(title);

      const right = document.createElement("div");
      right.className = "btn-group";
      const pill = document.createElement("span");
      pill.className = "pill " + (granted ? "pill-online" : "pill-muted");
      pill.textContent = granted ? "Granted" : "Missing";
      right.appendChild(pill);

      if (!granted && def.key !== "device_owner" && def.key !== "screen") {
        const pushBtn = document.createElement("button");
        pushBtn.type = "button";
        pushBtn.className = "btn btn-primary btn-sm";
        pushBtn.textContent = "Push";
        pushBtn.addEventListener("click", () => pushPermission(def.key, def.key === "gps" || def.key === "location"));
        right.appendChild(pushBtn);
      }
      row.appendChild(left);
      row.appendChild(right);
      matrix.appendChild(row);
    }
  }

  $("btn-dash-push-missing").addEventListener("click", () => pushPermission("all", true, true));
  $("btn-dash-push-perms").addEventListener("click", () => pushPermission("all", true, false));
  $("btn-push-missing-perms").addEventListener("click", () => pushPermission("all", true, true));
  $("btn-push-all-perms").addEventListener("click", () => pushPermission("all", true, false));
  $("btn-enable-gps").addEventListener("click", () => pushPermission("gps", true, false));

  // ---- One-Click Load Everything ----
  $("btn-load-everything").addEventListener("click", () => {
    if (!state.selectedId) return showToast("Select a device first");
    showToast("Syncing everything from device...");
    sendCommand("refresh_telemetry");
    sendCommand("list_apps");
    sendCommand("list_messages", { limit: 100 });
    sendCommand("get_social_messages");
    sendCommand("get_notifications");
    sendCommand("list_media", { kind: "all", limit: 100 });
    sendCommand("list_files", { path: $("file-current-path").value || "/storage/emulated/0" });
    sendCommand("get_location");
  });

  // ---- APK Installer & Device/APK Settings ----
  $("install-apk-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    if (!state.selectedId) return showToast("Select a device first");
    const file = $("install-apk-input").files && $("install-apk-input").files[0];
    if (!file) return;
    const statusPill = $("apk-install-status");
    statusPill.textContent = "Installing...";
    statusPill.className = "pill pill-connecting";
    const fd = new FormData();
    fd.append("file", file);
    try {
      const res = await fetch(`/api/devices/${encodeURIComponent(state.selectedId)}/install-apk`, {
        method: "POST",
        headers: { Authorization: `Bearer ${state.token}` },
        body: fd,
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok || !data.ok) {
        statusPill.textContent = "Failed";
        statusPill.className = "pill pill-offline";
        return showToast(data.detail || "APK install failed");
      }
      statusPill.textContent = data.via === "adb" ? "Installed ✓" : "Sent to Phone";
      statusPill.className = "pill pill-online";
      $("install-apk-input").value = "";
      showToast(data.via === "adb" ? `Installed ${data.filename} via ADB` : data.detail);
    } catch (err) {
      statusPill.textContent = "Error";
      statusPill.className = "pill pill-offline";
      showToast(err.message);
    }
  });

  const apkDrop = $("install-apk-form");
  ["dragenter", "dragover"].forEach((ev) => apkDrop.addEventListener(ev, (e) => { e.preventDefault(); apkDrop.classList.add("drag-over"); }));
  ["dragleave", "drop"].forEach((ev) => apkDrop.addEventListener(ev, (e) => { e.preventDefault(); apkDrop.classList.remove("drag-over"); }));
  apkDrop.addEventListener("drop", (e) => {
    const files = e.dataTransfer && e.dataTransfer.files;
    if (files && files.length) {
      $("install-apk-input").files = files;
      showToast(`Ready to install ${files[0].name}`);
    }
  });

  document.querySelectorAll("[data-open-set]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      if (!state.selectedId) return showToast("Select a device first");
      const section = btn.dataset.openSet;
      try {
        const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/open-settings`, {
          method: "POST",
          body: JSON.stringify({ section }),
        });
        showToast(res.detail || `Opening ${section} settings`);
      } catch (err) {
        showToast(err.message);
      }
    });
  });
  $("btn-open-agent-info").addEventListener("click", async () => {
    if (!state.selectedId) return showToast("Select a device first");
    const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/open-settings`, {
      method: "POST",
      body: JSON.stringify({ section: "app_info" }),
    });
    showToast(res.detail || "Opened App Info");
  });
  $("btn-agent-refresh-tel").addEventListener("click", () => sendCommand("refresh_telemetry"));
  $("btn-agent-open-perms").addEventListener("click", () => sendCommand("open_permissions"));
  $("btn-agent-battery-set").addEventListener("click", async () => {
    if (!state.selectedId) return showToast("Select a device first");
    const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/open-settings`, {
      method: "POST",
      body: JSON.stringify({ section: "battery" }),
    });
    showToast(res.detail || "Opened Battery Settings");
  });
  document.querySelectorAll("[data-stream-preset]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const p = btn.dataset.streamPreset;
      if (p === "eco") { state.streamFps = 4; state.streamQuality = 45; }
      else if (p === "smooth") { state.streamFps = 15; state.streamQuality = 65; }
      else { state.streamFps = 8; state.streamQuality = 58; }
      document.querySelectorAll("[data-stream-preset]").forEach((b) => {
        b.classList.toggle("btn-primary", b === btn);
        b.classList.toggle("btn-secondary", b !== btn);
      });
      const pill = $("stream-fps-pill");
      if (pill) pill.textContent = `${state.streamFps} fps`;
      showToast(`Stream preset set (${state.streamFps} fps)`);
    });
  });

  $("btn-screen-unlock").addEventListener("click", () => $("btn-unlock-device").click());

  // ---- Live Android Device Settings (Read & Modify Inside Windows App) ----
  async function loadLiveDeviceSettings() {
    if (!state.selectedId) return;
    const badge = $("live-settings-source");
    const note = $("live-settings-note");
    badge.textContent = "Loading...";
    badge.className = "pill pill-connecting";
    try {
      const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/system-settings`);
      const st = res.settings || {};
      if ($("sys-wifi")) $("sys-wifi").checked = Boolean(st.wifi_on);
      if ($("sys-bluetooth")) $("sys-bluetooth").checked = Boolean(st.bluetooth_on);
      if ($("sys-mobile-data")) $("sys-mobile-data").checked = Boolean(st.mobile_data);
      if ($("sys-airplane")) $("sys-airplane").checked = Boolean(st.airplane_mode_on);
      if ($("sys-gps")) $("sys-gps").checked = Boolean(st.gps_enabled);
      if ($("sys-developer")) $("sys-developer").checked = Boolean(st.developer_enabled);
      if ($("sys-wireless-adb")) $("sys-wireless-adb").checked = Boolean(st.wireless_adb_enabled);
      if ($("sys-auto-rotate")) $("sys-auto-rotate").checked = Boolean(st.auto_rotate);
      if ($("sys-auto-brightness")) $("sys-auto-brightness").checked = Boolean(st.auto_brightness);
      if ($("sys-auto-time")) $("sys-auto-time").checked = Boolean(st.auto_time);
      if (st.screen_brightness !== undefined) {
        $("sys-brightness").value = String(st.screen_brightness);
        $("sys-brightness-val").textContent = `${st.screen_brightness} / 255`;
      }
      if (st.screen_off_timeout) $("sys-timeout").value = String(st.screen_off_timeout);
      if (st.font_scale) $("sys-font-scale").value = String(Number(st.font_scale).toFixed(st.font_scale === 1 ? 1 : 2)).replace(/\.00$/, ".0");
      if (st.animator_duration_scale !== undefined) $("sys-animator-scale").value = String(st.animator_duration_scale);

      if (res.source === "adb") {
        badge.textContent = `Live ADB (${res.adb_serial})`;
        badge.className = "pill pill-online";
        note.classList.add("hidden");
        $("sys-build-meta").textContent = `${st.device_name || "Android"} • Android ${st.android_ver || "?"} • Build ${st.build_id || "--"}`;
      } else {
        badge.textContent = "Telemetry Only";
        badge.className = "pill pill-muted";
        note.textContent = res.note || "Connect ADB for full live settings control.";
        note.classList.remove("hidden");
      }
      const sum = $("live-settings-summary");
      if (sum) {
        sum.replaceChildren();
        [
          `Wi-Fi: ${st.wifi_on ? "ON" : "OFF"}`,
          `Bluetooth: ${st.bluetooth_on ? "ON" : "OFF"}`,
          `Data: ${st.mobile_data ? "ON" : "OFF"}`,
          `GPS: ${st.gps_enabled ? "ON" : "OFF"}`,
          `Dev: ${st.developer_enabled ? "ON" : "OFF"}`,
          `Wireless ADB: ${st.wireless_adb_enabled ? "ON" : "OFF"}`,
          st.screen_brightness !== undefined ? `Brightness: ${Math.round((Number(st.screen_brightness) / 255) * 100)}%` : "",
          st.font_scale ? `Font: ${st.font_scale}×` : "",
        ].filter(Boolean).forEach((txt) => {
          const c = document.createElement("span");
          c.className = "camera-chip";
          c.textContent = txt;
          sum.appendChild(c);
        });
      }
    } catch (err) {
      badge.textContent = "Offline";
      badge.className = "pill pill-offline";
      showToast(err.message);
    }
  }

  async function putLiveSetting(key, value) {
    if (!state.selectedId) return showToast("Select a device first");
    try {
      const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/system-settings`, {
        method: "PUT",
        body: JSON.stringify({ key, value }),
      });
      showToast(res.detail || `Updated ${key}`);
      sendCommand("refresh_telemetry");
      setTimeout(loadLiveDeviceSettings, 500);
    } catch (err) {
      showToast(err.message);
    }
  }

  $("btn-refresh-live-settings").addEventListener("click", loadLiveDeviceSettings);
  document.querySelectorAll("[data-sys-toggle]").forEach((sw) => {
    sw.addEventListener("change", () => putLiveSetting(sw.dataset.sysToggle, sw.checked));
  });
  $("sys-brightness").addEventListener("input", (e) => {
    $("sys-brightness-val").textContent = `${e.target.value} / 255`;
  });
  $("sys-brightness").addEventListener("change", (e) => putLiveSetting("brightness", Number(e.target.value)));
  $("sys-timeout").addEventListener("change", (e) => putLiveSetting("screen_off_timeout", Number(e.target.value)));
  $("sys-font-scale").addEventListener("change", (e) => putLiveSetting("font_scale", Number(e.target.value)));
  $("sys-animator-scale").addEventListener("change", (e) => putLiveSetting("animator_scale", Number(e.target.value)));

  // ---- Screen Mirror + Touch Ripples ----
  function drawScreenFrame(base64Img, w, h) {
    if (!base64Img) return;
    const canvas = $("screen-canvas");
    const ctx = canvas.getContext("2d");
    const img = new Image();
    img.onload = () => {
      state.screenWidth = w || img.naturalWidth || 1080;
      state.screenHeight = h || img.naturalHeight || 2400;
      const ratio = img.naturalHeight / Math.max(1, img.naturalWidth);
      canvas.width = 360;
      canvas.height = Math.round(360 * ratio);
      ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
      state.hasFrame = true;
      $("screen-placeholder").classList.add("hidden");
    };
    img.src = base64Img.startsWith("data:") ? base64Img : `data:image/jpeg;base64,${base64Img}`;
  }

  function getNormalizedCoords(canvas, clientX, clientY) {
    const rect = canvas.getBoundingClientRect();
    return {
      x: Math.max(0, Math.min(1, (clientX - rect.left) / rect.width)),
      y: Math.max(0, Math.min(1, (clientY - rect.top) / rect.height)),
    };
  }

  function spawnTapRipple(nx, ny) {
    const layer = $("touch-fx-layer");
    const r = document.createElement("span");
    r.className = "tap-ripple";
    r.style.left = `${nx * 100}%`;
    r.style.top = `${ny * 100}%`;
    layer.appendChild(r);
    setTimeout(() => r.remove(), 480);
  }

  function spawnSwipeTrail(x1, y1, x2, y2) {
    const layer = $("touch-fx-layer");
    const rect = layer.getBoundingClientRect();
    const px1 = x1 * rect.width;
    const py1 = y1 * rect.height;
    const px2 = x2 * rect.width;
    const py2 = y2 * rect.height;
    const line = document.createElement("span");
    line.className = "swipe-line";
    line.style.left = `${px1}px`;
    line.style.top = `${py1}px`;
    line.style.width = `${Math.hypot(px2 - px1, py2 - py1)}px`;
    line.style.transform = `rotate(${Math.atan2(py2 - py1, px2 - px1) * (180 / Math.PI)}deg)`;
    layer.appendChild(line);
    setTimeout(() => line.remove(), 500);
  }

  const screenCanvas = $("screen-canvas");
  screenCanvas.addEventListener("pointerdown", (e) => {
    screenCanvas.setPointerCapture(e.pointerId);
    state.dragStart = { coords: getNormalizedCoords(screenCanvas, e.clientX, e.clientY), time: performance.now() };
  });
  screenCanvas.addEventListener("pointerup", (e) => {
    if (!state.dragStart) return;
    const end = getNormalizedCoords(screenCanvas, e.clientX, e.clientY);
    const start = state.dragStart.coords;
    const dist = Math.hypot(end.x - start.x, end.y - start.y);
    const elapsed = Math.max(80, Math.min(1000, Math.round(performance.now() - state.dragStart.time)));
    state.dragStart = null;
    if (dist < 0.025) {
      spawnTapRipple(start.x, start.y);
      sendCommand("tap", { x: start.x, y: start.y });
    } else {
      spawnSwipeTrail(start.x, start.y, end.x, end.y);
      sendCommand("swipe", { x1: start.x, y1: start.y, x2: end.x, y2: end.y, duration_ms: elapsed });
    }
  });

  // ---- Control Buttons & Forms ----
  document.querySelectorAll("[data-cmd]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const params = {};
      for (const [k, v] of Object.entries(btn.dataset)) {
        if (k.startsWith("param")) {
          const key = k.slice(5).replace(/^[A-Z]/, (c) => c.toLowerCase());
          params[key] = v === "true" ? true : v === "false" ? false : v;
        }
      }
      sendCommand(btn.dataset.cmd, params);
    });
  });

  $("btn-start-screen").addEventListener("click", () => sendCommand("start_screen", { fps: state.streamFps, quality: state.streamQuality }));
  $("btn-stop-screen").addEventListener("click", () => sendCommand("stop_screen"));
  $("btn-fetch-ui-tree").addEventListener("click", () => sendCommand("ui_tree"));
  $("btn-refresh-tree").addEventListener("click", () => sendCommand("ui_tree"));
  $("remote-text-form").addEventListener("submit", (e) => {
    e.preventDefault();
    const text = $("remote-text-input").value;
    if (!text) return;
    sendCommand("text", { text });
    $("remote-text-input").value = "";
  });
  $("clipboard-form").addEventListener("submit", (e) => {
    e.preventDefault();
    sendCommand("set_clipboard", { text: $("clipboard-input").value });
  });
  $("btn-get-clipboard").addEventListener("click", () => sendCommand("get_clipboard"));
  async function runSmartAction(action, params = {}) {
    if (!state.selectedId) return showToast("Select a device first");
    try {
      const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/action`, {
        method: "POST",
        body: JSON.stringify({ action, params }),
      });
      showToast(res.detail || `${action} sent`);
    } catch (err) {
      sendCommand(action, params);
      showToast(err.message);
    }
  }

  $("dial-form").addEventListener("submit", (e) => {
    e.preventDefault();
    const num = $("dial-number").value.trim();
    if (num) runSmartAction("dial", { number: num });
  });
  $("btn-answer-call").addEventListener("click", () => runSmartAction("answer_call", {}));
  $("btn-end-call").addEventListener("click", () => runSmartAction("end_call", {}));
  $("btn-screen-end-call").addEventListener("click", () => runSmartAction("end_call", {}));
  $("btn-toggle-speaker").addEventListener("click", () => {
    state.speakerOn = !state.speakerOn;
    $("btn-toggle-speaker").classList.toggle("btn-primary", state.speakerOn);
    $("btn-toggle-speaker").classList.toggle("btn-ghost", !state.speakerOn);
    sendCommand("speakerphone", { enabled: state.speakerOn });
  });
  $("btn-toggle-mute").addEventListener("click", () => {
    state.micMuted = !state.micMuted;
    $("btn-toggle-mute").classList.toggle("btn-danger", state.micMuted);
    $("btn-toggle-mute").classList.toggle("btn-ghost", !state.micMuted);
    sendCommand("mute_mic", { muted: state.micMuted });
  });
  $("open-url-form").addEventListener("submit", (e) => {
    e.preventDefault();
    const raw = $("open-url-input").value.trim();
    if (!raw) return;
    let url;
    if (/^https?:\/\//i.test(raw)) {
      url = raw;
    } else if (/^[^\s]+\.[^\s]{2,}/.test(raw)) {
      url = `https://${raw}`;
    } else {
      url = `https://www.google.com/search?q=${encodeURIComponent(raw)}`;
    }
    runSmartAction("open_url", { url });
  });
  $("vol-media").addEventListener("change", (e) => sendCommand("volume", { stream: "music", percent: Number(e.target.value) }));
  $("vol-ring").addEventListener("change", (e) => sendCommand("volume", { stream: "ring", percent: Number(e.target.value) }));
  $("btn-load-apps").addEventListener("click", () => sendCommand("list_apps"));
  $("app-filter").addEventListener("input", renderAppsList);

  function renderAppsList() {
    const q = $("app-filter").value.trim().toLowerCase();
    const container = $("apps-list");
    container.replaceChildren();
    const filtered = state.appsCache.filter((a) => !q || `${a.label} ${a.package}`.toLowerCase().includes(q));
    if (!filtered.length) {
      const p = document.createElement("p");
      p.className = "muted small";
      p.style.gridColumn = "1 / -1";
      p.textContent = state.appsCache.length ? "No matching apps" : "Click Load Apps to view phone app icons & launch apps.";
      container.appendChild(p);
      return;
    }
    for (const app of filtered.slice(0, 120)) {
      const card = document.createElement("div");
      card.className = "app-card";
      if (app.icon) {
        const img = document.createElement("img");
        img.className = "app-icon-img";
        img.loading = "lazy";
        img.src = `data:image/png;base64,${app.icon}`;
        img.alt = app.label || app.package;
        card.appendChild(img);
      } else {
        const fb = document.createElement("div");
        fb.className = "app-icon-fallback";
        fb.textContent = (app.label || app.package || "A").slice(0, 1).toUpperCase();
        card.appendChild(fb);
      }
      const meta = document.createElement("div");
      meta.className = "app-card-meta";
      const name = document.createElement("strong");
      name.textContent = app.label || app.package;
      const pkg = document.createElement("span");
      pkg.textContent = app.package;
      meta.appendChild(name);
      meta.appendChild(pkg);
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "btn btn-secondary btn-sm";
      btn.textContent = "Open";
      btn.addEventListener("click", (e) => {
        e.stopPropagation();
        runSmartAction("launch_app", { package: app.package });
      });
      card.appendChild(meta);
      card.appendChild(btn);
      card.addEventListener("click", () => runSmartAction("launch_app", { package: app.package }));
      container.appendChild(card);
    }
  }

  // ---- Dedicated Live Location Page ----
  function syncLocationControls(caps = {}) {
    if (caps.location_tracking !== undefined) state.locTrackingActive = Boolean(caps.location_tracking);
    if (caps.location_interval_sec !== undefined) state.locIntervalSec = Number(caps.location_interval_sec) || 10;

    const pill = $("loc-tracking-pill");
    const toggleBtn = $("btn-toggle-tracking");
    if (pill) {
      if (state.locTrackingActive) {
        pill.textContent = `Tracking Active (${state.locIntervalSec}s)`;
        pill.className = "pill pill-online";
      } else {
        pill.textContent = "Tracking Stopped";
        pill.className = "pill pill-muted";
      }
    }
    if (toggleBtn) {
      toggleBtn.textContent = state.locTrackingActive ? "Stop Tracking" : "Start Tracking";
      toggleBtn.className = "btn btn-sm " + (state.locTrackingActive ? "btn-danger" : "btn-primary");
    }

    const presets = [1, 5, 10];
    const isPreset = presets.includes(state.locIntervalSec);
    document.querySelectorAll("[data-loc-sec]").forEach((b) => {
      const val = b.dataset.locSec;
      b.classList.toggle("active", val === "custom" ? !isPreset : Number(val) === state.locIntervalSec);
    });
    if (!isPreset) {
      $("loc-custom-sec").value = String(state.locIntervalSec);
    }
  }

  function applyLocationInterval(sec) {
    const clean = Math.max(1, Math.min(3600, Math.round(Number(sec) || 10)));
    state.locIntervalSec = clean;
    syncLocationControls();
    sendCommand("set_location_interval", { interval_sec: clean });
    showToast(`Live GPS interval set to ${clean}s`);
  }

  document.querySelectorAll("[data-loc-sec]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const raw = btn.dataset.locSec;
      if (raw === "custom") {
        document.querySelectorAll("[data-loc-sec]").forEach((b) => b.classList.toggle("active", b === btn));
        $("loc-custom-form").classList.remove("hidden");
        $("loc-custom-sec").focus();
      } else {
        $("loc-custom-form").classList.add("hidden");
        applyLocationInterval(Number(raw));
      }
    });
  });

  $("loc-custom-form").addEventListener("submit", (e) => {
    e.preventDefault();
    applyLocationInterval($("loc-custom-sec").value);
  });

  $("btn-toggle-tracking").addEventListener("click", () => {
    if (state.locTrackingActive) {
      state.locTrackingActive = false;
      syncLocationControls();
      sendCommand("stop_location");
      showToast("Stopped live location tracking");
    } else {
      state.locTrackingActive = true;
      syncLocationControls();
      sendCommand("start_location", { interval_sec: state.locIntervalSec });
      showToast(`Started live location tracking (${state.locIntervalSec}s)`);
    }
  });

  function updateGpsBanner(caps) {
    const banner = $("gps-off-banner");
    if (!banner) return;
    banner.classList.toggle("hidden", caps.gps_enabled !== false);
    const sub = $("loc-status-sub");
    if (sub) {
      sub.textContent = caps.gps_enabled === false
        ? "GPS switch is OFF on phone"
        : "Real-time coordinates from device";
    }
  }

  document.querySelectorAll("[data-map-mode]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.mapMode = btn.dataset.mapMode;
      document.querySelectorAll("[data-map-mode]").forEach((b) => b.classList.toggle("active", b === btn));
      renderLocationPanel();
    });
  });

  function buildEmbedMapUrl(lat, lon, mode) {
    if (mode === "satellite") {
      return `https://maps.google.com/maps?q=${lat},${lon}&t=k&z=18&output=embed`;
    }
    if (mode === "terrain3d") {
      return `https://maps.google.com/maps?q=${lat},${lon}&t=p&z=16&output=embed`;
    }
    const d = 0.008;
    const bbox = `${lon - d},${lat - d},${lon + d},${lat + d}`;
    return `https://www.openstreetmap.org/export/embed.html?bbox=${bbox}&layer=mapnik&marker=${lat},${lon}`;
  }

  function renderLocationPanel() {
    const dev = state.devices.find((d) => d.id === state.selectedId);
    const latest = (state.locationsCache && state.locationsCache[0]) || (dev && dev.last_location);
    const mapsLink = $("btn-open-maps");
    const osm = $("osm-embed");

    if (latest) {
      $("loc-lat").textContent = Number(latest.lat).toFixed(6);
      $("loc-lon").textContent = Number(latest.lon).toFixed(6);
      $("loc-acc").textContent = `${Math.round(latest.accuracy || 0)} m`;
      $("loc-speed").textContent = `${((latest.speed || 0) * 3.6).toFixed(1)} km/h`;
      $("loc-provider").textContent = latest.provider || "gps";
      $("loc-time").textContent = formatTime(latest.recorded_at);

      mapsLink.href = state.mapMode === "satellite"
        ? `https://www.google.com/maps/@${latest.lat},${latest.lon},18z/data=!3m1!1e3`
        : `https://www.openstreetmap.org/?mlat=${latest.lat}&mlon=${latest.lon}#map=16/${latest.lat}/${latest.lon}`;
      mapsLink.classList.remove("hidden");

      const src = buildEmbedMapUrl(latest.lat, latest.lon, state.mapMode);
      if (osm.dataset.src !== src) {
        osm.dataset.src = src;
        osm.src = src;
      }
      osm.classList.remove("hidden");

      if ($("loc-alt")) $("loc-alt").textContent = latest.altitude ? `${Math.round(latest.altitude)} m` : "--";
      if ($("loc-bearing")) $("loc-bearing").textContent = latest.bearing ? `${Math.round(latest.bearing)}°` : "--";
      fetchReverseGeocode(Number(latest.lat), Number(latest.lon));
    } else {
      ["loc-lat", "loc-lon", "loc-acc", "loc-speed", "loc-provider", "loc-time", "loc-place", "loc-country", "loc-postcode", "loc-suburb", "loc-road", "loc-district", "loc-state", "loc-full-address", "loc-alt", "loc-bearing"].forEach((id) => {
        if ($(id)) $(id).textContent = "--";
      });
      mapsLink.classList.add("hidden");
      osm.classList.add("hidden");
    }

    drawTrailCanvas(state.locationsCache || []);
    const list = $("location-history-list");
    list.replaceChildren();
    if (!(state.locationsCache || []).length) {
      const p = document.createElement("p");
      p.className = "muted small";
      p.textContent = "No location history recorded yet.";
      list.appendChild(p);
      return;
    }
    for (const pt of state.locationsCache) {
      const row = document.createElement("div");
      row.className = "list-row";
      const left = document.createElement("div");
      left.className = "tabular";
      left.textContent = `${Number(pt.lat).toFixed(5)}, ${Number(pt.lon).toFixed(5)} (±${Math.round(pt.accuracy || 0)}m)`;
      const right = document.createElement("span");
      right.className = "muted small tabular";
      right.textContent = formatTime(pt.recorded_at);
      row.appendChild(left);
      row.appendChild(right);
      list.appendChild(row);
    }
  }

  function drawTrailCanvas(points) {
    const canvas = $("trail-canvas");
    const ctx = canvas.getContext("2d");
    const w = canvas.width;
    const h = canvas.height;
    const dark = document.documentElement.getAttribute("data-theme") === "dark";
    ctx.clearRect(0, 0, w, h);
    ctx.fillStyle = dark ? "#14161b" : "#e8e4db";
    ctx.fillRect(0, 0, w, h);

    ctx.strokeStyle = dark ? "rgba(255,255,255,0.06)" : "#faf8f4";
    ctx.lineWidth = 6;
    for (let x = 80; x < w; x += 140) { ctx.beginPath(); ctx.moveTo(x, 0); ctx.lineTo(x, h); ctx.stroke(); }
    for (let y = 70; y < h; y += 110) { ctx.beginPath(); ctx.moveTo(0, y); ctx.lineTo(w, y); ctx.stroke(); }

    if (!points.length) {
      ctx.fillStyle = dark ? "#938e82" : "#8a867c";
      ctx.font = "600 16px system-ui, sans-serif";
      ctx.textAlign = "center";
      ctx.fillText("Waiting for live GPS telemetry...", w / 2, h / 2);
      ctx.textAlign = "start";
      return;
    }

    const lats = points.map((p) => p.lat);
    const lons = points.map((p) => p.lon);
    const minLat = Math.min(...lats);
    const maxLat = Math.max(...lats);
    const minLon = Math.min(...lons);
    const maxLon = Math.max(...lons);
    const pad = 48;
    const spanLat = Math.max(0.0005, maxLat - minLat);
    const spanLon = Math.max(0.0005, maxLon - minLon);
    const project = (pt) => ({
      x: pad + ((pt.lon - minLon) / spanLon) * (w - pad * 2),
      y: h - pad - ((pt.lat - minLat) / spanLat) * (h - pad * 2),
    });

    const ordered = points.slice().reverse().map(project);
    ctx.strokeStyle = dark ? "#d4cfc3" : "#252420";
    ctx.lineWidth = 4;
    ctx.lineCap = "round";
    ctx.lineJoin = "round";
    ctx.beginPath();
    ordered.forEach((p, i) => (i === 0 ? ctx.moveTo(p.x, p.y) : ctx.lineTo(p.x, p.y)));
    ctx.stroke();

    const latest = project(points[0]);
    ctx.fillStyle = "rgba(212, 107, 67, 0.22)";
    ctx.beginPath(); ctx.arc(latest.x, latest.y, 26, 0, Math.PI * 2); ctx.fill();
    ctx.fillStyle = "#d46b43";
    ctx.strokeStyle = dark ? "#14161b" : "#faf8f4";
    ctx.lineWidth = 3;
    ctx.beginPath(); ctx.arc(latest.x, latest.y, 9, 0, Math.PI * 2); ctx.fill(); ctx.stroke();
  }

  $("btn-loc-now").addEventListener("click", () => sendCommand("get_location"));
  $("btn-refresh-loc-history").addEventListener("click", () => { if (state.selectedId) selectDevice(state.selectedId); });

  function applyGeoDetails(g) {
    if (!g) return;
    if ($("loc-place")) $("loc-place").textContent = g.place || g.district || g.state || "--";
    if ($("loc-country")) $("loc-country").textContent = g.country ? `${g.country}${g.country_code ? " (" + g.country_code + ")" : ""}` : "--";
    if ($("loc-postcode")) $("loc-postcode").textContent = g.postcode || "--";
    if ($("loc-suburb")) $("loc-suburb").textContent = g.suburb || "--";
    if ($("loc-road")) $("loc-road").textContent = [g.house_number, g.road].filter(Boolean).join(" ") || "--";
    if ($("loc-district")) $("loc-district").textContent = g.district || "--";
    if ($("loc-state")) $("loc-state").textContent = g.state || "--";
    if ($("loc-full-address")) $("loc-full-address").textContent = g.display_name || "--";
  }

  async function fetchReverseGeocode(lat, lon) {
    const key = `${lat.toFixed(4)},${lon.toFixed(4)}`;
    if (state.geoCache[key]) {
      applyGeoDetails(state.geoCache[key]);
      return;
    }
    if (state.lastGeoKey === key) return;
    state.lastGeoKey = key;
    try {
      const g = await api(`/api/location/reverse?lat=${encodeURIComponent(lat)}&lon=${encodeURIComponent(lon)}`);
      state.geoCache[key] = g;
      applyGeoDetails(g);
    } catch {}
  }

  if ($("btn-loc-more")) {
    $("btn-loc-more").addEventListener("click", () => {
      const box = $("loc-more-details");
      const open = box.classList.toggle("hidden") === false;
      $("btn-loc-more").textContent = open ? "Less ▴" : "More ▾";
    });
  }

  async function refreshWirelessInfo() {
    try {
      const info = await api("/api/network/wireless");
      if ($("side-phone-ip")) $("side-phone-ip").textContent = info.phone_ip || (info.adb_ip || "--");
      if ($("side-adb-ip")) $("side-adb-ip").textContent = info.adb_ip && info.adb_port ? `${info.adb_ip}:${info.adb_port}` : (info.adb_serial || "Offline");
      if ($("side-pc-url")) $("side-pc-url").textContent = `${info.pc_ip}:${info.pc_port}`;
    } catch {}
  }
  if ($("btn-refresh-wireless")) $("btn-refresh-wireless").addEventListener("click", refreshWirelessInfo);

  if ($("btn-clear-memory")) {
    $("btn-clear-memory").addEventListener("click", async () => {
      if (!state.selectedId) return showToast("Select a device first");
      try {
        showToast("Clearing phone memory…");
        const r = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/clear-memory`, { method: "POST" });
        showToast(r.detail || "Memory cleared");
        setTimeout(() => sendCommand("refresh_telemetry"), 800);
      } catch (e) { showToast(e.message); }
    });
  }

  function renderCamerasList() {
    const cams = Array.isArray(state.camerasCache) ? state.camerasCache : [];
    const chips = $("cameras-summary");
    if (chips) {
      chips.replaceChildren();
      for (const c of cams) {
        const span = document.createElement("span");
        span.className = "camera-chip";
        span.textContent = c.label || `${c.facing} ID ${c.id}`;
        chips.appendChild(span);
      }
    }
    const fillSelect = (sel) => {
      if (!sel || !cams.length) return;
      const prev = sel.value;
      sel.replaceChildren();
      for (const c of cams) {
        const opt = document.createElement("option");
        opt.value = `id:${c.id}:${c.facing}`;
        opt.textContent = c.label || `${c.facing} (ID ${c.id})`;
        sel.appendChild(opt);
      }
      if (prev && Array.from(sel.options).some((o) => o.value === prev)) sel.value = prev;
    };
    fillSelect($("photo-camera-select"));
    fillSelect($("video-camera-select"));
  }

  function parseCameraChoice(val, fallbackFacing = "back") {
    const s = String(val || fallbackFacing);
    if (s.startsWith("id:")) {
      const [, id, facing] = s.split(":");
      return { camera: facing || fallbackFacing, camera_id: id || "" };
    }
    return { camera: s || fallbackFacing, camera_id: "" };
  }

  if ($("btn-refresh-cameras")) {
    $("btn-refresh-cameras").addEventListener("click", () => {
      sendCommand("list_cameras");
      showToast("Scanning phone cameras…");
    });
  }

  // ---- Photos, Videos, Screen & Voice Recorder ----
  $("btn-photo-back").addEventListener("click", () => {
    const sel = $("photo-camera-select");
    sendCommand("capture_photo", parseCameraChoice(sel ? sel.value : "back", "back"));
  });
  $("btn-photo-front").addEventListener("click", () => sendCommand("capture_photo", { camera: "front" }));
  $("btn-record-video").addEventListener("click", () => {
    const dur = Number($("video-duration-select").value || 0);
    const ch = parseCameraChoice($("video-camera-select").value, "back");
    sendCommand("record_video", { ...ch, duration_sec: dur });
    showToast(dur === 0 ? "Recording video (no limit)…" : `Recording ${dur}s video…`);
  });
  $("btn-stop-video").addEventListener("click", () => sendCommand("stop_video"));
  if ($("btn-record-screen")) {
    $("btn-record-screen").addEventListener("click", async () => {
      if (!state.selectedId) return showToast("Select a device first");
      const dur = Number($("screen-record-duration")?.value || 0);
      try {
        const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/screen-record/start`, {
          method: "POST",
          body: JSON.stringify({ duration_sec: dur }),
        });
        if (!res.ok) return showToast(res.detail || "Screen recording failed");
        const st = $("screen-record-status");
        if (st) { st.textContent = "Recording"; st.className = "pill pill-connecting"; }
        showToast(res.detail || "Screen recording started");
      } catch (e) { showToast(e.message); }
    });
  }
  if ($("btn-stop-screen-rec")) {
    $("btn-stop-screen-rec").addEventListener("click", async () => {
      if (!state.selectedId) return;
      const st = $("screen-record-status");
      if (st) { st.textContent = "Saving…"; st.className = "pill pill-connecting"; }
      try {
        const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/screen-record/stop`, { method: "POST" });
        if (st) { st.textContent = "Idle"; st.className = "pill pill-muted"; }
        if (!res.ok) return showToast(res.detail || "Stop failed");
        const authUrl = `${res.url}?token=${encodeURIComponent(state.token)}`;
        const dlUrl = `${res.url}?token=${encodeURIComponent(state.token)}&download=1`;
        showCaptureInPlayer({ ...res, kind: "screen_record", mime: "video/mp4" }, authUrl, dlUrl);
        loadPersistentCaptures();
        showToast("Screen recording ready & playing!");
      } catch (e) {
        if (st) { st.textContent = "Idle"; st.className = "pill pill-muted"; }
        showToast(e.message);
      }
    });
  }
  if ($("btn-record-audio")) {
    $("btn-record-audio").addEventListener("click", () => {
      const dur = Number($("audio-duration-select")?.value || 0);
      sendCommand("record_audio", { duration_sec: dur });
      const st = $("voice-record-status");
      if (st) { st.textContent = "Recording"; st.className = "pill pill-connecting"; }
      showToast(dur === 0 ? "Voice recording started (no limit)…" : `Recording voice (${dur}s)…`);
    });
  }
  if ($("btn-stop-audio")) {
    $("btn-stop-audio").addEventListener("click", () => {
      sendCommand("stop_audio");
      const st = $("voice-record-status");
      if (st) { st.textContent = "Saving…"; st.className = "pill pill-connecting"; }
      showToast("Stopping & uploading voice recording…");
    });
  }
  $("btn-load-media").addEventListener("click", () => sendCommand("list_media", { kind: $("media-kind-select").value, limit: 120 }));
  $("media-kind-select").addEventListener("change", () => sendCommand("list_media", { kind: $("media-kind-select").value, limit: 120 }));
  $("media-search").addEventListener("input", renderMediaGrid);

  function openLightboxAt(idx) {
    if (!state.mediaFiltered.length) return;
    state.lightboxIndex = (idx + state.mediaFiltered.length) % state.mediaFiltered.length;
    const item = state.mediaFiltered[state.lightboxIndex];
    const dlg = $("media-lightbox-dialog");
    const img = $("lightbox-img");
    const vid = $("lightbox-video");
    const loading = $("lightbox-loading");

    $("lightbox-title").textContent = item.name || "Media";
    $("lightbox-meta").textContent = `${item.kind || "media"} • ${formatSize(item.size)}`;
    $("lightbox-download").href = "#";

    vid.pause();
    vid.removeAttribute("src");
    vid.classList.add("hidden");
    img.classList.add("hidden");

    if (item.thumb && item.kind !== "video") {
      img.src = `data:image/jpeg;base64,${item.thumb}`;
      img.classList.remove("hidden");
      loading.classList.add("hidden");
    } else {
      loading.classList.remove("hidden");
    }

    state.lightboxWaitingKey = item.name || "";
    sendCommand("upload_media", { uri: item.uri, name: item.name, mime: item.mime });
    if (!dlg.open) dlg.showModal();
  }

  $("lightbox-prev").addEventListener("click", () => openLightboxAt(state.lightboxIndex - 1));
  $("lightbox-next").addEventListener("click", () => openLightboxAt(state.lightboxIndex + 1));
  $("lightbox-delete").addEventListener("click", async () => {
    const item = state.mediaFiltered[state.lightboxIndex];
    if (!item || !(await askConfirm({ title: "Delete Media?", message: `Permanently delete ${item.name} from your phone?`, confirmText: "Delete" }))) return;
    sendCommand("delete_media", { uri: item.uri, path: item.path || "" });
    $("media-lightbox-dialog").close();
  });
  document.addEventListener("keydown", (e) => {
    if ($("media-lightbox-dialog").open) {
      if (e.key === "ArrowLeft") openLightboxAt(state.lightboxIndex - 1);
      if (e.key === "ArrowRight") openLightboxAt(state.lightboxIndex + 1);
    }
  });

  function handleFileReady(msg) {
    const authUrl = `${msg.url}?token=${encodeURIComponent(state.token)}`;
    const dlUrl = `${msg.url}?token=${encodeURIComponent(state.token)}&download=1`;

    if (msg.kind === "file_download") {
      const a = document.createElement("a");
      a.href = dlUrl;
      a.download = msg.filename || "download";
      document.body.appendChild(a);
      a.click();
      a.remove();
      showToast(`Downloaded ${msg.filename}`);
      return;
    }

    // Update Lightbox if open
    if ($("media-lightbox-dialog").open) {
      const img = $("lightbox-img");
      const vid = $("lightbox-video");
      $("lightbox-loading").classList.add("hidden");
      $("lightbox-title").textContent = `${msg.filename} (${formatSize(msg.size)})`;
      $("lightbox-download").href = dlUrl;
      if ((msg.mime || "").startsWith("video/")) {
        img.classList.add("hidden");
        vid.src = authUrl;
        vid.classList.remove("hidden");
      } else {
        vid.classList.add("hidden");
        vid.removeAttribute("src");
        img.src = authUrl;
        img.classList.remove("hidden");
      }
      showToast(`Loaded full quality: ${msg.filename}`);
      return;
    }

    // Reset recorder status pill when recording finishes uploading
    if (msg.kind === "audio_capture" && $("voice-record-status")) {
      $("voice-record-status").textContent = "Idle";
      $("voice-record-status").className = "pill pill-muted";
    }
    if (msg.kind === "screen_record" && $("screen-record-status")) {
      $("screen-record-status").textContent = "Idle";
      $("screen-record-status").className = "pill pill-muted";
    }

    // Track in Recent Captures list for instant replay (dedup by filename)
    state.recentCaptures = state.recentCaptures.filter((x) => x.filename !== msg.filename);
    state.recentCaptures.unshift({ ...msg, authUrl, dlUrl });
    if (state.recentCaptures.length > 40) state.recentCaptures.pop();
    renderRecentCaptures();
    showCaptureInPlayer(msg, authUrl, dlUrl);
    switchTab("screen");
    showToast(msg.saved_path ? `Saved ${msg.filename}` : `Ready: ${msg.filename}`);
  }

  function showCaptureInPlayer(msg, authUrl, dlUrl) {
    const box = $("camera-preview-box");
    const img = $("camera-preview-img");
    const vid = $("camera-preview-video");
    const aud = $("camera-preview-audio");
    $("camera-preview-title").textContent = `${msg.filename} (${formatSize(msg.size)})`;
    if ($("camera-preview-saved")) {
      $("camera-preview-saved").textContent = msg.saved_path ? `Auto-saved: ${msg.saved_path}` : "";
    }
    $("camera-preview-download").href = dlUrl;
    img.classList.add("hidden");
    vid.classList.add("hidden");
    vid.removeAttribute("src");
    if (aud) { aud.classList.add("hidden"); aud.removeAttribute("src"); }
    const mime = String(msg.mime || "");
    if (mime.startsWith("audio/") || msg.kind === "audio_capture") {
      if (aud) { aud.src = authUrl; aud.classList.remove("hidden"); }
    } else if (mime.startsWith("video/") || msg.kind === "video_capture" || msg.kind === "screen_record") {
      vid.src = authUrl;
      vid.classList.remove("hidden");
    } else {
      img.src = authUrl;
      img.classList.remove("hidden");
    }
    box.classList.remove("hidden");
  }

  state.captureFilter = "all";
  document.querySelectorAll("[data-cap-filter]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.captureFilter = btn.dataset.capFilter || "all";
      document.querySelectorAll("[data-cap-filter]").forEach((b) => b.classList.toggle("active", b === btn));
      renderRecentCaptures();
    });
  });
  if ($("btn-refresh-captures")) $("btn-refresh-captures").addEventListener("click", loadPersistentCaptures);
  if ($("btn-captures-choose-folder")) {
    $("btn-captures-choose-folder").addEventListener("click", async () => {
      try {
        const res = await api("/api/settings/browse-folder", { method: "POST" });
        if (res.ok && res.save_dir) {
          if ($("setting-save-dir")) $("setting-save-dir").value = res.save_dir;
          showToast(`PC Save Folder set: ${res.save_dir}`);
          loadPersistentCaptures();
        }
      } catch (e) { showToast(e.message); }
    });
  }

  function formatCaptureTime(ts) {
    if (!ts) return "";
    const d = new Date(Number(ts) * 1000);
    if (isNaN(d.getTime())) return "";
    return d.toLocaleString(undefined, { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit", second: "2-digit" });
  }

  function renderRecentCaptures() {
    const list = $("recent-captures-list");
    const cnt = $("recent-captures-count");
    if (!list) return;
    const filt = state.captureFilter || "all";
    const visible = state.recentCaptures.filter((c) => filt === "all" || c.kind === filt);
    if (cnt) cnt.textContent = String(visible.length);
    list.replaceChildren();
    if (!visible.length) {
      const p = document.createElement("p");
      p.className = "muted small";
      p.textContent = "No matching recordings yet.";
      list.appendChild(p);
      return;
    }
    for (const c of visible) {
      const row = document.createElement("div");
      row.className = "list-row";
      const left = document.createElement("div");
      left.style.minWidth = "0";
      const title = document.createElement("strong");
      title.textContent = c.filename;
      title.style.display = "block";
      title.style.fontSize = "12.5px";
      const sub = document.createElement("span");
      sub.className = "muted small tabular";
      const tag = c.kind === "audio_capture" ? "Voice" : c.kind === "screen_record" ? "Screen" : c.kind === "video_capture" ? "Video" : "Photo";
      const when = formatCaptureTime(c.created_at || Math.floor(Date.now() / 1000));
      sub.textContent = `${tag} • ${formatSize(c.size)}${when ? " • " + when : ""} • PC Only`;
      left.appendChild(title);
      left.appendChild(sub);
      const acts = document.createElement("div");
      acts.className = "btn-group";
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "btn btn-secondary btn-sm";
      btn.textContent = c.kind === "photo_capture" ? "View" : "Play";
      btn.addEventListener("click", () => showCaptureInPlayer(c, c.authUrl, c.dlUrl));
      const del = document.createElement("button");
      del.type = "button";
      del.className = "btn btn-danger btn-sm";
      del.textContent = "Delete";
      del.addEventListener("click", async () => {
        if (!(await askConfirm({ title: "Delete Recording?", message: `Permanently delete ${c.filename} from your PC?`, confirmText: "Delete" }))) return;
        const folder = c.kind === "screen_record" ? "Screen" : c.kind === "audio_capture" ? "Voice" : c.kind === "video_capture" ? "Videos" : "Photos";
        try {
          await api(`/api/captures/${encodeURIComponent(c.transfer_id)}?filename=${encodeURIComponent(c.filename)}&folder=${encodeURIComponent(folder)}`, { method: "DELETE" });
          state.recentCaptures = state.recentCaptures.filter((x) => x.filename !== c.filename);
          renderRecentCaptures();
          showToast(`Deleted ${c.filename}`);
        } catch (e) { showToast(e.message); }
      });
      acts.appendChild(btn);
      acts.appendChild(del);
      row.appendChild(left);
      row.appendChild(acts);
      list.appendChild(row);
    }
  }

  $("media-sort-select").addEventListener("change", renderMediaGrid);
  $("media-grid-size").addEventListener("change", (e) => {
    const g = $("media-grid");
    g.classList.remove("size-compact", "size-large");
    if (e.target.value === "compact") g.classList.add("size-compact");
    if (e.target.value === "large") g.classList.add("size-large");
  });

  function formatDurationMs(ms) {
    const sec = Math.round(Number(ms || 0) / 1000);
    if (!sec) return "";
    const m = Math.floor(sec / 60);
    const s = String(sec % 60).padStart(2, "0");
    return `${m}:${s}`;
  }

  function renderMediaGrid() {
    const q = $("media-search").value.trim().toLowerCase();
    const sortBy = $("media-sort-select").value || "newest";
    const container = $("media-grid");
    container.replaceChildren();
    let list = state.mediaCache.filter((m) => !q || `${m.name} ${m.kind}`.toLowerCase().includes(q));
    if (sortBy === "largest") list = list.slice().sort((a, b) => (b.size || 0) - (a.size || 0));
    else if (sortBy === "name") list = list.slice().sort((a, b) => String(a.name || "").localeCompare(String(b.name || "")));
    else list = list.slice().sort((a, b) => (b.modified || 0) - (a.modified || 0));
    state.mediaFiltered = list;

    if (!state.mediaFiltered.length) {
      const div = document.createElement("div");
      div.className = "media-empty muted";
      div.textContent = state.mediaCache.length ? "No matching photos or videos." : "No media loaded yet. Click Load Gallery.";
      container.appendChild(div);
      return;
    }

    state.mediaFiltered.forEach((item, idx) => {
      const card = document.createElement("div");
      card.className = "media-card";

      const thumbWrap = document.createElement("div");
      thumbWrap.className = "media-thumb-wrap";
      if (item.thumb) {
        const img = document.createElement("img");
        img.className = "media-thumb";
        img.loading = "lazy";
        img.src = `data:image/jpeg;base64,${item.thumb}`;
        img.alt = item.name || "Media";
        thumbWrap.appendChild(img);
      } else {
        thumbWrap.appendChild(svgEl(item.kind === "video"
          ? '<polygon points="23 7 16 12 23 17 23 7"/><rect x="1" y="5" width="15" height="14" rx="2"/>'
          : '<rect x="3" y="3" width="18" height="18" rx="2"/><circle cx="8.5" cy="8.5" r="1.5"/><polyline points="21 15 16 10 5 21"/>', "icon-sm"));
      }
      const badge = document.createElement("span");
      badge.className = "media-kind-badge";
      const dur = item.kind === "video" ? formatDurationMs(item.duration_ms) : "";
      const resTxt = (item.width && item.height) ? `${item.width}×${item.height}` : "";
      badge.textContent = item.kind === "video" ? `▶ ${dur || "VIDEO"}` : item.kind === "audio" ? "♪ AUDIO" : (resTxt || "PHOTO");
      thumbWrap.appendChild(badge);
      thumbWrap.addEventListener("click", () => openLightboxAt(idx));

      const info = document.createElement("div");
      info.className = "media-info";
      const name = document.createElement("div");
      name.className = "media-name";
      name.textContent = item.name || "Untitled";
      const sub = document.createElement("div");
      sub.className = "muted small tabular";
      sub.textContent = [resTxt, formatSize(item.size)].filter(Boolean).join(" • ");
      const actions = document.createElement("div");
      actions.className = "btn-group";
      const prevBtn = document.createElement("button");
      prevBtn.type = "button";
      prevBtn.className = "btn btn-primary btn-sm";
      prevBtn.textContent = "Preview";
      prevBtn.addEventListener("click", () => openLightboxAt(idx));
      const dlBtn = document.createElement("button");
      dlBtn.type = "button";
      dlBtn.className = "btn btn-secondary btn-sm";
      dlBtn.textContent = "↓";
      dlBtn.title = "Download to PC";
      dlBtn.addEventListener("click", () => {
        showToast(`Downloading ${item.name}...`);
        sendCommand("upload_media", { uri: item.uri, name: item.name, mime: item.mime });
      });
      const delBtn = document.createElement("button");
      delBtn.type = "button";
      delBtn.className = "btn btn-danger btn-sm";
      delBtn.textContent = "Delete";
      delBtn.addEventListener("click", async () => {
        if (!(await askConfirm({ title: "Delete Media?", message: `Permanently delete ${item.name} from your phone?`, confirmText: "Delete" }))) return;
        sendCommand("delete_media", { uri: item.uri, path: item.path || "" });
      });
      actions.appendChild(prevBtn);
      actions.appendChild(dlBtn);
      actions.appendChild(delBtn);

      info.appendChild(name);
      info.appendChild(sub);
      info.appendChild(actions);
      card.appendChild(thumbWrap);
      card.appendChild(info);
      container.appendChild(card);
    });
  }

  // ---- File Browser ----
  function loadFilesAt(pathStr) {
    const p = (pathStr || $("file-current-path").value || "/storage/emulated/0").trim();
    $("file-current-path").value = p;
    sendCommand("list_files", { path: p });
  }
  $("btn-file-go").addEventListener("click", () => loadFilesAt());
  $("btn-file-up").addEventListener("click", () => {
    const cur = $("file-current-path").value.trim().replace(/\/+$/, "");
    const idx = cur.lastIndexOf("/");
    loadFilesAt(idx > 0 ? cur.slice(0, idx) : "/");
  });
  document.querySelectorAll("[data-quick-path]").forEach((btn) => btn.addEventListener("click", () => loadFilesAt(btn.dataset.quickPath)));
  $("btn-file-mkdir").addEventListener("click", () => {
    const name = prompt("New folder name:");
    if (!name || !name.trim()) return;
    const base = $("file-current-path").value.trim().replace(/\/+$/, "");
    sendCommand("mkdir", { path: `${base}/${name.trim()}` });
    setTimeout(() => loadFilesAt(base), 700);
  });
  $("share-file-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    if (!state.selectedId) return showToast("Select a device first");
    const file = $("share-file-input").files && $("share-file-input").files[0];
    if (!file) return;
    const fd = new FormData();
    fd.append("file", file);
    fd.append("target_dir", $("file-current-path").value.trim() || "/storage/emulated/0/Download");
    const res = await fetch(`/api/devices/${encodeURIComponent(state.selectedId)}/upload-to-device`, {
      method: "POST",
      headers: { Authorization: `Bearer ${state.token}` },
      body: fd,
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok || !data.ok) return showToast(data.detail || "Upload failed");
    $("share-file-input").value = "";
    showToast(`Sent ${file.name} to phone`);
    setTimeout(() => loadFilesAt(), 1200);
  });
  $("btn-save-file-edit").addEventListener("click", () => {
    if (!state.editingFilePath) return;
    sendCommand("write_text_file", { path: state.editingFilePath, content: $("editor-file-content").value });
    $("file-editor-dialog").close();
  });

  function renderFilesList() {
    const container = $("files-list");
    container.replaceChildren();
    if (!state.filesCache.length) {
      const p = document.createElement("p");
      p.className = "muted small";
      p.textContent = "Folder is empty or All Files Access permission is needed.";
      container.appendChild(p);
      return;
    }
    for (const f of state.filesCache) {
      const row = document.createElement("div");
      row.className = "list-row";
      const left = document.createElement("div");
      left.className = "list-row-lead";
      const glyph = document.createElement("span");
      glyph.className = "file-glyph" + (f.is_dir ? "" : " is-file");
      glyph.appendChild(svgEl(f.is_dir
        ? '<path d="M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z"/>'
        : '<path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/><polyline points="14 2 14 8 20 8"/>'));
      const meta = document.createElement("div");
      const title = document.createElement("strong");
      title.textContent = f.name;
      const sub = document.createElement("div");
      sub.className = "muted small tabular";
      sub.textContent = f.is_dir ? "Folder" : formatSize(f.size);
      meta.appendChild(title);
      meta.appendChild(sub);
      left.appendChild(glyph);
      left.appendChild(meta);

      const btns = document.createElement("div");
      btns.className = "btn-group";
      if (f.is_dir) {
        const b = document.createElement("button");
        b.type = "button"; b.className = "btn btn-secondary btn-sm"; b.textContent = "Open";
        b.addEventListener("click", () => loadFilesAt(f.path));
        btns.appendChild(b);
      } else {
        const dl = document.createElement("button");
        dl.type = "button"; dl.className = "btn btn-primary btn-sm"; dl.textContent = "Download";
        dl.addEventListener("click", () => sendCommand("upload_file_to_pc", { path: f.path, kind: "file_download" }));
        const ed = document.createElement("button");
        ed.type = "button"; ed.className = "btn btn-ghost btn-sm"; ed.textContent = "Edit";
        ed.addEventListener("click", () => sendCommand("read_text_file", { path: f.path }));
        btns.appendChild(dl);
        btns.appendChild(ed);
      }
      const ren = document.createElement("button");
      ren.type = "button"; ren.className = "btn btn-ghost btn-sm"; ren.textContent = "Rename";
      ren.addEventListener("click", () => {
        const next = prompt("New name:", f.name);
        if (!next || !next.trim()) return;
        sendCommand("rename_file", { path: f.path, new_name: next.trim() });
        setTimeout(() => loadFilesAt(), 700);
      });
      const del = document.createElement("button");
      del.type = "button"; del.className = "btn btn-danger btn-sm"; del.textContent = "Delete";
      del.addEventListener("click", async () => {
        if (!(await askConfirm({ title: "Delete File?", message: `Permanently delete ${f.name} from your phone?`, confirmText: "Delete" }))) return;
        sendCommand("delete_file", { path: f.path });
        setTimeout(() => loadFilesAt(), 700);
      });
      btns.appendChild(ren);
      btns.appendChild(del);
      row.appendChild(left);
      row.appendChild(btns);
      container.appendChild(row);
    }
  }

  // ---- SMS, Notifications & UI Tree ----
  // Message Sub-Views (SMS Table | WhatsApp & Social | Call Log | Contacts | Notifications & UI)
  document.querySelectorAll("[data-msg-view]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const view = btn.dataset.msgView;
      document.querySelectorAll("[data-msg-view]").forEach((b) => b.classList.toggle("active", b === btn));
      ["sms", "social", "calls", "contacts", "alerts"].forEach((v) => {
        const p = $(`msgview-${v}`);
        if (p) p.classList.toggle("active", v === view);
      });
      if (view === "social" && state.selectedId) sendCommand("get_social_messages");
      if (view === "calls" && state.selectedId) sendCommand("list_call_log", { limit: 80 });
      if (view === "contacts" && state.selectedId) sendCommand("list_contacts", { limit: 180 });
    });
  });

  $("btn-load-sms").addEventListener("click", () => sendCommand("list_messages", { limit: 100 }));
  $("sms-filter").addEventListener("input", renderSmsList);
  $("sms-select-all").addEventListener("change", (e) => {
    const boxes = $("sms-list").querySelectorAll("input[type='checkbox']");
    boxes.forEach((cb) => {
      cb.checked = e.target.checked;
      if (e.target.checked) state.smsSelectedIds.add(cb.dataset.id);
      else state.smsSelectedIds.delete(cb.dataset.id);
    });
  });

  async function runSmsAction(action, ids = []) {
    if (!state.selectedId) return showToast("Select a device first");
    try {
      const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/sms/action`, {
        method: "POST",
        body: JSON.stringify({ action, ids }),
      });
      showToast(res.detail || `Action ${action} sent`);
      state.smsSelectedIds.clear();
      $("sms-select-all").checked = false;
      setTimeout(() => sendCommand("list_messages", { limit: 100 }), 700);
    } catch (err) {
      showToast(err.message);
    }
  }
  $("btn-sms-mark-read").addEventListener("click", () => {
    const ids = Array.from(state.smsSelectedIds);
    if (!ids.length) return showToast("Select at least one message");
    runSmsAction("mark_read", ids);
  });
  $("btn-sms-mark-all-read").addEventListener("click", () => runSmsAction("mark_all_read"));
  $("btn-sms-delete-sel").addEventListener("click", async () => {
    const ids = Array.from(state.smsSelectedIds);
    if (!ids.length) return showToast("Select at least one message");
    if (!(await askConfirm({ title: "Delete Messages?", message: `Permanently delete ${ids.length} selected SMS message(s)?`, confirmText: "Delete" }))) return;
    runSmsAction("delete", ids);
  });
  $("btn-sms-delete-all").addEventListener("click", async () => {
    if (!(await askConfirm({ title: "Delete ALL SMS?", message: "This will permanently delete ALL SMS messages from your phone.", confirmText: "Delete All" }))) return;
    runSmsAction("delete_all");
  });

  // Social / WhatsApp Messages
  $("btn-load-social").addEventListener("click", () => sendCommand("get_social_messages"));
  $("btn-clear-social").addEventListener("click", () => {
    state.socialCache = [];
    renderSocialMessages();
    sendCommand("clear_social_messages");
  });
  $("social-search").addEventListener("input", renderSocialMessages);
  document.querySelectorAll("[data-social-filter]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.socialFilter = btn.dataset.socialFilter;
      document.querySelectorAll("[data-social-filter]").forEach((b) => b.classList.toggle("active", b === btn));
      renderSocialMessages();
    });
  });

  function renderSocialMessages() {
    const q = $("social-search").value.trim().toLowerCase();
    const container = $("social-list");
    container.replaceChildren();
    $("social-count-pill").textContent = `${state.socialCache.length} synced`;

    const filtered = state.socialCache.filter((m) => {
      const appL = `${m.app || ""} ${m.package || ""}`.toLowerCase();
      if (state.socialFilter === "whatsapp" && !appL.includes("whatsapp")) return false;
      if (state.socialFilter === "telegram" && !appL.includes("telegram")) return false;
      if (state.socialFilter === "instagram" && !appL.includes("instagram")) return false;
      if (state.socialFilter === "other" && (appL.includes("whatsapp") || appL.includes("telegram") || appL.includes("instagram"))) return false;
      return !q || `${m.app} ${m.sender} ${m.group} ${m.text}`.toLowerCase().includes(q);
    });

    if (!filtered.length) {
      const p = document.createElement("p");
      p.className = "muted small";
      p.textContent = state.socialCache.length ? "No social messages match this filter." : "No WhatsApp or social messages captured yet. Ensure Notification Access is enabled.";
      container.appendChild(p);
      return;
    }

    for (const m of filtered) {
      const row = document.createElement("div");
      row.className = "social-row";
      const head = document.createElement("div");
      head.className = "social-head";
      const left = document.createElement("div");
      left.className = "btn-group";
      const appPill = document.createElement("span");
      const aLow = (m.app || "").toLowerCase();
      appPill.className = "pill " + (aLow.includes("whatsapp") ? "social-badge-wa" : aLow.includes("telegram") ? "social-badge-tg" : aLow.includes("instagram") ? "social-badge-ig" : "pill-muted");
      appPill.textContent = m.app || "Social";
      const sender = document.createElement("strong");
      sender.textContent = m.sender || m.group || "Unknown";
      left.appendChild(appPill);
      left.appendChild(sender);
      const time = document.createElement("span");
      time.className = "muted small tabular";
      time.textContent = formatTime(m.post_time);
      head.appendChild(left);
      head.appendChild(time);

      const body = document.createElement("div");
      body.className = "small";
      body.textContent = m.text || "";
      row.appendChild(head);
      row.appendChild(body);
      // Option 4: Smart OTP copy pill
      if (m.otp) {
        const otpBtn = document.createElement("button");
        otpBtn.type = "button";
        otpBtn.className = "otp-btn mt-xs";
        otpBtn.textContent = `Copy OTP: ${m.otp}`;
        otpBtn.addEventListener("click", async () => {
          await navigator.clipboard.writeText(String(m.otp));
          showToast(`Copied OTP ${m.otp}`);
        });
        row.appendChild(otpBtn);
      }
      // Option 4: Direct inline WhatsApp / Social reply via Android RemoteInput
      if (m.can_reply && m.key) {
        const rf = document.createElement("form");
        rf.className = "reply-inline";
        const ri = document.createElement("input");
        ri.type = "text";
        ri.placeholder = "Direct reply…";
        const rb = document.createElement("button");
        rb.type = "submit";
        rb.className = "btn btn-primary btn-sm";
        rb.textContent = "Reply";
        rf.appendChild(ri);
        rf.appendChild(rb);
        rf.addEventListener("submit", (ev) => {
          ev.preventDefault();
          const txt = ri.value.trim();
          if (!txt) return;
          sendCommand("reply_notification", { key: m.key, text: txt });
          ri.value = "";
          showToast(`Reply sent to ${m.sender || m.app}`);
        });
        row.appendChild(rf);
      }
      container.appendChild(row);
    }
  }
  $("send-sms-form").addEventListener("submit", (e) => {
    e.preventDefault();
    const to = $("sms-to").value.trim();
    const message = $("sms-body").value.trim();
    if (!to || !message) return;
    sendCommand("send_sms", { to, message });
    $("sms-body").value = "";
  });

  document.querySelectorAll("[data-sms-read-filter]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.smsReadFilter = btn.dataset.smsReadFilter;
      document.querySelectorAll("[data-sms-read-filter]").forEach((b) => b.classList.toggle("active", b === btn));
      renderSmsList();
    });
  });

  function renderSmsList() {
    const q = $("sms-filter").value.trim().toLowerCase();
    const tbody = $("sms-list");
    tbody.replaceChildren();

    const unreadCount = state.smsCache.filter((m) => m.kind !== "sent" && (m.read === false || m.seen === false)).length;
    $("sms-unread-badge").textContent = `${unreadCount} unread`;
    $("sms-unread-badge").className = "pill " + (unreadCount > 0 ? "pill-connecting" : "pill-online");

    const filtered = state.smsCache.filter((m) => {
      const isUnread = m.kind !== "sent" && (m.read === false || m.seen === false);
      if (state.smsReadFilter === "unread" && !isUnread) return false;
      if (state.smsReadFilter === "read" && isUnread) return false;
      return !q || `${m.address} ${m.contact} ${m.body}`.toLowerCase().includes(q);
    });

    if (!filtered.length) {
      const tr = document.createElement("tr");
      const td = document.createElement("td");
      td.colSpan = 7;
      td.className = "muted table-empty";
      td.textContent = state.smsCache.length ? "No messages match this filter." : "No messages loaded yet. Click Load SMS.";
      tr.appendChild(td);
      tbody.appendChild(tr);
      return;
    }

    for (const m of filtered) {
      const isUnread = m.kind !== "sent" && (m.read === false || m.seen === false);
      const tr = document.createElement("tr");
      if (isUnread) tr.className = "is-unread";

      const tdCheck = document.createElement("td");
      const cb = document.createElement("input");
      cb.type = "checkbox";
      cb.dataset.id = String(m.id || "");
      cb.checked = state.smsSelectedIds.has(cb.dataset.id);
      cb.addEventListener("click", (e) => {
        e.stopPropagation();
        if (cb.checked) state.smsSelectedIds.add(cb.dataset.id);
        else state.smsSelectedIds.delete(cb.dataset.id);
      });
      tdCheck.appendChild(cb);

      const tdStatus = document.createElement("td");
      const pill = document.createElement("span");
      if (m.kind === "sent") {
        pill.className = "pill pill-muted";
        pill.textContent = "Sent";
      } else if (isUnread) {
        pill.className = "pill pill-connecting";
        pill.textContent = "Unread";
      } else {
        pill.className = "pill pill-online";
        pill.textContent = "Seen";
      }
      tdStatus.appendChild(pill);

      const tdSender = document.createElement("td");
      const senderStrong = document.createElement("strong");
      senderStrong.textContent = m.contact || m.address || "Unknown";
      tdSender.appendChild(senderStrong);
      if (m.contact && m.address) {
        const numDiv = document.createElement("div");
        numDiv.className = "muted small tabular";
        numDiv.textContent = m.address;
        tdSender.appendChild(numDiv);
      }

      const tdBody = document.createElement("td");
      tdBody.className = "sms-body-cell";
      tdBody.textContent = m.body || "";

      const tdType = document.createElement("td");
      tdType.className = "muted small";
      tdType.textContent = m.kind === "sent" ? "Outgoing" : "Inbox";

      const tdTime = document.createElement("td");
      tdTime.className = "muted small tabular";
      tdTime.textContent = formatTime(m.date);

      const tdAct = document.createElement("td");
      const replyBtn = document.createElement("button");
      replyBtn.type = "button";
      replyBtn.className = "btn btn-secondary btn-sm";
      replyBtn.textContent = "Reply";
      replyBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        $("sms-to").value = m.address || "";
        $("sms-body").focus();
      });
      tdAct.appendChild(replyBtn);

      tr.appendChild(tdCheck);
      tr.appendChild(tdStatus);
      tr.appendChild(tdSender);
      tr.appendChild(tdBody);
      tr.appendChild(tdType);
      tr.appendChild(tdTime);
      tr.appendChild(tdAct);
      tr.addEventListener("click", () => { $("sms-to").value = m.address || ""; });
      tbody.appendChild(tr);
    }
  }

  function renderUiTree(nodes) {
    const container = $("ui-tree-list"); container.replaceChildren();
    if (!nodes.length) {
      const p = document.createElement("p"); p.className = "muted small"; p.textContent = "No UI nodes captured yet.";
      container.appendChild(p); return;
    }
    for (const n of nodes.slice(0, 120)) {
      const row = document.createElement("div"); row.className = "list-row";
      const left = document.createElement("div");
      const t = document.createElement("strong"); t.textContent = n.text || n.desc || n.view_id || n.cls || "Node";
      const s = document.createElement("div"); s.className = "muted small";
      s.textContent = `${n.cls || ""} • (${Math.round((n.nx || 0) * 100)}%, ${Math.round((n.ny || 0) * 100)}%)`;
      left.appendChild(t); left.appendChild(s);
      const btn = document.createElement("button"); btn.type = "button"; btn.className = "btn btn-secondary btn-sm"; btn.textContent = "Tap";
      btn.addEventListener("click", () => sendCommand("tap", { x: n.nx, y: n.ny }));
      row.appendChild(left); row.appendChild(btn); container.appendChild(row);
    }
  }

  function renderNotifications(items) {
    const container = $("notifications-list"); container.replaceChildren();
    if (!items.length) {
      const p = document.createElement("p"); p.className = "muted small"; p.textContent = "No active notifications.";
      container.appendChild(p); return;
    }
    for (const n of items) {
      const row = document.createElement("div"); row.className = "list-row";
      const left = document.createElement("div");
      const t = document.createElement("strong"); t.textContent = `${n.app || n.package}: ${n.title || "(no title)"}`;
      const b = document.createElement("div"); b.className = "muted small"; b.textContent = n.text || "";
      left.appendChild(t); left.appendChild(b); row.appendChild(left); container.appendChild(row);
    }
  }

  $("btn-get-notifs").addEventListener("click", () => sendCommand("get_notifications"));
  $("btn-clear-notifs").addEventListener("click", () => sendCommand("clear_notifications"));

  // ---- MDM & Logs ----
  $("mdm-hide-app-form").addEventListener("submit", (e) => {
    e.preventDefault();
    const pkg = $("mdm-pkg-input").value.trim();
    if (pkg) sendCommand("mdm_hide_app", { package: pkg, hidden: true });
  });
  $("btn-mdm-unhide").addEventListener("click", () => {
    const pkg = $("mdm-pkg-input").value.trim();
    if (pkg) sendCommand("mdm_hide_app", { package: pkg, hidden: false });
  });

  function renderAuditLogs(logs) {
    const container = $("audit-logs-list"); container.replaceChildren();
    for (const log of logs) {
      const row = document.createElement("div"); row.className = "list-row";
      const l = document.createElement("div"); l.textContent = `${log.action} (${log.status})`;
      const r = document.createElement("span"); r.className = "muted small tabular"; r.textContent = formatTime(log.created_at);
      row.appendChild(l); row.appendChild(r); container.appendChild(row);
    }
  }
  $("btn-refresh-logs").addEventListener("click", async () => {
    if (!state.selectedId) return;
    const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/logs?limit=40`);
    renderAuditLogs(res.logs || []);
  });

  // ---- Rename & Unpair ----
  $("btn-rename-device").addEventListener("click", async () => {
    if (!state.selectedId) return;
    const dev = state.devices.find((d) => d.id === state.selectedId);
    const next = prompt("New device name:", dev ? dev.name : "");
    if (!next || !next.trim()) return;
    await api(`/api/devices/${encodeURIComponent(state.selectedId)}`, { method: "PATCH", body: JSON.stringify({ name: next.trim() }) });
    await refreshDevices();
  });
  $("btn-unpair-device").addEventListener("click", async () => {
    if (!state.selectedId || !(await askConfirm({ title: "Unpair Device?", message: "Unpair this device and revoke its access token?", confirmText: "Unpair" }))) return;
    await api(`/api/devices/${encodeURIComponent(state.selectedId)}`, { method: "DELETE" });
    state.selectedId = "";
    await refreshDevices();
  });

  // ---- Dedicated Settings, Creator Info, Changelog & Logs Page ----
  async function loadSettingsPage() {
    try {
      const [settings, info] = await Promise.all([api("/api/settings"), api("/api/app/info")]);
      $("setting-public-url").value = settings.public_url || "";
      $("setting-tunnel-token").value = settings.cloudflare_tunnel_token || "";
      $("setting-auto-tunnel").checked = settings.auto_tunnel !== false;
      $("setting-loc-interval").value = settings.location_interval_sec || 10;
      if ($("setting-save-dir")) $("setting-save-dir").value = settings.save_dir || "";
      if ($("setting-save-subdirs")) $("setting-save-subdirs").checked = settings.save_subdir_by_type !== false;
      const effUrl = settings.effective_url || "";
      const isTsUrl = /^https?:\/\/100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\./.test(effUrl);
      const urlLbl = $("settings-effective-url-label");
      if (urlLbl) urlLbl.textContent = isTsUrl ? "Private Mesh URL:" : "Active Public URL:";
      $("settings-effective-url").textContent = effUrl || "--";
      const t = settings.tunnel || {};
      $("settings-tunnel-state").textContent = isTsUrl ? "Active (Tailscale Private)" : (t.public_url ? `Active (${t.mode})` : t.running ? "Connecting..." : (t.error || "Stopped"));
      const ul = $("settings-local-urls"); ul.replaceChildren();
      for (const u of settings.local_urls || []) {
        const li = document.createElement("li"); li.textContent = u; ul.appendChild(li);
      }

      $("about-version-badge").textContent = `Version ${info.version}`;
      $("about-adb-badge").textContent = info.adb_available ? "ADB Ready" : "ADB Not Found";
      $("about-adb-badge").className = "pill " + (info.adb_available ? "pill-online" : "pill-muted");

      const cl = $("changelog-list"); cl.replaceChildren();
      (info.changelog || []).forEach((rel, idx) => {
        const item = document.createElement("div");
        item.className = "changelog-item expand-card" + (idx === 0 ? " is-open" : "");
        const head = document.createElement("div");
        head.className = "expand-head";
        const title = document.createElement("strong");
        title.textContent = `v${rel.version} — ${rel.title}`;
        const right = document.createElement("div");
        right.className = "btn-group";
        const dt = document.createElement("span");
        dt.className = "muted small tabular";
        dt.textContent = rel.date;
        const chev = document.createElement("span");
        chev.className = "expand-chev";
        chev.textContent = "▾";
        right.appendChild(dt);
        right.appendChild(chev);
        head.appendChild(title);
        head.appendChild(right);

        const body = document.createElement("div");
        body.className = "expand-body";
        const inner = document.createElement("div");
        inner.className = "expand-inner";
        const list = document.createElement("ul");
        for (const entry of rel.items || []) {
          const li = document.createElement("li"); li.textContent = entry; list.appendChild(li);
        }
        inner.appendChild(list);
        body.appendChild(inner);
        item.appendChild(head);
        item.appendChild(body);
        item.addEventListener("click", () => item.classList.toggle("is-open"));
        cl.appendChild(item);
      });

      $("server-log-viewer").textContent = (info.logs || []).join("\n") || "No logs recorded yet.";
      renderTsnetBox(settings.tsnet || {}, settings.tsnet_hostname || "argo-pc");
    } catch (err) {
      showToast(err.message);
    }
  }

  let tsnetPollTimer = null;
  function renderTsnetBox(ts, hostDefault) {
    const pill = $("tsnet-status-pill");
    const info = $("tsnet-info-line");
    const link = $("tsnet-auth-link");
    const hn = $("tsnet-hostname-input");
    if (hn && !hn.matches(":focus") && hostDefault) hn.value = hostDefault;
    if (!pill || !info) return;
    if (!ts.available) {
      pill.textContent = "Binary Missing"; pill.className = "pill pill-muted";
      info.textContent = "argo-tsnet.exe not found in bin/.";
      if (link) link.classList.add("hidden");
      return;
    }
    if (ts.state === "running" && ts.url) {
      pill.textContent = "Running (App-Only)"; pill.className = "pill pill-online";
      info.textContent = `Private IP: ${ts.ip} • ${ts.url}${ts.dns_name ? ` • ${ts.dns_name}` : ""}`;
      if (link) link.classList.add("hidden");
    } else if (ts.state === "auth" && ts.auth_url) {
      pill.textContent = "Sign In Required"; pill.className = "pill pill-connecting";
      info.textContent = "Open the sign-in link to authorize this app-only node.";
      if (link) { link.href = ts.auth_url; link.classList.remove("hidden"); }
    } else if (ts.state === "starting") {
      pill.textContent = "Starting…"; pill.className = "pill pill-connecting";
      info.textContent = "Starting embedded userspace Tailscale node…";
      if (link) link.classList.add("hidden");
    } else if (ts.state === "error") {
      pill.textContent = "Error"; pill.className = "pill pill-offline";
      info.textContent = ts.error || "Failed to start embedded Tailscale";
      if (link) link.classList.add("hidden");
    } else {
      pill.textContent = "Stopped"; pill.className = "pill pill-muted";
      info.textContent = "Not running. Click Start Built-In Tailnet to join privately.";
      if (link) link.classList.add("hidden");
    }
  }
  async function pollTsnetOnce() {
    try {
      const ts = await api("/api/tsnet/status");
      renderTsnetBox(ts, ts.hostname);
      refreshTunnelStatus();
      if (ts.state === "running" || ts.state === "stopped" || ts.state === "error") {
        if (tsnetPollTimer) { clearInterval(tsnetPollTimer); tsnetPollTimer = null; }
      }
    } catch {}
  }
  if ($("btn-tsnet-start")) {
    $("btn-tsnet-start").addEventListener("click", async () => {
      try {
        const ts = await api("/api/tsnet/start", {
          method: "POST",
          body: JSON.stringify({
            hostname: $("tsnet-hostname-input")?.value.trim() || "argo-pc",
            auth_key: $("tsnet-authkey-input")?.value.trim() || "",
          }),
        });
        renderTsnetBox(ts, $("tsnet-hostname-input")?.value.trim());
        showToast("Starting embedded Tailnet (app-only)…");
        if (tsnetPollTimer) clearInterval(tsnetPollTimer);
        tsnetPollTimer = setInterval(pollTsnetOnce, 1800);
      } catch (e) { showToast(e.message); }
    });
  }
  if ($("btn-tsnet-stop")) {
    $("btn-tsnet-stop").addEventListener("click", async () => {
      if (tsnetPollTimer) { clearInterval(tsnetPollTimer); tsnetPollTimer = null; }
      try {
        const ts = await api("/api/tsnet/stop", { method: "POST" });
        renderTsnetBox(ts);
        refreshTunnelStatus();
        showToast("Built-in Tailnet stopped");
      } catch (e) { showToast(e.message); }
    });
  }

  $("btn-restart-tunnel").addEventListener("click", async () => {
    await api("/api/tunnel/restart", { method: "POST" });
    showToast("Restarting public tunnel...");
    setTimeout(() => { refreshTunnelStatus(); loadSettingsPage(); }, 2500);
  });
  $("settings-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    await api("/api/settings", {
      method: "PUT",
      body: JSON.stringify({
        public_url: $("setting-public-url").value.trim(),
        cloudflare_tunnel_token: $("setting-tunnel-token").value.trim(),
        auto_tunnel: $("setting-auto-tunnel").checked,
        location_interval_sec: Number($("setting-loc-interval").value || 10),
        save_dir: $("setting-save-dir") ? $("setting-save-dir").value.trim() : "",
        save_subdir_by_type: $("setting-save-subdirs") ? $("setting-save-subdirs").checked : true,
      }),
    });
    showToast("Settings saved & applied");
    setTimeout(() => { refreshTunnelStatus(); loadSettingsPage(); }, 1800);
  });
  if ($("btn-browse-save-dir")) {
    $("btn-browse-save-dir").addEventListener("click", async () => {
      try {
        const res = await api("/api/settings/browse-folder", { method: "POST" });
        if (res.ok && res.save_dir) {
          $("setting-save-dir").value = res.save_dir;
          showToast(`Save folder set: ${res.save_dir}`);
        }
      } catch (e) { showToast(e.message); }
    });
  }
  $("btn-refresh-app-info").addEventListener("click", loadSettingsPage);
  $("btn-refresh-server-log").addEventListener("click", loadSettingsPage);
  $("btn-copy-server-log").addEventListener("click", async () => {
    await navigator.clipboard.writeText($("server-log-viewer").textContent || "");
    showToast("System log copied");
  });

  let lastAdminLinkPayload = "";
  if ($("btn-gen-admin-link")) {
    $("btn-gen-admin-link").addEventListener("click", async () => {
      try {
        const res = await api("/api/admin/pair/create", { method: "POST" });
        lastAdminLinkPayload = res.qr_payload || "";
        $("admin-link-qr-img").src = `data:image/png;base64,${res.qr_base64}`;
        $("admin-link-code").textContent = res.code;
        $("admin-link-url").textContent = res.server_url;
        $("admin-link-result").classList.remove("hidden");
        showToast("Admin link QR & code generated");
      } catch (e) { showToast(e.message); }
    });
  }
  if ($("btn-copy-admin-link")) {
    $("btn-copy-admin-link").addEventListener("click", async () => {
      if (!lastAdminLinkPayload) return;
      await navigator.clipboard.writeText(lastAdminLinkPayload);
      showToast("Admin link data copied");
    });
  }

  // ---- Theme & 120fps Motion Preferences ----
  function syncThemeButton() {
    const t = document.documentElement.getAttribute("data-theme") || "light";
    $("btn-theme-toggle").textContent = t === "light" ? "Switch to Dark" : "Switch to Light";
  }
  $("btn-theme-toggle").addEventListener("click", () => {
    const cur = document.documentElement.getAttribute("data-theme") || "light";
    const next = cur === "light" ? "dark" : "light";
    document.documentElement.setAttribute("data-theme", next);
    try { localStorage.setItem("argo_theme", next); } catch {}
    syncThemeButton();
    if (state.activeTab === "location") renderLocationPanel();
    showToast(`Switched to ${next === "light" ? "Light Expressive" : "Dark Mode"}`);
  });

  // Dynamic Color Palettes
  const savedPalette = localStorage.getItem("argo_palette") || "terracotta";
  document.documentElement.setAttribute("data-palette", savedPalette);
  document.querySelectorAll(".swatch[data-palette]").forEach((btn) => {
    btn.classList.toggle("active", btn.dataset.palette === savedPalette);
    btn.addEventListener("click", () => {
      const p = btn.dataset.palette;
      document.documentElement.setAttribute("data-palette", p);
      try { localStorage.setItem("argo_palette", p); } catch {}
      document.querySelectorAll(".swatch[data-palette]").forEach((b) => b.classList.toggle("active", b === btn));
      showToast(`Theme color: ${btn.title}`);
    });
  });

  // Font Family Selector (Google Sans + others)
  const fontSel = $("setting-font-select");
  if (fontSel) {
    const savedFont = localStorage.getItem("argo_font") || "google-sans";
    document.documentElement.setAttribute("data-font", savedFont);
    fontSel.value = savedFont;
      fontSel.addEventListener("change", () => {
      const f = fontSel.value;
      document.documentElement.setAttribute("data-font", f);
      try { localStorage.setItem("argo_font", f); } catch {}
      showToast(`Font changed to ${fontSel.options[fontSel.selectedIndex].text}`);
    });
  }

  // Font Size Selector
  const fontSizeSel = $("setting-font-size");
  if (fontSizeSel) {
    const savedFs = localStorage.getItem("argo_fontsize") || "md";
    document.documentElement.setAttribute("data-fontsize", savedFs);
    fontSizeSel.value = savedFs;
    fontSizeSel.addEventListener("change", () => {
      const fs = fontSizeSel.value;
      document.documentElement.setAttribute("data-fontsize", fs);
      try { localStorage.setItem("argo_fontsize", fs); } catch {}
      showToast(`Font size: ${fontSizeSel.options[fontSizeSel.selectedIndex].text}`);
    });
  }

  function syncMotionSwitch() {
    $("toggle-smooth-motion").checked = document.documentElement.getAttribute("data-motion") !== "reduced";
  }
  $("toggle-smooth-motion").addEventListener("change", (e) => {
    if (e.target.checked) {
      document.documentElement.removeAttribute("data-motion");
      try { localStorage.setItem("dargo_motion", "full"); } catch {}
      showToast("120fps smooth motion enabled");
    } else {
      document.documentElement.setAttribute("data-motion", "reduced");
      try { localStorage.setItem("dargo_motion", "reduced"); } catch {}
      showToast("Reduced motion enabled");
    }
  });

  // ---- Pair & Broadcast Modals ----
  let lastPairResponse = null;
  async function generatePairing() {
    const res = await api("/api/pairing/create", {
      method: "POST",
      body: JSON.stringify({ device_label: $("pair-device-label").value.trim() }),
    });
    lastPairResponse = res;
    $("pair-qr-img").src = `data:image/png;base64,${res.qr_base64}`;
    $("pair-code-text").textContent = res.code;
    $("pair-server-url").textContent = res.server_url;
    $("pair-result").classList.remove("hidden");
  }
  const openPair = () => {
    $("pair-dialog").showModal();
    generatePairing().catch((e) => showToast(e.message));
  };
  $("btn-open-pair").addEventListener("click", openPair);
  $("btn-empty-pair").addEventListener("click", openPair);
  $("btn-generate-pair").addEventListener("click", () => generatePairing().catch((e) => showToast(e.message)));
  $("btn-copy-pair-url").addEventListener("click", async () => {
    if (lastPairResponse) { await navigator.clipboard.writeText(lastPairResponse.server_url || ""); showToast("Relay URL copied"); }
  });
  $("btn-copy-pair-json").addEventListener("click", async () => {
    if (lastPairResponse) { await navigator.clipboard.writeText(lastPairResponse.qr_payload || ""); showToast("Pair data copied"); }
  });

  $("btn-open-broadcast").addEventListener("click", () => $("broadcast-dialog").showModal());
  document.querySelectorAll("[data-broadcast]").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const ids = state.checkedIds.size > 0 ? Array.from(state.checkedIds) : null;
      const res = await api("/api/devices/broadcast", {
        method: "POST",
        body: JSON.stringify({ device_ids: ids, command: btn.dataset.broadcast, params: {} }),
      });
      $("broadcast-dialog").close();
      showToast(`Broadcast sent to ${res.targets} device(s)`);
    });
  });

  $("btn-refresh-devices").addEventListener("click", refreshDevices);
  $("device-search").addEventListener("input", renderDeviceList);

  // Drag & Drop File Upload
  const dropForm = $("share-file-form");
  ["dragenter", "dragover"].forEach((ev) => dropForm.addEventListener(ev, (e) => { e.preventDefault(); dropForm.classList.add("drag-over"); }));
  ["dragleave", "drop"].forEach((ev) => dropForm.addEventListener(ev, (e) => { e.preventDefault(); dropForm.classList.remove("drag-over"); }));
  dropForm.addEventListener("drop", (e) => {
    const files = e.dataTransfer && e.dataTransfer.files;
    if (files && files.length) {
      $("share-file-input").files = files;
      showToast(`Ready to upload ${files[0].name}`);
    }
  });

  // Backdrop click closes dialogs
  document.querySelectorAll("dialog.modal").forEach((dlg) => {
    dlg.addEventListener("click", (e) => { if (e.target === dlg) dlg.close(); });
  });

  // =========================================================================
  // ARGO v4.0.0 — All 6 Major Upgrades + Persistent Captures + Open Folder
  // =========================================================================
  state.callLogCache = [];
  state.callFilter = "all";
  state.contactsCache = [];
  state.activeCaptureTransferId = "";
  state.camFlashOn = false;
  state.timelineTimer = null;

  // Option 1: Live Camera Viewfinder Controls
  if ($("btn-cam-preview-start")) {
    $("btn-cam-preview-start").addEventListener("click", () => {
      const ch = parseCameraChoice($("photo-camera-select")?.value, "back");
      sendCommand("start_camera_preview", ch);
      $("btn-cam-preview-start").classList.add("hidden");
      $("btn-cam-preview-stop").classList.remove("hidden");
      $("cam-live-wrap").classList.remove("hidden");
    });
  }
  if ($("btn-cam-preview-stop")) {
    $("btn-cam-preview-stop").addEventListener("click", () => {
      sendCommand("stop_camera_preview");
      $("btn-cam-preview-stop").classList.add("hidden");
      $("btn-cam-preview-start").classList.remove("hidden");
      $("cam-live-wrap").classList.add("hidden");
    });
  }
  if ($("cam-zoom-slider")) {
    $("cam-zoom-slider").addEventListener("input", (e) => {
      const z = Number(e.target.value || 1);
      if ($("cam-zoom-val")) $("cam-zoom-val").textContent = `${z.toFixed(1)}×`;
      sendCommand("set_camera_zoom", { zoom: z });
    });
  }
  if ($("btn-cam-flash")) {
    $("btn-cam-flash").addEventListener("click", () => {
      state.camFlashOn = !state.camFlashOn;
      $("btn-cam-flash").textContent = `Flash: ${state.camFlashOn ? "On" : "Off"}`;
      $("btn-cam-flash").classList.toggle("btn-primary", state.camFlashOn);
      sendCommand("set_camera_flash", { on: state.camFlashOn });
    });
  }
  if ($("btn-cam-mirror")) {
    $("btn-cam-mirror").addEventListener("click", () => {
      $("cam-live-img")?.classList.toggle("is-mirrored");
    });
  }

  // Open Save Folder Buttons
  async function openCustomSaveFolder() {
    try {
      const res = await api("/api/settings/open-folder", { method: "POST" });
      showToast(res.ok ? `Opened ${res.path}` : (res.detail || "Could not open folder"));
    } catch (e) { showToast(e.message); }
  }
  if ($("btn-open-save-folder")) $("btn-open-save-folder").addEventListener("click", openCustomSaveFolder);
  if ($("btn-open-save-folder-screen")) $("btn-open-save-folder-screen").addEventListener("click", openCustomSaveFolder);

  // Persistent Recent Captures + Voice Transcript / Note
  async function loadPersistentCaptures() {
    if (!state.selectedId) return;
    try {
      const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/captures?limit=30`);
      const items = res.captures || [];
      if (!items.length) return;
      state.recentCaptures = items.map((c) => ({
        ...c,
        authUrl: `${c.url}?token=${encodeURIComponent(state.token)}`,
        dlUrl: `${c.url}?token=${encodeURIComponent(state.token)}&download=1`,
      }));
      renderRecentCaptures();
    } catch {}
  }

  const _origShowCapture = showCaptureInPlayer;
  showCaptureInPlayer = function (msg, authUrl, dlUrl) {
    state.activeCaptureTransferId = msg.transfer_id || "";
    _origShowCapture(msg, authUrl, dlUrl);
    const tbox = $("audio-transcript-box");
    const ttxt = $("audio-transcript-text");
    const isAudio = String(msg.mime || "").startsWith("audio/") || msg.kind === "audio_capture";
    if (tbox && ttxt) {
      tbox.classList.toggle("hidden", !isAudio);
      if (isAudio) ttxt.value = msg.transcript || "";
    }
  };

  if ($("btn-transcribe-audio")) {
    $("btn-transcribe-audio").addEventListener("click", async () => {
      if (!state.activeCaptureTransferId) return showToast("Play a voice recording first");
      showToast("Transcribing voice recording…");
      try {
        const res = await api(`/api/transfers/${encodeURIComponent(state.activeCaptureTransferId)}/transcribe`, { method: "POST" });
        if (res.ok) {
          $("audio-transcript-text").value = res.transcript || "";
          showToast(`Transcribed (${res.engine})`);
        } else {
          showToast(res.detail || "Transcription unavailable");
        }
      } catch (e) { showToast(e.message); }
    });
  }
  if ($("btn-save-transcript")) {
    $("btn-save-transcript").addEventListener("click", async () => {
      if (!state.activeCaptureTransferId) return;
      const txt = $("audio-transcript-text").value.trim();
      try {
        await api(`/api/transfers/${encodeURIComponent(state.activeCaptureTransferId)}/transcribe`, {
          method: "POST",
          body: JSON.stringify({ transcript: txt }),
        });
        showToast("Voice note saved");
      } catch (e) { showToast(e.message); }
    });
  }

  // Option 2: Global Ctrl+K Command Palette
  const PALETTE_ACTIONS = [
    { label: "Dashboard & Diagnostics", hint: "Tab", run: () => switchTab("control") },
    { label: "Live Walkie-Talkie (Push-to-Talk)", hint: "PTT", run: () => { switchTab("screen"); const el = $("btn-ptt-hold"); if (el) { el.scrollIntoView({ behavior: "smooth", block: "center" }); el.focus(); } } },
    { label: "Screen Mirror, Camera & Recorders", hint: "Tab", run: () => switchTab("screen") },
    { label: "Live GPS Location & Geofences", hint: "Alt+G", run: () => switchTab("location") },
    { label: "Photos, Videos & All Files", hint: "Alt+F", run: () => switchTab("media") },
    { label: "SMS, WhatsApp, Calls & Contacts", hint: "Alt+M", run: () => switchTab("messages") },
    { label: "Permissions Hub", hint: "Tab", run: () => switchTab("mdm") },
    { label: "Device Settings, Storage & APK", hint: "Tab", run: () => switchTab("device-settings") },
    { label: "App Settings, Save Folder & Automations", hint: "Tab", run: () => switchTab("settings") },
    { label: "Lock Phone Screen", hint: "Alt+L", run: () => sendCommand("lock") },
    { label: "Unlock Phone → Home", hint: "Alt+U", run: () => $("btn-unlock-device")?.click() },
    { label: "Free / Clear Phone RAM", hint: "Boost", run: () => $("btn-clear-memory")?.click() },
    { label: "Scan Available Cameras", hint: "Camera", run: () => { switchTab("screen"); sendCommand("list_cameras"); } },
    { label: "Scan Phone Storage", hint: "Storage", run: () => { switchTab("device-settings"); sendCommand("get_storage_stats"); } },
    { label: "Scan Personal Wi-Fi Devices", hint: "Tab", run: () => switchTab("wifi") },
    { label: "Activate Lost-Phone Mode", hint: "Safety", run: () => triggerLostMode() },
    { label: "Open Custom Save Folder", hint: "Explorer", run: () => openCustomSaveFolder() },
    { label: "Stop All Actions (Ring/Torch/Stream)", hint: "Alt+S", run: () => triggerStopAllActions() },
    { label: "End Active Call", hint: "Alt+E", run: () => runSmartAction("end_call", {}) },
    { label: "Toggle Dark / Light Mode", hint: "Theme", run: () => $("btn-theme-toggle")?.click() },
  ];

  function openCmdPalette() {
    const dlg = $("cmd-palette-dialog");
    const inp = $("cmd-palette-input");
    if (!dlg || !inp) return;
    inp.value = "";
    renderCmdPalette("");
    if (!dlg.open) dlg.showModal();
    setTimeout(() => inp.focus(), 20);
  }
  function renderCmdPalette(q) {
    const list = $("cmd-palette-list");
    if (!list) return;
    const ql = String(q || "").trim().toLowerCase();
    list.replaceChildren();
    const hits = PALETTE_ACTIONS.filter((a) => !ql || a.label.toLowerCase().includes(ql) || a.hint.toLowerCase().includes(ql));
    for (const a of hits) {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "cmd-palette-item";
      const sp = document.createElement("span"); sp.textContent = a.label;
      const pill = document.createElement("span"); pill.className = "pill"; pill.textContent = a.hint;
      btn.appendChild(sp); btn.appendChild(pill);
      btn.addEventListener("click", () => { $("cmd-palette-dialog").close(); a.run(); });
      list.appendChild(btn);
    }
  }
  if ($("btn-open-cmd-palette")) $("btn-open-cmd-palette").addEventListener("click", openCmdPalette);
  if ($("cmd-palette-input")) $("cmd-palette-input").addEventListener("input", (e) => renderCmdPalette(e.target.value));

  // Option 2: Smart Automations CRUD
  async function loadAutomations() {
    const list = $("automations-list");
    if (!list) return;
    try {
      const res = await api("/api/automations");
      const rules = res.automations || [];
      list.replaceChildren();
      for (const r of rules) {
        const row = document.createElement("div");
        row.className = "list-row";
        const info = document.createElement("div");
        const st = document.createElement("strong"); st.textContent = r.name;
        const sub = document.createElement("div"); sub.className = "muted small";
        sub.textContent = `IF battery ≤ ${r.trigger_value}% → ${r.action_type}`;
        info.appendChild(st); info.appendChild(sub);
        const right = document.createElement("div"); right.className = "btn-group";
        const sw = document.createElement("input"); sw.type = "checkbox"; sw.className = "ios-switch"; sw.checked = Boolean(r.enabled);
        sw.addEventListener("change", () => api(`/api/automations/${r.id}`, { method: "PUT", body: JSON.stringify({ enabled: sw.checked ? 1 : 0 }) }));
        const del = document.createElement("button"); del.type = "button"; del.className = "btn btn-ghost btn-sm"; del.textContent = "✕";
        del.addEventListener("click", async () => { await api(`/api/automations/${r.id}`, { method: "DELETE" }); loadAutomations(); });
        right.appendChild(sw); right.appendChild(del);
        row.appendChild(info); row.appendChild(right);
        list.appendChild(row);
      }
    } catch {}
  }
  if ($("automation-form")) {
    $("automation-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      await api("/api/automations", {
        method: "POST",
        body: JSON.stringify({
          name: $("auto-name").value.trim(),
          trigger_type: $("auto-trigger").value,
          trigger_value: $("auto-value").value,
          action_type: $("auto-action").value,
        }),
      });
      $("auto-name").value = "";
      showToast("Automation rule added");
      loadAutomations();
    });
  }

  // Option 3: Full-Window Drag-and-Drop File/APK Push
  let dragDepth = 0;
  document.addEventListener("dragenter", (e) => {
    if (!e.dataTransfer?.types?.includes("Files")) return;
    dragDepth++;
    $("drag-drop-overlay")?.classList.remove("hidden");
  });
  document.addEventListener("dragleave", () => {
    dragDepth = Math.max(0, dragDepth - 1);
    if (dragDepth === 0) $("drag-drop-overlay")?.classList.add("hidden");
  });
  document.addEventListener("dragover", (e) => { if (e.dataTransfer?.types?.includes("Files")) e.preventDefault(); });
  document.addEventListener("drop", async (e) => {
    if (!e.dataTransfer?.files?.length) return;
    e.preventDefault();
    dragDepth = 0;
    $("drag-drop-overlay")?.classList.add("hidden");
    const file = e.dataTransfer.files[0];
    const fd = new FormData();
    fd.append("file", file);
    if (state.selectedId) fd.append("device_ids", state.selectedId);
    showToast(`Sending ${file.name} to device…`);
    try {
      const res = await fetch("/api/devices/broadcast-file", {
        method: "POST",
        headers: { Authorization: `Bearer ${state.token}` },
        body: fd,
      });
      const data = await res.json();
      showToast(data.ok ? `Sent ${data.filename} (${data.sent}/${data.total} device)` : "Upload failed");
    } catch (err) { showToast(err.message); }
  });

  // Option 4: Call Log & Contacts Dialer
  document.querySelectorAll("[data-call-filter]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.callFilter = btn.dataset.callFilter;
      document.querySelectorAll("[data-call-filter]").forEach((b) => b.classList.toggle("active", b === btn));
      renderCallLog();
    });
  });
  if ($("btn-load-calls")) $("btn-load-calls").addEventListener("click", () => sendCommand("list_call_log", { limit: 80 }));
  function renderCallLog() {
    const list = $("call-log-list");
    if (!list) return;
    list.replaceChildren();
    const rows = state.callLogCache.filter((c) => state.callFilter === "all" || c.type === state.callFilter);
    if (!rows.length) { list.innerHTML = '<p class="muted small">No call log entries found.</p>'; return; }
    for (const c of rows) {
      const row = document.createElement("div"); row.className = "list-row";
      const left = document.createElement("div");
      const name = document.createElement("strong"); name.textContent = c.name || c.number || "Unknown";
      const sub = document.createElement("div"); sub.className = "muted small tabular";
      sub.textContent = `${c.type.toUpperCase()} • ${c.number} • ${c.duration_sec}s • ${formatTime(c.date)}`;
      left.appendChild(name); left.appendChild(sub);
      const btn = document.createElement("button"); btn.type = "button"; btn.className = "btn btn-primary btn-sm"; btn.textContent = "Call";
      btn.addEventListener("click", () => runSmartAction("dial", { number: c.number }));
      row.appendChild(left); row.appendChild(btn);
      list.appendChild(row);
    }
  }
  if ($("btn-load-contacts")) $("btn-load-contacts").addEventListener("click", () => sendCommand("list_contacts", { limit: 180 }));
  if ($("contacts-filter")) $("contacts-filter").addEventListener("input", renderContacts);
  function renderContacts() {
    const list = $("contacts-list");
    if (!list) return;
    const q = ($("contacts-filter")?.value || "").trim().toLowerCase();
    list.replaceChildren();
    const rows = state.contactsCache.filter((c) => !q || `${c.name} ${c.number}`.toLowerCase().includes(q));
    if (!rows.length) { list.innerHTML = '<p class="muted small">No matching contacts.</p>'; return; }
    for (const c of rows) {
      const row = document.createElement("div"); row.className = "list-row";
      const left = document.createElement("div");
      const n = document.createElement("strong"); n.textContent = c.name;
      const num = document.createElement("div"); num.className = "muted small tabular"; num.textContent = c.number;
      left.appendChild(n); left.appendChild(num);
      const acts = document.createElement("div"); acts.className = "btn-group";
      const cb = document.createElement("button"); cb.type = "button"; cb.className = "btn btn-primary btn-sm"; cb.textContent = "Call";
      cb.addEventListener("click", () => runSmartAction("dial", { number: c.number }));
      acts.appendChild(cb);
      row.appendChild(left); row.appendChild(acts);
      list.appendChild(row);
    }
  }
  if ($("btn-export-contacts")) {
    $("btn-export-contacts").addEventListener("click", async () => {
      if (!state.selectedId || !state.contactsCache.length) return showToast("Load contacts first");
      const r = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/export-data`, {
        method: "POST", body: JSON.stringify({ kind: "contacts", items: state.contactsCache }),
      });
      showToast(`Exported ${r.count} contacts → ${r.saved_path}`);
    });
  }
  if ($("btn-export-sms-json")) {
    $("btn-export-sms-json").addEventListener("click", async () => {
      if (!state.selectedId || !state.smsCache.length) return showToast("Load SMS first");
      const r = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/export-data`, {
        method: "POST", body: JSON.stringify({ kind: "sms", items: state.smsCache }),
      });
      showToast(`Exported ${r.count} SMS → ${r.saved_path}`);
    });
  }

  // Option 5: Timeline Playback Scrubber, Geofences & Lost Mode
  function syncTimelineBounds() {
    const sl = $("timeline-slider");
    const pts = state.locationsCache || [];
    if (!sl) return;
    sl.max = String(Math.max(0, pts.length - 1));
    sl.value = "0";
  }
  if ($("timeline-slider")) {
    $("timeline-slider").addEventListener("input", (e) => {
      const idx = Number(e.target.value || 0);
      const pts = state.locationsCache || [];
      if (!pts[idx]) return;
      const pt = pts[idx];
      if ($("timeline-label")) $("timeline-label").textContent = formatTime(pt.recorded_at);
      drawTrailCanvas(pts.slice(idx));
    });
  }
  if ($("btn-timeline-play")) {
    $("btn-timeline-play").addEventListener("click", () => {
      const sl = $("timeline-slider");
      const pts = state.locationsCache || [];
      if (!pts.length) return showToast("No location history yet");
      if (state.timelineTimer) {
        clearInterval(state.timelineTimer); state.timelineTimer = null;
        $("btn-timeline-play").textContent = "▶ Play Route"; return;
      }
      let idx = pts.length - 1;
      $("btn-timeline-play").textContent = "⏸ Pause";
      state.timelineTimer = setInterval(() => {
        if (idx < 0) {
          clearInterval(state.timelineTimer); state.timelineTimer = null;
          $("btn-timeline-play").textContent = "▶ Play Route"; return;
        }
        sl.value = String(idx);
        if ($("timeline-label")) $("timeline-label").textContent = formatTime(pts[idx].recorded_at);
        drawTrailCanvas(pts.slice(idx));
        idx--;
      }, 420);
    });
  }

  async function loadGeofences() {
    const list = $("geofence-list");
    if (!list || !state.selectedId) return;
    try {
      const res = await api(`/api/geofences?device_id=${encodeURIComponent(state.selectedId)}`);
      list.replaceChildren();
      for (const gf of res.geofences || []) {
        const row = document.createElement("div"); row.className = "list-row";
        const info = document.createElement("div");
        const nm = document.createElement("strong"); nm.textContent = gf.name;
        const sub = document.createElement("div"); sub.className = "muted small tabular";
        sub.textContent = `${Math.round(gf.radius_m)}m • ${gf.last_state}`;
        info.appendChild(nm); info.appendChild(sub);
        const del = document.createElement("button"); del.type = "button"; del.className = "btn btn-ghost btn-sm"; del.textContent = "✕";
        del.addEventListener("click", async () => { await api(`/api/geofences/${gf.id}`, { method: "DELETE" }); loadGeofences(); });
        row.appendChild(info); row.appendChild(del);
        list.appendChild(row);
      }
    } catch {}
  }
  if ($("btn-add-geofence")) {
    $("btn-add-geofence").addEventListener("click", async () => {
      const latest = (state.locationsCache && state.locationsCache[0]);
      if (!state.selectedId || !latest) return showToast("Get a GPS fix first");
      const name = prompt("Geofence zone name (e.g. Home, Office):", "Home");
      if (!name) return;
      const radius = Number(prompt("Radius in meters:", "250") || 250);
      await api("/api/geofences", {
        method: "POST",
        body: JSON.stringify({ device_id: state.selectedId, name, lat: latest.lat, lon: latest.lon, radius_m: radius }),
      });
      showToast(`Geofence "${name}" added`);
      loadGeofences();
    });
  }
  async function triggerLostMode() {
    if (!state.selectedId) return showToast("Select a device first");
    if (!(await askConfirm({ title: "Activate Lost Mode?", message: "Locks phone, forces 1s high-accuracy GPS, sounds max siren, and snaps a front selfie.", confirmText: "Activate" }))) return;
    const r = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/lost-mode`, { method: "POST" });
    showToast(r.detail || "Lost Mode activated");
  }
  if ($("btn-activate-lost-mode")) $("btn-activate-lost-mode").addEventListener("click", triggerLostMode);

  // Option 6: Real 24h Battery Curve + Storage Analyzer
  async function loadBatteryHistoryCurve() {
    if (!state.selectedId) return;
    const line = $("bat-history-line");
    const area = $("bat-history-area");
    if (!line || !area) return;
    try {
      const res = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/battery-history?hours=24`);
      const pts = res.points || [];
      if (pts.length < 2) return;
      const w = 220, h = 42;
      const coords = pts.map((p, i) => {
        const x = (i / (pts.length - 1)) * w;
        const y = h - Math.max(0, Math.min(100, p.battery)) / 100 * (h - 6) - 3;
        return `${x.toFixed(1)},${y.toFixed(1)}`;
      });
      const dLine = "M" + coords.join(" L");
      line.setAttribute("d", dLine);
      area.setAttribute("d", `${dLine} L${w},46 L0,46 Z`);
    } catch {}
  }

  if ($("btn-scan-storage")) {
    $("btn-scan-storage").addEventListener("click", () => {
      sendCommand("get_storage_stats");
      showToast("Analyzing phone storage…");
    });
  }
  function renderStorageStats(st) {
    const total = Number(st.total_bytes || 1);
    const bar = $("storage-bar");
    const legend = $("storage-legend");
    const large = $("storage-largest-list");
    const pct = (b) => Math.max(1, (Number(b || 0) / total) * 100).toFixed(1) + "%";
    if (bar) {
      bar.querySelector(".sb-photos").style.width = pct(st.photos_bytes);
      bar.querySelector(".sb-videos").style.width = pct(st.videos_bytes);
      bar.querySelector(".sb-wa").style.width = pct(st.whatsapp_bytes);
      bar.querySelector(".sb-dl").style.width = pct(st.downloads_bytes);
      bar.querySelector(".sb-audio").style.width = pct(st.audio_bytes);
    }
    if (legend) {
      legend.replaceChildren();
      [
        ["Photos", st.photos_bytes], ["Videos", st.videos_bytes],
        ["WhatsApp", st.whatsapp_bytes], ["Downloads", st.downloads_bytes],
        ["Audio", st.audio_bytes], ["Free", st.free_bytes],
      ].forEach(([lbl, val]) => {
        const c = document.createElement("span");
        c.className = "camera-chip";
        c.textContent = `${lbl}: ${formatSize(val || 0)}`;
        legend.appendChild(c);
      });
    }
    if (large) {
      large.replaceChildren();
      for (const f of st.largest_files || []) {
        const row = document.createElement("div"); row.className = "list-row";
        const left = document.createElement("div");
        const nm = document.createElement("strong"); nm.textContent = f.name;
        const sub = document.createElement("div"); sub.className = "muted small tabular"; sub.textContent = formatSize(f.size);
        left.appendChild(nm); left.appendChild(sub);
        const btn = document.createElement("button"); btn.type = "button"; btn.className = "btn btn-secondary btn-sm"; btn.textContent = "Pull to PC";
        btn.addEventListener("click", () => sendCommand("upload_file_to_pc", { path: f.path, kind: "file_download" }));
        row.appendChild(left); row.appendChild(btn);
        large.appendChild(row);
      }
    }
  }

  // Quick Keyboard Shortcuts (Ctrl+K Palette + Alt + Key)
  document.addEventListener("keydown", (e) => {
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "k") {
      e.preventDefault();
      openCmdPalette();
      return;
    }
    if (!e.altKey || ["INPUT", "TEXTAREA", "SELECT"].includes((document.activeElement || {}).tagName)) return;
    const k = e.key.toLowerCase();
    if (k === "l") { e.preventDefault(); sendCommand("lock"); }
    else if (k === "u") { e.preventDefault(); $("btn-unlock-device").click(); }
    else if (k === "e") { e.preventDefault(); runSmartAction("end_call", {}); }
    else if (k === "s") { e.preventDefault(); triggerStopAllActions(); }
    else if (k === "g") { e.preventDefault(); switchTab("location"); }
    else if (k === "m") { e.preventDefault(); switchTab("messages"); }
    else if (k === "f") { e.preventDefault(); switchTab("media"); }
  });

  // ---- Interactive 3x3 Draw-Once Pattern Lock Pad ----
  let patternSeq = [];
  let patternDrawing = false;
  let patternPointer = null;

  document.querySelectorAll("[data-unlock-mode]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const mode = btn.dataset.unlockMode;
      document.querySelectorAll("[data-unlock-mode]").forEach((b) => b.classList.toggle("active", b === btn));
      $("passcode-form")?.classList.toggle("hidden", mode !== "pin");
      $("pattern-unlock-panel")?.classList.toggle("hidden", mode !== "pattern");
      if (mode === "pattern") drawPatternCanvas();
    });
  });

  function getPatternDotCenters(canvas) {
    const w = canvas.width, h = canvas.height;
    const pts = [];
    for (let r = 0; r < 3; r++) {
      for (let c = 0; c < 3; c++) {
        pts.push({ id: r * 3 + c + 1, x: (w / 3) * (c + 0.5), y: (h / 3) * (r + 0.5) });
      }
    }
    return pts;
  }

  function drawPatternCanvas() {
    const canvas = $("pattern-canvas");
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    const dark = document.documentElement.getAttribute("data-theme") === "dark";
    const dots = getPatternDotCenters(canvas);
    ctx.clearRect(0, 0, canvas.width, canvas.height);

    // Connecting lines
    if (patternSeq.length > 0) {
      ctx.strokeStyle = "#d46b43";
      ctx.lineWidth = 4;
      ctx.lineCap = "round";
      ctx.lineJoin = "round";
      ctx.beginPath();
      patternSeq.forEach((id, idx) => {
        const pt = dots[id - 1];
        if (idx === 0) ctx.moveTo(pt.x, pt.y);
        else ctx.lineTo(pt.x, pt.y);
      });
      if (patternDrawing && patternPointer) {
        ctx.lineTo(patternPointer.x, patternPointer.y);
      }
      ctx.stroke();
    }

    // 3x3 Dots
    dots.forEach((d) => {
      const selIdx = patternSeq.indexOf(d.id);
      const selected = selIdx >= 0;
      if (selected) {
        ctx.fillStyle = "rgba(212, 107, 67, 0.22)";
        ctx.beginPath(); ctx.arc(d.x, d.y, 18, 0, Math.PI * 2); ctx.fill();
      }
      ctx.fillStyle = selected ? "#d46b43" : (dark ? "#5c5951" : "#cfc9bc");
      ctx.beginPath(); ctx.arc(d.x, d.y, selected ? 7.5 : 6, 0, Math.PI * 2); ctx.fill();
      if (selected) {
        ctx.fillStyle = "#fff";
        ctx.font = "700 9px system-ui, sans-serif";
        ctx.textAlign = "center";
        ctx.textBaseline = "middle";
        ctx.fillText(String(selIdx + 1), d.x, d.y);
      }
    });

    const lbl = $("pattern-seq-label");
    if (lbl) {
      lbl.textContent = patternSeq.length
        ? `Pattern: ${patternSeq.join(" → ")} (${patternSeq.length} dots)`
        : "Draw pattern (min 4 dots)";
    }
  }

  function pointerToCanvasPos(canvas, e) {
    const r = canvas.getBoundingClientRect();
    return { x: ((e.clientX - r.left) / r.width) * canvas.width, y: ((e.clientY - r.top) / r.height) * canvas.height };
  }
  function hitPatternDot(canvas, pos) {
    for (const d of getPatternDotCenters(canvas)) {
      if (Math.hypot(pos.x - d.x, pos.y - d.y) <= 26) return d.id;
    }
    return 0;
  }

  const patCanvas = $("pattern-canvas");
  if (patCanvas) {
    patCanvas.addEventListener("pointerdown", (e) => {
      e.preventDefault();
      patCanvas.setPointerCapture(e.pointerId);
      patternDrawing = true;
      patternSeq = [];
      patternPointer = pointerToCanvasPos(patCanvas, e);
      const hit = hitPatternDot(patCanvas, patternPointer);
      if (hit) patternSeq.push(hit);
      drawPatternCanvas();
    });
    patCanvas.addEventListener("pointermove", (e) => {
      if (!patternDrawing) return;
      patternPointer = pointerToCanvasPos(patCanvas, e);
      const hit = hitPatternDot(patCanvas, patternPointer);
      if (hit && !patternSeq.includes(hit)) patternSeq.push(hit);
      drawPatternCanvas();
    });
    const endDraw = () => { patternDrawing = false; patternPointer = null; drawPatternCanvas(); };
    patCanvas.addEventListener("pointerup", endDraw);
    patCanvas.addEventListener("pointercancel", endDraw);
    drawPatternCanvas();
  }

  if ($("btn-pattern-clear")) {
    $("btn-pattern-clear").addEventListener("click", () => {
      patternSeq = []; patternDrawing = false; patternPointer = null; drawPatternCanvas();
    });
  }
  if ($("btn-pattern-save")) {
    $("btn-pattern-save").addEventListener("click", async () => {
      if (!state.selectedId) return showToast("Select a device first");
      if (patternSeq.length < 4) return showToast("Connect at least 4 dots to save pattern");
      const code = `pattern:${patternSeq.join("-")}`;
      try {
        await api(`/api/devices/${encodeURIComponent(state.selectedId)}/passcode`, {
          method: "PUT",
          body: JSON.stringify({ passcode: code }),
        });
        const dev = state.devices.find((d) => d.id === state.selectedId);
        if (dev) dev.has_passcode = true;
        const pill = $("passcode-status-pill");
        if (pill) { pill.textContent = "Saved (Pattern)"; pill.className = "pill pill-online"; }
        showToast("Pattern saved locally — click Unlock Now anytime!");
      } catch (e) { showToast(e.message); }
    });
  }
  if ($("btn-pattern-unlock")) {
    $("btn-pattern-unlock").addEventListener("click", async () => {
      if (!state.selectedId) return showToast("Select a device first");
      try {
        const body = patternSeq.length >= 4 ? { passcode: `pattern:${patternSeq.join("-")}` } : {};
        const r = await api(`/api/devices/${encodeURIComponent(state.selectedId)}/unlock`, {
          method: "POST",
          body: JSON.stringify(body),
        });
        showToast(r.detail || "Pattern unlock sent");
      } catch (e) { showToast(e.message); }
    });
  }

  // ---- Connected ADB Devices: 1-Click Install Agent & Silent Permissions ----
  async function loadConnectedAdbDevices() {
    const list = $("adb-devices-list");
    const pill = $("adb-devices-pill");
    if (!list) return;
    try {
      const res = await api("/api/network/adb-devices");
      const devs = res.devices || [];
      if (pill) {
        pill.textContent = devs.length ? `${devs.length} ADB Ready` : "No ADB Device";
        pill.className = "pill " + (devs.length ? "pill-online" : "pill-muted");
      }
      list.replaceChildren();
      if (!devs.length) {
        list.innerHTML = '<p class="muted small">No ADB devices connected yet. Use <strong>ADB Connect</strong> or <strong>Pair Wi-Fi</strong> below (or plug in USB).</p>';
        return;
      }
      for (const d of devs) {
        const row = document.createElement("div");
        row.className = "list-row";
        const left = document.createElement("div");
        left.style.minWidth = "0";
        const title = document.createElement("strong");
        title.textContent = d.model || d.serial;
        title.style.display = "block";
        const sub = document.createElement("span");
        sub.className = "muted small tabular";
        const bits = [
          d.serial,
          d.android_version ? `Android ${d.android_version}` : "",
          d.battery ? `${d.battery}%` : "",
          d.ip ? d.ip : "",
          d.agent_installed ? "Agent Installed" : "Agent Missing",
        ].filter(Boolean);
        sub.textContent = bits.join(" • ");
        left.appendChild(title);
        left.appendChild(sub);

        const acts = document.createElement("div");
        acts.className = "btn-group";
        const deployBtn = document.createElement("button");
        deployBtn.type = "button";
        deployBtn.className = "btn btn-primary btn-sm";
        deployBtn.textContent = d.agent_installed ? "Reinstall + Permissions" : "1-Click Install + Permissions";
        deployBtn.addEventListener("click", async () => {
          deployBtn.disabled = true;
          deployBtn.textContent = "Deploying…";
          showToast(`Installing Argo & pushing silent permissions to ${d.model}…`);
          try {
            const r = await api("/api/network/adb-deploy-agent", {
              method: "POST",
              body: JSON.stringify({ serial: d.serial, install_apk: true }),
            });
            showToast(r.detail || (r.ok ? "Deployed!" : "Failed"));
            loadConnectedAdbDevices();
          } catch (e) { showToast(e.message); }
          finally { deployBtn.disabled = false; deployBtn.textContent = d.agent_installed ? "Reinstall + Permissions" : "1-Click Install + Permissions"; }
        });
        const permOnlyBtn = document.createElement("button");
        permOnlyBtn.type = "button";
        permOnlyBtn.className = "btn btn-secondary btn-sm";
        permOnlyBtn.textContent = "Silent Permissions";
        permOnlyBtn.addEventListener("click", async () => {
          showToast(`Pushing silent permissions to ${d.model}…`);
          try {
            const r = await api("/api/network/adb-deploy-agent", {
              method: "POST",
              body: JSON.stringify({ serial: d.serial, install_apk: false }),
            });
            showToast(r.detail || "Permissions pushed");
          } catch (e) { showToast(e.message); }
        });
        acts.appendChild(deployBtn);
        acts.appendChild(permOnlyBtn);
        row.appendChild(left);
        row.appendChild(acts);
        list.appendChild(row);
      }
    } catch (e) {
      if (pill) { pill.textContent = "Error"; pill.className = "pill pill-offline"; }
      showToast(e.message);
    }
  }
  if ($("btn-refresh-adb-devices")) $("btn-refresh-adb-devices").addEventListener("click", loadConnectedAdbDevices);

  // ---- Personal Wi-Fi Devices Scanner & One-Click ADB Pair/Connect ----
  async function scanPersonalWifiLan() {
    const list = $("lan-devices-list");
    const pill = $("lan-subnet-pill");
    if (!list) return;
    if (pill) { pill.textContent = "Scanning…"; pill.className = "pill pill-connecting"; }
    list.innerHTML = '<p class="muted small">Scanning your personal Wi-Fi network…</p>';
    try {
      const res = await api("/api/network/lan-scan");
      if (pill) { pill.textContent = `${res.subnet} (${(res.devices || []).length} found)`; pill.className = "pill pill-online"; }
      const devs = res.devices || [];
      list.replaceChildren();
      if (!devs.length) {
        list.innerHTML = '<p class="muted small">No other devices answered yet. Ensure devices are on the same Wi-Fi and try again.</p>';
        return;
      }
      for (const d of devs) {
        const row = document.createElement("div");
        row.className = "list-row";
        const left = document.createElement("div");
        left.style.minWidth = "0";
        const title = document.createElement("strong");
        title.textContent = `${d.hostname || d.role} — ${d.ip}`;
        title.style.display = "block";
        title.style.fontSize = "12.5px";
        const sub = document.createElement("span");
        sub.className = "muted small tabular";
        const portsTxt = (d.open_ports || []).length ? `Ports: ${d.open_ports.join(", ")}` : "No open TCP ports";
        sub.textContent = `${d.role} • ${d.mac || ""} • ${portsTxt}`;
        left.appendChild(title);
        left.appendChild(sub);

        const acts = document.createElement("div");
        acts.className = "btn-group";
        const pingBtn = document.createElement("button");
        pingBtn.type = "button"; pingBtn.className = "btn btn-ghost btn-sm"; pingBtn.textContent = "Ping";
        pingBtn.addEventListener("click", async () => {
          const r = await api("/api/network/ping", { method: "POST", body: JSON.stringify({ ip: d.ip }) });
          showToast(`${d.ip}: ${r.detail}`);
        });
        acts.appendChild(pingBtn);

        if (d.has_web_ui) {
          const web = document.createElement("a");
          web.href = `http://${d.ip}`; web.target = "_blank"; web.rel = "noopener noreferrer";
          web.className = "btn btn-secondary btn-sm"; web.textContent = "Web UI";
          acts.appendChild(web);
        }
        const adbBtn = document.createElement("button");
        adbBtn.type = "button";
        adbBtn.className = d.adb_connected ? "btn btn-secondary btn-sm" : "btn btn-primary btn-sm";
        adbBtn.textContent = d.adb_connected ? "ADB Linked" : "Use ADB";
        adbBtn.addEventListener("click", () => {
          if ($("wifi-adb-addr")) $("wifi-adb-addr").value = `${d.ip}:5555`;
          if ($("wifi-pair-addr")) $("wifi-pair-addr").value = `${d.ip}:`;
          showToast(`Prefilled ${d.ip} — enter Wireless Debugging port or click ADB Connect`);
        });
        acts.appendChild(adbBtn);
        row.appendChild(left);
        row.appendChild(acts);
        list.appendChild(row);
      }
    } catch (e) {
      if (pill) { pill.textContent = "Error"; pill.className = "pill pill-offline"; }
      list.innerHTML = '<p class="muted small">Scan failed.</p>';
      showToast(e.message);
    }
  }
  if ($("btn-scan-lan")) $("btn-scan-lan").addEventListener("click", scanPersonalWifiLan);
  if ($("wifi-adb-connect-form")) {
    $("wifi-adb-connect-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const addr = $("wifi-adb-addr").value.trim();
      if (!addr) return;
      try {
        const r = await api("/api/network/adb-connect", { method: "POST", body: JSON.stringify({ address: addr }) });
        showToast(r.detail || (r.ok ? "Connected!" : "Connect failed"));
        if (r.ok) { loadConnectedAdbDevices(); refreshWirelessInfo(); loadLiveDeviceSettings(); }
      } catch (err) { showToast(err.message); }
    });
  }
  if ($("wifi-adb-pair-form")) {
    $("wifi-adb-pair-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const addr = $("wifi-pair-addr").value.trim();
      const code = $("wifi-pair-code").value.trim();
      if (!addr || !code) return showToast("Enter pair IP:Port and 6-digit code");
      try {
        const r = await api("/api/network/adb-pair", { method: "POST", body: JSON.stringify({ address: addr, code }) });
        showToast(r.detail || (r.ok ? "Paired!" : "Pair failed"));
        if (r.ok) $("wifi-pair-code").value = "";
      } catch (err) { showToast(err.message); }
    });
  }

  // ---- Live Walkie-Talkie (Ten-Ten style Push-to-Talk over WebSocket) ----
  const ptt = {
    active: false,
    locked: false,
    starting: false,
    sessionId: "",
    stream: null,
    ctx: null,
    proc: null,
    source: null,
    playCtx: null,
    nextPlayTime: 0,
  };

  function pttAllEls(sel) { return Array.from(document.querySelectorAll(sel)); }
  function pttIsAllMode() { return Boolean(document.querySelector("[data-ptt-all]")?.checked); }
  function pttIsLoudMode() {
    const el = document.querySelector("[data-ptt-loud]");
    return el ? Boolean(el.checked) : true;
  }
  function setPttStatus(text, cls = "pill pill-muted") {
    pttAllEls("[data-ptt-status]").forEach((el) => { el.textContent = text; el.className = cls; });
  }
  function setPttRxBanner(text) {
    pttAllEls("[data-ptt-rx]").forEach((el) => {
      if (text) { el.textContent = text; el.classList.remove("hidden"); }
      else { el.textContent = ""; el.classList.add("hidden"); }
    });
  }
  function syncPttButtons() {
    pttAllEls("[data-ptt-hold]").forEach((btn) => {
      btn.classList.toggle("is-live", ptt.active);
      btn.style.setProperty("--ptt-level", "0");
      const lbl = btn.querySelector("[data-ptt-hold-label]");
      if (lbl) lbl.textContent = ptt.active ? (ptt.locked ? "LIVE — Tap Stop" : "LIVE — Release") : "Hold to Talk";
    });
    pttAllEls("[data-ptt-lock]").forEach((btn) => {
      btn.textContent = ptt.active && ptt.locked ? "Stop Live" : "Hands-Free";
      btn.className = ptt.active && ptt.locked ? "btn btn-danger btn-sm" : "btn btn-secondary btn-sm";
    });
  }

  // Keep Dashboard & Screen Walkie-Talkie toggles in sync
  pttAllEls("[data-ptt-loud]").forEach((inp) => {
    inp.addEventListener("change", () => pttAllEls("[data-ptt-loud]").forEach((o) => { o.checked = inp.checked; }));
  });
  pttAllEls("[data-ptt-all]").forEach((inp) => {
    inp.addEventListener("change", () => pttAllEls("[data-ptt-all]").forEach((o) => { o.checked = inp.checked; }));
  });

  function floatTo16kPcmBase64(input, inRate, outRate = 16000) {
    const ratio = inRate / outRate;
    const outLen = Math.max(1, Math.floor(input.length / ratio));
    const buf = new ArrayBuffer(outLen * 2);
    const view = new DataView(buf);
    for (let i = 0; i < outLen; i++) {
      const idx = Math.min(input.length - 1, Math.floor(i * ratio));
      const s = Math.max(-1, Math.min(1, input[idx]));
      view.setInt16(i * 2, s < 0 ? s * 0x8000 : s * 0x7fff, true);
    }
    const bytes = new Uint8Array(buf);
    let bin = "";
    for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
    return btoa(bin);
  }

  function handleIncomingPtt(msg) {
    if (msg.type === "ptt_start") {
      const who = msg.from_name || "Phone";
      setPttStatus(`RX: ${who}`, "pill pill-online");
      setPttRxBanner(`Incoming live voice from ${who}…`);
      showToast(`Live Walkie-Talkie from ${who}`);
      try {
        if (!ptt.playCtx) ptt.playCtx = new (window.AudioContext || window.webkitAudioContext)();
        if (ptt.playCtx.state === "suspended") ptt.playCtx.resume();
        ptt.nextPlayTime = ptt.playCtx.currentTime;
      } catch {}
    } else if (msg.type === "ptt_audio" && msg.pcm) {
      try {
        if (!ptt.playCtx) ptt.playCtx = new (window.AudioContext || window.webkitAudioContext)();
        const bin = atob(msg.pcm);
        const samples = Math.floor(bin.length / 2);
        const f32 = new Float32Array(samples);
        for (let i = 0; i < samples; i++) {
          const lo = bin.charCodeAt(i * 2);
          const hi = bin.charCodeAt(i * 2 + 1);
          let val = (hi << 8) | lo;
          if (val >= 0x8000) val -= 0x10000;
          f32[i] = val / 0x8000;
        }
        const rate = Number(msg.sample_rate || 16000);
        const ab = ptt.playCtx.createBuffer(1, samples, rate);
        ab.getChannelData(0).set(f32);
        const src = ptt.playCtx.createBufferSource();
        src.buffer = ab;
        src.connect(ptt.playCtx.destination);
        const when = Math.max(ptt.playCtx.currentTime, ptt.nextPlayTime);
        src.start(when);
        ptt.nextPlayTime = when + ab.duration;
      } catch {}
    } else if (msg.type === "ptt_stop") {
      setPttRxBanner("");
      if (!ptt.active) setPttStatus("Ready", "pill pill-muted");
    }
  }

  async function startPttTalk(lockMode = false) {
    if (ptt.active || ptt.starting) return false;
    if (!state.ws || state.ws.readyState !== WebSocket.OPEN) {
      showToast("WebSocket offline");
      return false;
    }
    const allMode = pttIsAllMode();
    const targetId = allMode ? "all" : state.selectedId;
    if (!targetId) {
      showToast("Select a device or enable All Phones");
      return false;
    }
    ptt.starting = true;
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true } });
      const ctx = new (window.AudioContext || window.webkitAudioContext)();
      if (ctx.state === "suspended") await ctx.resume();
      const source = ctx.createMediaStreamSource(stream);
      const proc = ctx.createScriptProcessor(4096, 1, 1);
      ptt.stream = stream;
      ptt.ctx = ctx;
      ptt.source = source;
      ptt.proc = proc;
      ptt.active = true;
      ptt.locked = Boolean(lockMode);
      ptt.sessionId = `pc_${Date.now()}`;

      state.ws.send(JSON.stringify({
        type: "ptt_start",
        device_id: targetId,
        broadcast: allMode,
        session_id: ptt.sessionId,
        sample_rate: 16000,
        loud: pttIsLoudMode(),
        from_name: (state.user && state.user.name) || "PC Admin",
      }));

      proc.onaudioprocess = (e) => {
        if (!ptt.active || !state.ws || state.ws.readyState !== WebSocket.OPEN) return;
        const ch = e.inputBuffer.getChannelData(0);
        let sum = 0;
        for (let i = 0; i < ch.length; i += 16) sum += ch[i] * ch[i];
        const level = Math.min(1, Math.sqrt(sum / Math.max(1, ch.length / 16)) * 5);
        pttAllEls("[data-ptt-hold].is-live").forEach((b) => b.style.setProperty("--ptt-level", level.toFixed(2)));
        const pcm = floatTo16kPcmBase64(ch, ctx.sampleRate, 16000);
        state.ws.send(JSON.stringify({
          type: "ptt_audio",
          device_id: targetId,
          broadcast: allMode,
          session_id: ptt.sessionId,
          sample_rate: 16000,
          pcm,
        }));
      };
      source.connect(proc);
      proc.connect(ctx.destination);
      setPttStatus(allMode ? "LIVE (ALL)" : "LIVE", "pill pill-online");
      syncPttButtons();
      return true;
    } catch (err) {
      ptt.locked = false;
      syncPttButtons();
      showToast(`Mic error: ${err.message}`);
      return false;
    } finally {
      ptt.starting = false;
    }
  }

  function stopPttTalk() {
    if (!ptt.active) {
      ptt.locked = false;
      syncPttButtons();
      return;
    }
    const allMode = pttIsAllMode();
    const targetId = allMode ? "all" : state.selectedId;
    ptt.active = false;
    ptt.locked = false;
    try { ptt.proc?.disconnect(); } catch {}
    try { ptt.source?.disconnect(); } catch {}
    try { ptt.stream?.getTracks().forEach((tr) => tr.stop()); } catch {}
    try { ptt.ctx?.close(); } catch {}
    ptt.proc = null; ptt.source = null; ptt.stream = null; ptt.ctx = null;
    if (state.ws && state.ws.readyState === WebSocket.OPEN) {
      state.ws.send(JSON.stringify({ type: "ptt_stop", device_id: targetId, broadcast: allMode, session_id: ptt.sessionId }));
    }
    setPttStatus("Ready", "pill pill-muted");
    syncPttButtons();
  }

  pttAllEls("[data-ptt-hold]").forEach((holdBtn) => {
    holdBtn.addEventListener("pointerdown", (e) => {
      e.preventDefault();
      if (ptt.active && ptt.locked) { stopPttTalk(); return; }
      try { holdBtn.setPointerCapture(e.pointerId); } catch {}
      startPttTalk(false);
    });
    ["pointerup", "pointercancel", "lostpointercapture"].forEach((ev) => {
      holdBtn.addEventListener(ev, () => { if (!ptt.locked) stopPttTalk(); });
    });
  });
  pttAllEls("[data-ptt-lock]").forEach((lockBtn) => {
    lockBtn.addEventListener("click", () => {
      if (ptt.active && ptt.locked) stopPttTalk();
      else startPttTalk(true);
    });
  });

  // Load persistent Argo v4.0 data shortly after initial session boot
  setTimeout(() => {
    loadPersistentCaptures();
    loadBatteryHistoryCurve();
    loadGeofences();
    loadAutomations();
    syncTimelineBounds();
  }, 1400);

  init();
})();
