(() => {
  const $ = (id) => document.getElementById(id);
  let state = null;
  let activePage = "home";
  let lastAncLevel = "ANC_MAX";
  let showDiagnostics = false;
  let seq = 0;
  const pending = new Map();
  let editingEq = null;
  let toastTimer = null;

  function call(method, ...args) {
    return new Promise((resolve) => {
      const id = ++seq;
      pending.set(id, resolve);
      if (window.T310Android) {
        window.T310Android.call(id, method, JSON.stringify(args));
      } else {
        resolve({ ok: false, message: "Native bridge unavailable" });
      }
    });
  }

  window.__reply = (id, res) => {
    const fn = pending.get(id);
    if (fn) {
      pending.delete(id);
      fn(res);
    }
  };

  window.__insets = (top, bottom) => {
    document.documentElement.style.setProperty("--inset-top", `${top}px`);
    document.documentElement.style.setProperty("--inset-bottom", `${bottom}px`);
  };

  window.__theme = () => {
    // Pure AMOLED black design matching reference
  };

  window.__state = (next) => {
    state = next;
    render();
  };

  window.__back = () => {
    if (activePage !== "home") {
      openPage("home");
      return true;
    }
    return false;
  };

  function openPage(name) {
    activePage = name;
    document.querySelectorAll(".page").forEach((p) => {
      p.classList.toggle("active", p.id === `page-${name}`);
    });
    window.scrollTo(0, 0);
  }

  function toast(msg) {
    const el = $("toast");
    el.textContent = msg;
    el.classList.add("show");
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.classList.remove("show"), 2400);
  }

  async function act(method, ...args) {
    const res = await call(method, ...args);
    if (res && res.message) toast(res.message);
    return res;
  }

  // Navigation via tiles and back buttons
  document.querySelectorAll("[data-open]").forEach((tile) => {
    tile.addEventListener("click", () => openPage(tile.dataset.open));
  });
  document.querySelectorAll("[data-back]").forEach((btn) => {
    btn.addEventListener("click", () => openPage("home"));
  });

  // Reconnect / Refresh pill
  $("btn-reconnect").addEventListener("click", () => {
    if (!state) return;
    if (state.connected) {
      act("refresh_battery");
    } else if (state.linkState === "connecting") {
      act("disconnect");
    } else {
      act("connect");
    }
  });

  $("btn-fix").addEventListener("click", () => {
    if (state && state.missing) call("fix", state.missing);
  });

  // Noise Control circles
  document.querySelectorAll("[data-mode]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const m = btn.dataset.mode;
      act("set_noise", m === "ANC" ? lastAncLevel : m);
    });
  });

  // ANC strength level selector (Min / Moderate / Max)
  document.querySelectorAll("[data-anc-level]").forEach((btn) => {
    btn.addEventListener("click", () => {
      lastAncLevel = btn.dataset.ancLevel;
      act("set_noise", lastAncLevel);
    });
  });

  // Enhance Voice toggle (inside Noise Control card when Transparency is active)
  $("sw-home-voice").addEventListener("click", () => {
    if (!state || !state.connected) return;
    const current = !!(state.features && state.features.voiceEnhancement);
    act("set_feature", "voiceEnhancement", !current);
  });

  // Wind noise reduction toggle (inside Noise Control card for ANC & Transparency)
  $("sw-home-wind").addEventListener("click", () => {
    if (!state || !state.connected) return;
    const current = !!(state.features && state.features.windNoise);
    act("set_feature", "windNoise", !current);
  });

  // EQ mode tabs (Pro EQ 10-band vs Earbuds 6-band)
  let eqTab = "pro";
  document.querySelectorAll("[data-eq-tab]").forEach((btn) => {
    btn.addEventListener("click", () => {
      eqTab = btn.dataset.eqTab;
      document.querySelectorAll("[data-eq-tab]").forEach((b) => {
        const active = b.dataset.eqTab === eqTab;
        b.classList.toggle("active", active);
        b.setAttribute("aria-selected", active ? "true" : "false");
      });
      $("eq-pane-pro").hidden = eqTab !== "pro";
      $("eq-pane-buds").hidden = eqTab !== "buds";
    });
  });

  // Phone-side Pro EQ controls
  $("sw-proeq-enabled").addEventListener("click", () => {
    if (!state || !state.proEq) return;
    act("proeq_enabled", !state.proEq.enabled);
  });
  $("sw-proeq-global").addEventListener("click", () => {
    if (!state || !state.proEq) return;
    act("proeq_option", "global", !state.proEq.globalMode);
  });
  $("sw-proeq-limiter").addEventListener("click", () => {
    if (!state || !state.proEq) return;
    act("proeq_option", "limiter", !state.proEq.limiter);
  });
  $("sw-proeq-only").addEventListener("click", () => {
    if (!state || !state.proEq) return;
    act("proeq_option", "only_t310", !state.proEq.onlyT310);
  });
  $("sw-proeq-flatten").addEventListener("click", () => {
    if (!state || !state.proEq) return;
    act("proeq_option", "auto_flatten", !state.proEq.autoFlatten);
  });
  $("btn-proeq-auto-preamp").addEventListener("click", () => act("proeq_auto_preamp"));
  $("btn-proeq-flat").addEventListener("click", () => act("proeq_preset", "flat"));
  $("proeq-preamp-slider").addEventListener("input", (e) => {
    const val = parseFloat(e.target.value);
    $("proeq-preamp-val").textContent = `${val > 0 ? "+" : ""}${val.toFixed(1)} dB`;
    call("proeq_preamp", val);
  });

  // Built-in & community preset descriptions for T310 6-band firmware EQ
  const BUILTIN_EQ_INFO = {
    "Nature Balance": {
      tag: "Flat",
      desc: "Default balanced tuning — best baseline when pairing with Pro EQ or external apps.",
    },
    "Bass Boost": {
      tag: "Warm",
      desc: "Extra low-end punch and warmth for pop, EDM, and workout tracks.",
    },
    "Clear Vocals": {
      tag: "Vocals",
      desc: "Lifts midrange frequencies so lyrics, podcasts, and dialogue stand out.",
    },
    "Clear Bass": {
      tag: "Punchy",
      desc: "Tighter, cleaner bass boost with less bloom than standard Bass Boost.",
    },
  };

  const T310_COMMUNITY_EQS = [
    {
      name: "Reddit T310 Fix",
      tag: "Recommended",
      desc: "Most-shared r/headphonesindia curve: cuts 250 Hz mud, lifts detail & vocals.",
      gains: [2, -2, 1, 3, 1, 3],
    },
    {
      name: "Balanced Detail",
      tag: "All-Rounder",
      desc: "Clean vocals and sharper instrument separation with zero bass bloat.",
      gains: [1, -1, 3, 3, 1, 1],
    },
    {
      name: "Deep Clean Bass",
      tag: "Bass",
      desc: "Strong sub-bass punch with muddy 250 Hz trimmed so vocals stay crisp.",
      gains: [5, -2, 0, 2, 2, 2],
    },
    {
      name: "Pop & Hip-Hop",
      tag: "Energetic",
      desc: "Fuller, louder feel across all bands (keep Volume Enhancer OFF).",
      gains: [4, 2, 3, 3, 2, 3],
    },
    {
      name: "Rock & Live",
      tag: "Detail",
      desc: "Punchy kick drums, forward guitars, and lively cymbals without harshness.",
      gains: [3, -1, 1, 3, 2, 1],
    },
    {
      name: "Late-Night Smooth",
      tag: "Warm",
      desc: "Softens sharp highs for comfortable, fatigue-free long sessions.",
      gains: [2, 0, 1, 1, -1, -2],
    },
  ];

  // Custom EQ editor
  $("btn-new-eq").addEventListener("click", () => {
    editingEq = { action: 1, id: 0, name: "Custom", gains: [0, 0, 0, 0, 0, 0] };
    renderEqEditor();
  });
  $("btn-cancel-eq").addEventListener("click", () => {
    editingEq = null;
    $("eq-editor").hidden = true;
  });
  $("btn-save-eq").addEventListener("click", async () => {
    if (!editingEq) return;
    const name = $("eq-name-input").value.trim() || "Custom";
    const res = await act("save_custom_eq", editingEq.action, editingEq.id, name, editingEq.gains);
    if (res.ok) {
      editingEq = null;
      $("eq-editor").hidden = true;
    }
  });
  $("btn-del-eq").addEventListener("click", async () => {
    if (!editingEq || editingEq.action !== 2) return;
    const res = await act("save_custom_eq", 3, editingEq.id, editingEq.name, [0, 0, 0, 0, 0, 0]);
    if (res.ok) {
      editingEq = null;
      $("eq-editor").hidden = true;
    }
  });

  // Find earbuds (stereo A2DP finder tone: chime or boosted high-pitch loop)
  document.querySelectorAll("[data-finder-mode]").forEach((btn) => {
    btn.addEventListener("click", () => {
      call("set_finder_mode", btn.dataset.finderMode);
    });
  });
  $("btn-ring-both").addEventListener("click", () => act("ring", true, "both"));
  $("btn-ring-left").addEventListener("click", () => act("ring", true, "left"));
  $("btn-ring-right").addEventListener("click", () => act("ring", true, "right"));
  $("btn-ring-stop").addEventListener("click", () => act("ring", false, "both"));

  // Disable all configurable gestures (saves previous actions for one-tap restore; reset hold stays intact)
  $("sw-disable-all-gestures").addEventListener("click", () => {
    if (!state || !state.connected || state.gesturesBusy) return;
    const rawG = state.gestures || {};
    const keys = [
      "left:double", "left:triple", "left:hold",
      "right:double", "right:triple", "right:hold",
    ].filter((k) => k in rawG);
    const allOff = keys.length > 0 && keys.every((k) => rawG[k] === 0);
    act("set_all_gestures_disabled", !allOff);
  });

  // Dual-device connection toggle
  $("sw-dual-enabled").addEventListener("click", () => {
    if (!state || !state.connected) return;
    const current = !!(state.features && state.features.dualEnabled);
    act("set_feature", "dualEnabled", !current);
  });

  // Stats
  $("btn-clear-stats").addEventListener("click", () => act("clear_stats"));

  // Lab & settings
  $("btn-lab-disconnect").addEventListener("click", () => {
    if (!state) return;
    if (state.connected || state.linkState === "connecting") act("disconnect");
    else act("connect");
  });
  $("sw-auto").addEventListener("click", () => state && act("set_option", "auto_connect", !state.autoConnect));
  $("sw-bg").addEventListener("click", () => state && act("set_option", "background_service", !state.backgroundService));
  $("sw-low-alert").addEventListener("click", () => state && act("set_option", "low_battery_alert", !state.lowBatteryAlert));
  $("sw-diag").addEventListener("click", () => {
    showDiagnostics = !showDiagnostics;
    setSwitch($("sw-diag"), showDiagnostics);
    $("diag-section").hidden = !showDiagnostics;
  });
  $("btn-add-widget").addEventListener("click", () => act("add_widget"));
  $("btn-add-tile").addEventListener("click", () => act("add_tile"));
  $("credit-link").addEventListener("click", () => call("open_url", "https://github.com/ashishsnair"));
  $("sel-device").addEventListener("change", (e) => act("select_device", e.target.value || null));
  $("sel-color").addEventListener("change", (e) => act("set_color_override", e.target.value));
  $("btn-run-probe").addEventListener("click", () => act("run_probe"));
  $("btn-send-raw").addEventListener("click", async () => {
    const cmd = $("raw-cmd").value.trim();
    const payload = $("raw-payload").value.trim();
    $("raw-result").textContent = "Sending...";
    const res = await call("send_raw", cmd, payload);
    $("raw-result").textContent = res.message || (res.ok ? "OK" : "Failed");
  });
  $("btn-copy-trace").addEventListener("click", () => act("copy_trace"));
  $("btn-clear-trace").addEventListener("click", () => act("clear_trace"));

  // Helpers
  function fmtTime(ms) {
    if (!ms) return "—";
    return new Date(ms).toLocaleString([], { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit" });
  }

  function fmtDur(min) {
    if (!min || min <= 0) return "0m";
    if (min < 60) return `${Math.round(min)}m`;
    return `${Math.floor(min / 60)}h ${Math.round(min % 60)}m`;
  }

  function setBat(prefix, val, charging) {
    const icon = $(`bat-icon-${prefix}`);
    const fill = $(`bat-fill-${prefix}`);
    const label = $(`bat-val-${prefix}`);
    if (val == null) {
      icon.className = "bat-icon empty";
      fill.style.width = "0%";
      label.textContent = "—";
      return;
    }
    const pct = Math.max(0, Math.min(100, val));
    icon.className = "bat-icon" + (pct <= 20 && !charging ? " low" : "");
    fill.style.width = `${pct}%`;
    label.innerHTML = `${pct}%${charging ? ' <span class="bat-chg">⚡</span>' : ""}`;
  }

  function capBadge(el, status, showOk) {
    if (!el) return;
    el.className = "badge";
    if (status === "supported") {
      if (showOk) {
        el.hidden = false;
        el.classList.add("ok");
        el.textContent = "OK";
      } else {
        el.hidden = true;
      }
    } else if (status === "unsupported") {
      el.hidden = false;
      el.classList.add("err");
      el.textContent = "Unavailable";
    } else {
      el.hidden = false;
      el.textContent = "Unverified";
    }
  }

  function setSwitch(el, on) {
    el.classList.toggle("on", !!on);
    el.setAttribute("aria-checked", on ? "true" : "false");
  }

  function eqName(id) {
    if (id == null) return "Original";
    const built = (state.eqPresets || []).find((p) => p.id === id);
    if (built) return built.name;
    const cust = (state.customEqs || []).find((c) => c.id === id);
    if (cust) return cust.name;
    return `EQ ${id}`;
  }

  function renderEqEditor() {
    if (!editingEq) return;
    $("eq-editor").hidden = false;
    $("eq-name-input").value = editingEq.name;
    $("btn-del-eq").hidden = editingEq.action !== 2;
    const freqs = (state && state.defaultEqFreqs) || [50, 250, 1000, 4000, 8000, 16000];
    const bands = $("eq-bands");
    bands.innerHTML = "";
    freqs.forEach((hz, idx) => {
      const wrap = document.createElement("div");
      wrap.className = "eq-band";
      const val = document.createElement("span");
      val.className = "eq-gain";
      val.textContent = `${editingEq.gains[idx] > 0 ? "+" : ""}${editingEq.gains[idx]}`;
      const slider = document.createElement("input");
      slider.type = "range";
      slider.min = -6;
      slider.max = 6;
      slider.step = 1;
      slider.value = editingEq.gains[idx];
      slider.addEventListener("input", () => {
        const g = parseInt(slider.value, 10);
        editingEq.gains[idx] = g;
        val.textContent = `${g > 0 ? "+" : ""}${g}`;
      });
      const lbl = document.createElement("span");
      lbl.textContent = hz >= 1000 ? `${hz / 1000}k` : `${hz}`;
      wrap.append(val, slider, lbl);
      bands.appendChild(wrap);
    });
  }

  function render() {
    if (!state) return;

    // Pill button state
    const pill = $("btn-reconnect");
    pill.className = "pill-reconnect";
    if (state.connected) {
      pill.classList.add("is-connected");
      pill.textContent = "connected";
    } else if (state.linkState === "connecting") {
      pill.classList.add("is-connecting");
      pill.textContent = "connecting...";
    } else if (state.linkState === "error") {
      pill.classList.add("is-error");
      pill.textContent = "reconnect";
    } else {
      pill.textContent = "reconnect";
    }
    $("hero-meta").textContent = state.firmware ? `FW ${state.firmware}` : "";

    // Crash banner
    const cb = $("crash-banner");
    if (state.crashReport) {
      cb.hidden = false;
      cb.innerHTML = `Previous crash captured. <button class="btn sm" id="c-copy">Copy</button> <button class="btn sm" id="c-clr">Dismiss</button>`;
      $("c-copy").onclick = () => act("copy_crash");
      $("c-clr").onclick = () => act("clear_crash");
    } else {
      cb.hidden = true;
    }

    // Error / disconnect notice
    const notice = $("conn-notice");
    if (!state.connected && state.linkDetail && state.linkDetail !== "Not connected" && state.linkDetail !== "Disconnected") {
      notice.hidden = false;
      notice.className = "notice-box" + (state.linkState === "error" ? "" : " warn");
      notice.textContent = state.linkDetail;
    } else {
      notice.hidden = true;
    }

    const fixBtn = $("btn-fix");
    if (!state.connected && state.missing && state.missing !== "unsupported") {
      fixBtn.hidden = false;
      fixBtn.textContent = {
        permission: "Grant Bluetooth Permission",
        bluetooth: "Turn On Bluetooth",
        pairing: "Pair realme Buds T310",
      }[state.missing] || "Fix Connection";
    } else {
      fixBtn.hidden = true;
    }

    // Colorway auto-detection: 1 = Agile White, 10 (0x0A) = Monet Purple, any other code = Vibrant Black
    const COLOR_MAP = {
      1: "white",
      10: "purple",
    };
    const COLOR_NAMES = {
      white: "Agile White",
      purple: "Monet Purple",
      black: "Vibrant Black",
    };
    const detectedColor = state.colorId != null ? (COLOR_MAP[state.colorId] || "black") : null;
    const activeColor = state.colorOverride && state.colorOverride !== "auto"
      ? state.colorOverride
      : (detectedColor || "white");
    document.documentElement.setAttribute("data-colorway", activeColor);

    const budL = $("img-bud-left");
    const budR = $("img-bud-right");
    const caseEl = $("img-case");
    if (activeColor === "purple") {
      budL.src = "bud_left_purple.png";
      budR.src = "bud_right_purple.png";
      caseEl.src = "case_purple.png";
      caseEl.className = "case-img is-transparent";
      budL.className = "bud-img bud-left-img";
      budR.className = "bud-img bud-right-img";
    } else if (activeColor === "black") {
      budL.src = "bud_left_black.png";
      budR.src = "bud_right_black.png";
      caseEl.src = "case_black.png";
      caseEl.className = "case-img is-transparent";
      budL.className = "bud-img bud-left-img";
      budR.className = "bud-img bud-right-img";
    } else {
      budL.src = "bud_left.png";
      budR.src = "bud_right.png";
      caseEl.src = "case.png";
      caseEl.className = "case-img";
      budL.className = "bud-img bud-left-img";
      budR.className = "bud-img bud-right-img";
    }

    const selColor = $("sel-color");
    if (document.activeElement !== selColor) {
      selColor.value = state.colorOverride || "auto";
    }
    const cd = $("color-detect-desc");
    if (state.colorId != null) {
      const name = detectedColor ? COLOR_NAMES[detectedColor] : "Vibrant Black";
      const prefix = state.connected ? "Detected code" : "Last detected";
      cd.textContent = `${prefix}: ${state.colorId} (${state.colorRaw || ""}) — ${name}`;
    } else {
      cd.textContent = "Connect to read color ID from earbuds.";
    }

    // Battery icons
    const b = state.battery;
    setBat("l", b.left, b.chargingLeft);
    setBat("r", b.right, b.chargingRight);
    setBat("c", b.case, b.chargingCase);

    // Noise control circles
    const mode = state.mode;
    const isAnc = state.connected && mode && mode.startsWith("ANC");
    if (mode === "ANC_MILD" || mode === "ANC_MODERATE" || mode === "ANC_MAX") {
      lastAncLevel = mode;
    } else if (mode === "ANC") {
      lastAncLevel = "ANC_MAX";
    }
    document.querySelectorAll("[data-mode]").forEach((btn) => {
      const m = btn.dataset.mode;
      const isActive = state.connected && (mode === m || (m === "ANC" && isAnc));
      btn.classList.toggle("active", !!isActive);
      btn.disabled = !state.connected;
    });

    // ANC level / Enhance Voice / Wind Noise Reduction controls
    const isTrans = state.connected && mode === "TRANSPARENCY";
    $("anc-extras").hidden = !(isAnc || isTrans);
    $("anc-level-section").hidden = !isAnc;
    $("anc-voice-row").hidden = !isTrans;
    if (isAnc || isTrans) {
      if (isAnc) {
        const curLvl = mode === "ANC" ? "ANC_MAX" : mode;
        document.querySelectorAll("[data-anc-level]").forEach((btn) => {
          btn.classList.toggle("active", btn.dataset.ancLevel === curLvl);
          btn.disabled = !state.connected;
        });
      }
      if (isTrans) {
        const hasVoice = state.features && Object.prototype.hasOwnProperty.call(state.features, "voiceEnhancement");
        const voiceOn = !!(hasVoice && state.features.voiceEnhancement);
        setSwitch($("sw-home-voice"), voiceOn);
        $("anc-voice-sub").textContent = hasVoice
          ? (voiceOn ? "Enabled" : "Makes voices clearer")
          : "Try toggle (unverified on this firmware)";
      }
      const hasWind = state.features && Object.prototype.hasOwnProperty.call(state.features, "windNoise");
      const windOn = !!(hasWind && state.features.windNoise);
      setSwitch($("sw-home-wind"), windOn);
      $("anc-wind-sub").textContent = hasWind
        ? (windOn ? "Enabled" : "Softens wind around microphones")
        : "Try toggle (unverified on this firmware)";
    }

    // Tile subtitles
    const eqSub = $("tile-eq-sub");
    eqSub.textContent = "";
    const eqSubText = document.createElement("span");
    if (state.proEq && state.proEq.enabled) {
      eqSubText.textContent = `Pro: ${state.proEq.presetName}`;
    } else {
      eqSubText.textContent = state.currentEqId != null ? eqName(state.currentEqId) : "Original";
    }
    const eqSubArrow = document.createElement("span");
    eqSubArrow.textContent = "\u203A";
    eqSub.append(eqSubText, eqSubArrow);
    const gCount = Object.keys(state.gestures || {}).length;
    $("tile-gestures-sub").innerHTML = `<span>${gCount > 0 ? `${gCount} mapped` : state.capabilities.gestures === "unsupported" ? "Unavailable" : "Configure"}</span><span>&rsaquo;</span>`;
    $("tile-find-sub").innerHTML = `<span>${state.ringing ? "Ringing" : "Ring"}</span><span>&rsaquo;</span>`;
    $("tile-find-sub").className = "tile-sub" + (state.ringing ? " warn" : "");
    const AUDIO_FEATURE_KEYS = ["spatialAudio", "gameMode", "volumeEnhancer"];
    const fCount = AUDIO_FEATURE_KEYS.filter((k) =>
      k === "volumeEnhancer" ? state.volumeEnhancer != null : (state.features && k in state.features)
    ).length;
    $("tile-features-sub").innerHTML = `<span>${fCount > 0 ? `${fCount} options` : "Audio"}</span><span>&rsaquo;</span>`;
    const pCount = (state.peerDevices || []).length;
    $("tile-dual-sub").innerHTML = `<span>${pCount > 0 ? `${pCount} paired` : "Manage"}</span><span>&rsaquo;</span>`;
    $("tile-stats-sub").innerHTML = `<span>${state.stats.totalMinutes > 0 ? fmtDur(state.stats.totalMinutes) : "History"}</span><span>&rsaquo;</span>`;
    $("tile-lab-sub").innerHTML = `<span>${state.firmware ? `FW ${state.firmware}` : "Preferences"}</span><span>&rsaquo;</span>`;
    $("home-footer").textContent = b.updatedAt
      ? `Updated ${fmtTime(b.updatedAt)}`
      : "realme Buds T310 · Local Bluetooth control";

    // --- EQ subpage: TAB 1 (Phone-side 10-band Pro EQ) ---
    const pe = state.proEq;
    if (pe) {
      setSwitch($("sw-proeq-enabled"), pe.enabled);
      setSwitch($("sw-proeq-global"), pe.globalMode);
      setSwitch($("sw-proeq-limiter"), pe.limiter);
      setSwitch($("sw-proeq-only"), pe.onlyT310);
      setSwitch($("sw-proeq-flatten"), pe.autoFlatten);

      const badge = $("proeq-status-badge");
      badge.className = "badge";
      if (pe.active) {
        badge.classList.add("ok");
        badge.textContent = "Active";
      } else if (pe.error) {
        badge.classList.add("err");
        badge.textContent = "Error";
      } else if (pe.enabled) {
        badge.classList.add("warn");
        badge.textContent = pe.waitingForBuds ? "Standby" : "Waiting";
      } else {
        badge.textContent = "Off";
      }
      $("proeq-status-desc").textContent = pe.statusText || "10-band DSP with preamp & limiter";

      const errEl = $("proeq-error");
      if (pe.error) {
        errEl.hidden = false;
        errEl.textContent = pe.error;
      } else {
        errEl.hidden = true;
      }

      const preSlider = $("proeq-preamp-slider");
      if (document.activeElement !== preSlider) {
        preSlider.value = String(pe.preampDb);
      }
      $("proeq-preamp-val").textContent = `${pe.preampDb > 0 ? "+" : ""}${Number(pe.preampDb).toFixed(1)} dB`;
      const hr = $("proeq-headroom-badge");
      hr.className = "badge " + (pe.headroomOk ? "ok" : "warn");
      hr.textContent = `Peak ${pe.peakLabel}`;

      // Build 10-band sliders once, then update values smoothly in place so dragging never stutters
      const pBands = $("proeq-bands");
      const labels = pe.labels || ["31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"];
      const gains = pe.gains || [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
      if (pBands.children.length !== labels.length) {
        pBands.textContent = "";
        labels.forEach((hz, idx) => {
          const wrap = document.createElement("div");
          wrap.className = "proeq-band";
          const gv = document.createElement("span");
          gv.className = "proeq-band-gain";
          gv.id = `proeq-g-${idx}`;
          const sl = document.createElement("input");
          sl.type = "range";
          sl.id = `proeq-s-${idx}`;
          sl.min = "-12";
          sl.max = "12";
          sl.step = "0.5";
          sl.addEventListener("input", () => {
            const val = parseFloat(sl.value);
            gv.textContent = `${val > 0 ? "+" : ""}${val.toFixed(1).replace(/\.0$/, "")}`;
            call("proeq_band", idx, val);
          });
          const hl = document.createElement("span");
          hl.className = "proeq-band-hz";
          hl.textContent = hz;
          wrap.append(gv, sl, hl);
          pBands.appendChild(wrap);
        });
      }
      gains.forEach((g, idx) => {
        const sl = $(`proeq-s-${idx}`);
        const gv = $(`proeq-g-${idx}`);
        if (sl && document.activeElement !== sl) {
          sl.value = String(g);
        }
        if (gv && (!sl || document.activeElement !== sl)) {
          gv.textContent = `${g > 0 ? "+" : ""}${Number(g).toFixed(1).replace(/\.0$/, "")}`;
        }
      });

      // Pro presets list with full descriptions
      const proList = $("proeq-presets");
      const proSig = pe.presetId + "|" + (pe.presets || []).length;
      if (proList.dataset.sig !== proSig) {
        proList.dataset.sig = proSig;
        proList.textContent = "";
        (pe.presets || []).forEach((p) => {
          const card = document.createElement("button");
          card.className = "eq-rich-card" + (pe.presetId === p.id ? " active" : "");
          const head = document.createElement("div");
          head.className = "eq-rich-head";
          const nm = document.createElement("span");
          nm.className = "eq-rich-name";
          nm.textContent = p.name;
          const tg = document.createElement("span");
          tg.className = "eq-rich-tag";
          tg.textContent = p.tag;
          head.append(nm, tg);
          const desc = document.createElement("div");
          desc.className = "eq-rich-desc";
          desc.textContent = p.desc;
          const vals = document.createElement("div");
          vals.className = "eq-rich-vals";
          vals.textContent = `${p.gains.map((g) => (g > 0 ? "+" : "") + g.toFixed(1).replace(/\.0$/, "")).join("  ")}  ·  Pre ${p.preampDb > 0 ? "+" : ""}${p.preampDb.toFixed(1)} dB`;
          card.append(head, desc, vals);
          card.onclick = () => act("proeq_preset", p.id);
          proList.appendChild(card);
        });
      }
    }

    // --- EQ subpage: TAB 2 (Earbuds 6-band firmware EQ) ---
    const presetsEl = $("eq-presets");
    presetsEl.textContent = "";
    (state.eqPresets || []).forEach((p) => {
      const info = BUILTIN_EQ_INFO[p.name] || { tag: "Preset", desc: "Built-in firmware sound profile." };
      const card = document.createElement("button");
      card.className = "eq-rich-card" + (state.currentEqId === p.id ? " active" : "");
      card.disabled = !state.connected;
      const head = document.createElement("div");
      head.className = "eq-rich-head";
      const nm = document.createElement("span");
      nm.className = "eq-rich-name";
      nm.textContent = p.name;
      const tg = document.createElement("span");
      tg.className = "eq-rich-tag";
      tg.textContent = info.tag;
      head.append(nm, tg);
      const desc = document.createElement("div");
      desc.className = "eq-rich-desc";
      desc.textContent = info.desc;
      card.append(head, desc);
      card.onclick = () => act("select_eq", p.id);
      presetsEl.appendChild(card);
    });

    const commEl = $("eq-community-presets");
    if (commEl.dataset.sig !== String(state.connected) + "|" + (state.customEqs || []).length) {
      commEl.dataset.sig = String(state.connected) + "|" + (state.customEqs || []).length;
      commEl.textContent = "";
      T310_COMMUNITY_EQS.forEach((cp) => {
        const card = document.createElement("div");
        card.className = "eq-rich-card";
        const head = document.createElement("div");
        head.className = "eq-rich-head";
        const nm = document.createElement("span");
        nm.className = "eq-rich-name";
        nm.textContent = cp.name;
        const tg = document.createElement("span");
        tg.className = "eq-rich-tag";
        tg.textContent = cp.tag;
        head.append(nm, tg);
        const desc = document.createElement("div");
        desc.className = "eq-rich-desc";
        desc.textContent = cp.desc;
        const actRow = document.createElement("div");
        actRow.className = "eq-rich-actions";
        const vals = document.createElement("span");
        vals.className = "eq-rich-vals";
        vals.textContent = cp.gains.map((g) => (g > 0 ? "+" : "") + g).join("  ");
        const grp = document.createElement("div");
        grp.className = "btn-group";
        const loadBtn = document.createElement("button");
        loadBtn.className = "btn sm";
        loadBtn.textContent = "Edit";
        loadBtn.disabled = !state.connected;
        loadBtn.onclick = () => {
          const full = (state.customEqs || []).length >= 3;
          editingEq = full
            ? { action: 2, id: state.customEqs[0].id, name: cp.name, gains: [...cp.gains] }
            : { action: 1, id: 0, name: cp.name, gains: [...cp.gains] };
          renderEqEditor();
          $("eq-editor").scrollIntoView({ behavior: "smooth", block: "center" });
        };
        const applyBtn = document.createElement("button");
        applyBtn.className = "btn primary sm";
        applyBtn.textContent = "Save";
        applyBtn.disabled = !state.connected;
        applyBtn.onclick = async () => {
          const existing = (state.customEqs || []).find((c) => c.name === cp.name);
          if (existing) {
            await act("save_custom_eq", 2, existing.id, cp.name, cp.gains);
          } else if ((state.customEqs || []).length < 3) {
            await act("save_custom_eq", 1, 0, cp.name, cp.gains);
          } else {
            toast("All 3 slots full — tap Edit to replace a slot.");
          }
        };
        grp.append(loadBtn, applyBtn);
        actRow.append(vals, grp);
        card.append(head, desc, actRow);
        commEl.appendChild(card);
      });
    }

    const customEl = $("custom-eq-list");
    customEl.innerHTML = "";
    if (!state.customEqs || state.customEqs.length === 0) {
      customEl.className = "row-desc";
      customEl.textContent = "No custom profiles stored on earbuds.";
    } else {
      customEl.className = "";
      state.customEqs.forEach((c) => {
        const row = document.createElement("div");
        row.className = "row";
        const info = document.createElement("div");
        info.className = "row-info";
        const lbl = document.createElement("div");
        lbl.className = "row-label";
        lbl.textContent = c.name;
        if (c.selected) {
          lbl.appendChild(document.createTextNode(" "));
          const badge = document.createElement("span");
          badge.className = "badge ok";
          badge.textContent = "Active";
          lbl.appendChild(badge);
        }
        const desc = document.createElement("div");
        desc.className = "row-desc";
        desc.textContent = `${c.gains.map((g) => (g > 0 ? "+" : "") + g).join(" / ")} dB`;
        info.append(lbl, desc);
        row.appendChild(info);
        const grp = document.createElement("div");
        grp.className = "btn-group";
        const useBtn = document.createElement("button");
        useBtn.className = "btn sm";
        useBtn.textContent = "Use";
        useBtn.disabled = !state.connected;
        useBtn.onclick = () => act("select_eq", c.id);
        const edBtn = document.createElement("button");
        edBtn.className = "btn sm";
        edBtn.textContent = "Edit";
        edBtn.disabled = !state.connected;
        edBtn.onclick = () => {
          editingEq = { action: 2, id: c.id, name: c.name, gains: [...c.gains] };
          renderEqEditor();
        };
        grp.append(useBtn, edBtn);
        row.appendChild(grp);
        customEl.appendChild(row);
      });
    }
    $("btn-new-eq").disabled = !state.connected || (state.customEqs && state.customEqs.length >= 3);

    // Gestures subpage (T310-specific allowed actions only; avoid rebuilding while focused)
    const GESTURE_ORDER = [
      "left:double", "left:triple", "left:hold",
      "right:double", "right:triple", "right:hold",
    ];
    const TOUCH_TITLES = {
      double: "Double Tap",
      triple: "Triple Tap",
      hold: "Touch & Hold",
    };
    const GESTURE_OPTIONS = {
      double: [
        { code: 0x01, label: "Play/Pause" },
        { code: 0x06, label: "Next Track" },
        { code: 0x04, label: "Voice Assistant" },
        { code: 0x00, label: "None" },
      ],
      triple: [
        { code: 0x05, label: "Previous Track" },
        { code: 0x06, label: "Next Track" },
        { code: 0x11, label: "Game Mode" },
        { code: 0x04, label: "Voice Assistant" },
        { code: 0x00, label: "None" },
      ],
      hold: [
        { code: 0x08, label: "Switch Noise Control" },
        { code: 0x04, label: "Voice Assistant" },
        { code: 0x11, label: "Game Mode" },
        { code: 0x00, label: "None" },
      ],
    };

    capBadge($("gestures-cap-badge"), state.capabilities.gestures);
    const gBody = $("gestures-body");
    const rawGestures = state.gestures || {};
    const visibleKeys = GESTURE_ORDER.filter((k) => k in rawGestures);
    const allGesturesDisabled = state.connected && visibleKeys.length > 0
      && visibleKeys.every((k) => rawGestures[k] === 0);
    const disSw = $("sw-disable-all-gestures");
    const disDesc = $("disable-all-gestures-desc");
    setSwitch(disSw, allGesturesDisabled);
    disSw.disabled = !state.connected || visibleKeys.length === 0 || !!state.gesturesBusy;
    if (!state.connected) {
      disDesc.textContent = "Connect to disable or restore touch gestures (hold both buds to reset always stays active).";
    } else if (state.gesturesBusy) {
      disDesc.textContent = allGesturesDisabled ? "Restoring previous gestures..." : "Disabling all touch gestures...";
    } else if (allGesturesDisabled) {
      disDesc.textContent = state.hasSavedGestures
        ? "All touch gestures disabled. Toggle off to restore your previous actions (hold both buds to reset stays active)."
        : "All touch gestures are currently set to None (hold both buds to reset stays active).";
    } else {
      disDesc.textContent = "Turns off Double Tap, Triple Tap & Touch and Hold on both buds. Holding both buds to factory reset stays active.";
    }
    const gSig = JSON.stringify(rawGestures) + "|" + state.connected;
    const gFocused = gBody.contains(document.activeElement);
    if (!gFocused && gBody.dataset.sig !== gSig) {
      gBody.dataset.sig = gSig;
      if (!state.connected) {
        gBody.className = "row-desc";
        gBody.textContent = "Connect to probe whether your T310 exposes 0x0108/0x0401 gesture controls.";
      } else if (visibleKeys.length === 0) {
        gBody.className = "row-desc";
        gBody.textContent = "Your T310 firmware did not return configurable gestures for 0x0108.";
      } else {
        gBody.className = "";
        gBody.innerHTML = "";
        ["left", "right"].forEach((side) => {
          const touches = ["double", "triple", "hold"].filter((t) => `${side}:${t}` in rawGestures);
          if (touches.length === 0) return;
          const section = document.createElement("div");
          section.className = "gesture-section";
          const head = document.createElement("div");
          head.className = "gesture-section-head";
          head.innerHTML = `<span class="gesture-section-badge">${side === "left" ? "L" : "R"}</span><span>${side === "left" ? "Left" : "Right"}</span>`;
          section.appendChild(head);

          touches.forEach((touch) => {
            const key = `${side}:${touch}`;
            const current = rawGestures[key] === 0x03 ? 0x04 : rawGestures[key];
            const opts = GESTURE_OPTIONS[touch] || [];
            const row = document.createElement("div");
            row.className = "row";
            row.innerHTML = `<div class="row-info"><div class="row-label">${TOUCH_TITLES[touch] || touch}</div></div>`;
            const sel = document.createElement("select");
            sel.style.width = "168px";
            let matched = false;
            opts.forEach((item) => {
              const o = document.createElement("option");
              o.value = item.code;
              o.textContent = item.label;
              if (current === item.code) {
                o.selected = true;
                matched = true;
              }
              sel.appendChild(o);
            });
            if (!matched) {
              const curOpt = document.createElement("option");
              curOpt.value = current;
              curOpt.textContent = (state.gestureLabels && state.gestureLabels[current]) || `Current (0x${current.toString(16)})`;
              curOpt.selected = true;
              sel.prepend(curOpt);
            }
            sel.onchange = () => act("set_gesture", side, touch, Number(sel.value));
            row.appendChild(sel);
            section.appendChild(row);
          });
          gBody.appendChild(section);
        });
      }
    }

    // Touch & Hold: Switch Noise Control Modes cycle mask (0x08 ANC, 0x01 Off, 0x02 Transparency)
    const cycleBody = $("anc-cycle-body");
    const cycleBadge = $("anc-cycle-badge");
    const cycleMask = state.ancCycleMask;
    const CYCLE_MODES = [
      { bit: 0x08, label: "Noise Cancellation" },
      { bit: 0x01, label: "Off" },
      { bit: 0x02, label: "Transparency Mode" },
    ];
    if (!state.connected) {
      cycleBadge.hidden = false;
      cycleBadge.className = "badge";
      cycleBadge.textContent = "Hold";
      cycleBody.className = "row-desc";
      cycleBody.textContent = "Connect to configure which modes Touch & Hold cycles through.";
    } else if (cycleMask == null) {
      cycleBadge.hidden = false;
      cycleBadge.className = "badge err";
      cycleBadge.textContent = "Unverified";
      cycleBody.className = "row-desc";
      cycleBody.textContent = "Your T310 firmware did not report an ANC cycle mask (0x010C [02 01]).";
    } else {
      cycleBadge.hidden = true;
      cycleBody.className = "";
      cycleBody.innerHTML = "";
      CYCLE_MODES.forEach((m) => {
        const on = (cycleMask & m.bit) !== 0;
        const row = document.createElement("div");
        row.className = "row";
        row.innerHTML = `<div class="row-info"><div class="row-label">${m.label}</div></div>`;
        const sw = document.createElement("button");
        sw.className = "switch" + (on ? " on" : "");
        sw.setAttribute("role", "switch");
        sw.setAttribute("aria-checked", on ? "true" : "false");
        sw.onclick = () => {
          const next = on ? (cycleMask & ~m.bit) : (cycleMask | m.bit);
          const count = [0x08, 0x01, 0x02].filter((b) => (next & b) !== 0).length;
          if (count < 2) {
            toast("Keep at least 2 modes enabled to cycle.");
            return;
          }
          act("set_anc_cycle", next);
        };
        row.appendChild(sw);
        cycleBody.appendChild(row);
      });
    }

    // Find subpage
    const fMode = state.finderMode === "high_pitch" ? "high_pitch" : "chime";
    document.querySelectorAll("[data-finder-mode]").forEach((btn) => {
      const active = btn.dataset.finderMode === fMode;
      btn.classList.toggle("active", active);
      btn.setAttribute("aria-selected", active ? "true" : "false");
    });
    $("find-mode-desc").textContent = fMode === "high_pitch"
      ? "Loops the boosted high-pitch locator tone (+18 dB normalized + volume boost) at max media volume with Left/Right panning. Do NOT wear earbuds while playing!"
      : "Plays a loud pulsing chime over Bluetooth with true Left/Right stereo panning. Temporarily sets media volume to max and restores it when stopped. Remove earbuds from ears before ringing.";
    $("btn-ring-stop").hidden = !state.ringing;
    ["btn-ring-both", "btn-ring-left", "btn-ring-right"].forEach((id) => {
      $(id).disabled = false;
    });

    // Features subpage (Spatial Audio, Game Mode, Volume Enhancer only)
    const featKeys = AUDIO_FEATURE_KEYS.filter((k) =>
      k === "volumeEnhancer" ? state.volumeEnhancer != null : (state.features && k in state.features)
    );
    const fNames = {
      spatialAudio: "Spatial Audio",
      gameMode: "Game Mode",
      volumeEnhancer: "Volume Enhancer",
    };
    const fDescs = {
      spatialAudio: "Wider 3D surround soundstage",
      gameMode: "Lower audio delay for gaming and video",
      volumeEnhancer: "Raises maximum playback volume",
    };
    const fBody = $("features-body");
    if (!state.connected) {
      fBody.className = "row-desc";
      fBody.textContent = "Connect to adjust Spatial Audio, Game Mode, and Volume Enhancer.";
    } else if (featKeys.length === 0) {
      fBody.className = "row-desc";
      fBody.textContent = "No audio options were reported by your earbuds.";
    } else {
      fBody.className = "";
      fBody.innerHTML = "";
      featKeys.forEach((k) => {
        const val = k === "volumeEnhancer" ? state.volumeEnhancer : state.features[k];
        const row = document.createElement("div");
        row.className = "row";
        row.innerHTML = `<div class="row-info"><div class="row-label">${fNames[k] || k}</div><div class="row-desc">${fDescs[k] || ""}</div></div>`;
        const sw = document.createElement("button");
        sw.className = "switch" + (val ? " on" : "");
        sw.onclick = () => act("set_feature", k, !val);
        row.appendChild(sw);
        fBody.appendChild(row);
      });
    }

    // Dual device subpage
    const hasDual = state.features && Object.prototype.hasOwnProperty.call(state.features, "dualEnabled");
    const dualOn = !!(hasDual && state.features.dualEnabled);
    setSwitch($("sw-dual-enabled"), dualOn);
    $("sw-dual-enabled").disabled = !state.connected;
    $("dual-toggle-desc").textContent = !state.connected
      ? "Connect to manage dual-device connection"
      : hasDual
        ? (dualOn ? "Enabled — stay connected to two devices at once" : "Disabled — single device connection only")
        : "Try toggle to switch dual-device mode";

    capBadge($("dual-cap-badge"), state.capabilities.devices);
    const dBody = $("dual-body");
    if (!state.connected) {
      dBody.className = "row-desc";
      dBody.textContent = "Connect to probe 0x0112 paired device list.";
    } else if (!state.peerDevices || state.peerDevices.length === 0) {
      dBody.className = "row-desc";
      dBody.textContent = "No dual-device list returned by your T310 firmware.";
    } else {
      dBody.className = "";
      dBody.innerHTML = "";
      state.peerDevices.forEach((d) => {
        const row = document.createElement("div");
        row.className = "row";
        const info = document.createElement("div");
        info.className = "row-info";
        const lbl = document.createElement("div");
        lbl.className = "row-label";
        lbl.textContent = d.name;
        if (d.isThisDevice) {
          lbl.appendChild(document.createTextNode(" "));
          const badge = document.createElement("span");
          badge.className = "badge ok";
          badge.textContent = "This Phone";
          lbl.appendChild(badge);
        }
        const desc = document.createElement("div");
        desc.className = "row-desc";
        desc.textContent = `${d.address} · ${d.connected ? "Connected" : "Paired"}`;
        info.append(lbl, desc);
        row.appendChild(info);
        const btn = document.createElement("button");
        btn.className = "btn sm";
        btn.textContent = d.connected ? "Disconnect" : "Connect";
        btn.onclick = () => act("device_action", d.code, d.connected ? 0 : 1);
        row.appendChild(btn);
        dBody.appendChild(row);
      });
    }

    // Stats subpage
    const st = state.stats;
    $("st-total").textContent = fmtDur(st.totalMinutes);
    $("st-sessions").textContent = String(st.sessionCount || 0);
    $("st-drain").textContent = st.estimatedDrainPctPerHour != null ? `${st.estimatedDrainPctPerHour}%/h` : "—";
    $("st-life").textContent = st.estimatedHoursPerCharge != null ? `${st.estimatedHoursPerCharge}h` : "—";
    $("st-last-conn").textContent = fmtTime(st.lastConnectedAt);
    $("st-last-disc").textContent = fmtTime(st.lastDisconnectedAt);

    const chart = $("st-chart");
    chart.innerHTML = "";
    const recentDays = (st.days || []).slice(-7);
    if (recentDays.length === 0) {
      chart.innerHTML = `<div class="row-desc" style="margin:auto">No listening data recorded yet.</div>`;
    } else {
      const max = Math.max(10, ...recentDays.map((d) => d.totalMin));
      recentDays.forEach((d) => {
        const col = document.createElement("div");
        col.className = "bar-col";
        const fill = document.createElement("div");
        fill.className = "bar-fill";
        fill.style.height = `${Math.max(4, Math.round((d.totalMin / max) * 86))}px`;
        const lbl = document.createElement("div");
        lbl.className = "bar-lbl";
        lbl.textContent = d.date.slice(5);
        col.append(fill, lbl);
        chart.appendChild(col);
      });
    }

    const bh = st.batteryHistory || [];
    $("st-bat-history").textContent = bh.length === 0
      ? "No samples recorded yet."
      : bh.slice(-16).reverse().map((s) =>
        `${fmtTime(s.t)}  L:${s.l ?? "—"}${s.cl ? "+" : ""}  R:${s.r ?? "—"}${s.cr ? "+" : ""}  C:${s.c ?? "—"}${s.cb ? "+" : ""}`
      ).join("\n");

    const ss = st.sessions || [];
    $("st-session-list").textContent = ss.length === 0
      ? "No completed sessions yet."
      : ss.slice(0, 8).map((s) =>
        `${fmtTime(s.start)} → ${fmtTime(s.end)} (${fmtDur((s.end - s.start) / 60000)})`
      ).join("\n");

    // Lab subpage
    $("lab-link-desc").textContent = state.connected ? `Connected · ${state.deviceName}` : state.linkDetail || "Disconnected";
    $("btn-lab-disconnect").textContent = state.connected ? "Disconnect" : state.linkState === "connecting" ? "Cancel" : "Connect";
    setSwitch($("sw-auto"), state.autoConnect);
    setSwitch($("sw-bg"), state.backgroundService);
    setSwitch($("sw-low-alert"), state.lowBatteryAlert);

    const selDev = $("sel-device");
    const prevVal = state.preferredAddress || "";
    const devSig = JSON.stringify(state.pairedDevices || []) + "|" + prevVal;
    if (document.activeElement !== selDev && selDev.dataset.sig !== devSig) {
      selDev.dataset.sig = devSig;
      selDev.innerHTML = `<option value="">Auto-detect realme Buds T310</option>`;
      (state.pairedDevices || []).forEach((d) => {
        const o = document.createElement("option");
        o.value = d.address;
        o.textContent = `${d.name} (${d.address})${d.isT310 ? " ★" : ""}`;
        if (d.address === prevVal) o.selected = true;
        selDev.appendChild(o);
      });
    }
    $("active-uuid").textContent = `Active UUID: ${state.activeUuid || "—"}`;

    const capLabels = {
      firmware: "0x0105 Firmware",
      battery: "0x0106 Battery",
      noise: "0x010C Noise Control",
      eq: "0x010F Current EQ",
      customEq: "0x0122 Custom EQ",
      hello: "0x0100 Hello / Abilities",
      gestures: "0x0108 Gestures",
      features: "0x010D Feature Switches",
      spatialAudio: "0x1B Spatial Audio",
      dualEnabled: "0x11 Dual-Device Toggle",
      devices: "0x0112 Dual-Device List",
      volumeEnhancer: "0x0110 Volume Enhancer",
      worn: "0x0109 In-Ear Worn",
      ring: "0x0400 Ring / Find Buds",
    };
    const cm = $("cap-matrix");
    cm.innerHTML = "";
    Object.keys(capLabels).forEach((k) => {
      const row = document.createElement("div");
      row.className = "cap-row";
      const lbl = document.createElement("span");
      lbl.textContent = capLabels[k];
      const badge = document.createElement("span");
      capBadge(badge, state.capabilities[k], true);
      row.append(lbl, badge);
      cm.appendChild(row);
    });
    if (state.abilitiesRaw) {
      const extra = document.createElement("div");
      extra.className = "row-desc";
      extra.style.marginTop = "8px";
      extra.textContent = `Abilities bitmap (0x8100): ${state.abilitiesRaw}`;
      cm.appendChild(extra);
    }

    $("btn-run-probe").disabled = !state.connected || state.probing;
    $("btn-run-probe").textContent = state.probing ? "Probing..." : "Run Probe";
    $("trace-box").textContent = (state.trace || []).length > 0 ? state.trace.join("\n") : "No packets yet.";
  }
})();
