/* StreamForge Sync — web admin. Plain JS, no build step, no external resources. */
(() => {
  "use strict";

  const TOKEN_KEY = "sf_token";
  const $app = document.getElementById("app");
  const $dialog = document.getElementById("dialog");
  // Set when the page is the dashboard inside the StreamForge app, which is signed in already:
  // {download(path, name), copy(text)}. The app saves files itself, because its page can't.
  const inApp = window.StreamForgeApp || null;

  const state = {
    token: sessionGet(TOKEN_KEY) || localGet(TOKEN_KEY),
    me: null,       // {user, device, server}
    setup: null,    // {needsSetup, openSignup, name, version}
    signup: null,   // username typed so far, while creating an account
  };

  function sessionGet(k) { try { return sessionStorage.getItem(k); } catch { return null; } }
  function sessionSet(k, v) { try { v == null ? sessionStorage.removeItem(k) : sessionStorage.setItem(k, v); } catch { /* ignore */ } }

  // "Stay signed in" keeps the token in localStorage; otherwise it ends with the tab.
  function localGet(k) { try { return localStorage.getItem(k); } catch { return null; } }
  function localSet(k, v) { try { v == null ? localStorage.removeItem(k) : localStorage.setItem(k, v); } catch { /* ignore */ } }
  const installed = navigator.standalone === true || matchMedia("(display-mode: standalone)").matches;

  // ---------- DOM helper (never uses innerHTML for data) ----------
  function h(tag, attrs, ...children) {
    const el = document.createElementNS(tag === "svg" || tag === "path" || tag === "rect" || tag === "circle" || tag === "line" || tag === "polyline" ? "http://www.w3.org/2000/svg" : "http://www.w3.org/1999/xhtml", tag);
    if (attrs) {
      for (const [k, v] of Object.entries(attrs)) {
        if (v == null || v === false) continue;
        if (k === "class") el.setAttribute("class", v);
        else if (k.startsWith("on") && typeof v === "function") el.addEventListener(k.slice(2), v);
        else if (k === "value") el.value = v;
        else if (k === "checked") el.checked = !!v;
        else el.setAttribute(k, v === true ? "" : String(v));
      }
    }
    for (const c of children.flat(Infinity)) {
      if (c == null || c === false) continue;
      el.append(c instanceof Node ? c : document.createTextNode(String(c)));
    }
    return el;
  }

  // replaceChildren, but leaves out null and false instead of writing them on the page.
  function fill(el, ...children) {
    el.replaceChildren(...children.flat(Infinity).filter((c) => c != null && c !== false));
  }

  const ICONS = {
    backups: "M4 4h16v16H4zM8 4v6h8V4M8 16h8",
    overview: "M3 13h8V3H3zM13 21h8V11h-8zM3 21h8v-6H3zM13 3v6h8V3z",
    devices: "M4 5h16v10H4zM2 19h20M9 15v4M15 15v4",
    pair: "M3 6h18v11H3zM8 21h8M12 17v4M9 10.5h6",
    users: "M16 19v-1a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v1M9 10a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7zM22 19v-1a4 4 0 0 0-3-3.9M16 3.1a3.5 3.5 0 0 1 0 6.8",
    activity: "M22 12h-4l-3 8L9 4l-3 8H2",
    dispatcharr: "M3 4h18v6H3zM3 14h18v6H3zM7 7h.01M7 17h.01M11 7h6M11 17h6",
    playlists: "M4 6h11M4 12h11M4 18h7M17 14v6l5-3z",
    addons: "M9 3h6v3.5a1.5 1.5 0 0 0 3 0V6h3v6h-.5a1.5 1.5 0 0 0 0 3h.5v6h-6v-.5a1.5 1.5 0 0 0-3 0v.5H6v-6h-.5a1.5 1.5 0 0 1 0-3H6V6h3z",
    defaults: "M4 6h9M17 6h3M4 12h3M11 12h9M4 18h11M19 18h1M15 4v4M9 10v4M17 16v4",
    account: "M12 12a4.5 4.5 0 1 0 0-9 4.5 4.5 0 0 0 0 9zM4 21a8 8 0 0 1 16 0",
    recordings: "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 15.5a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7z",
    history: "M12 21a9 9 0 1 0-9-9M3 5v7h7M12 7v5l3 2",
    lists: "M8 6h12M8 12h12M8 18h12M4 6h.01M4 12h.01M4 18h.01",
    messages: "M4 5h16v11H9l-5 4z",
    logout: "M15 3h4a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2h-4M10 17l5-5-5-5M15 12H3",
    ios: "M8 2h8a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2zM11 18h2",
    ipados: "M6 2h12a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2zM11 18h2",
    android: "M8 2h8a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2zM11 18h2",
    tvos: "M3 5h18v12H3zM8 21h8M12 17v4",
    androidtv: "M3 5h18v12H3zM8 21h8M12 17v4",
    web: "M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20zM2 12h20M12 2a15 15 0 0 1 0 20M12 2a15 15 0 0 0 0 20",
    unknown: "M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20zM12 16v.01M12 13a2 2 0 1 0-2-2",
  };
  function icon(name) {
    return h("svg", { viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", "stroke-width": "1.8", "stroke-linecap": "round", "stroke-linejoin": "round", "aria-hidden": "true" },
      h("path", { d: ICONS[name] || ICONS.unknown }));
  }
  function brandMark(cls) {
    return h("img", { class: cls || "brand-mark", src: "/icon.svg", alt: "" });
  }

  const PLATFORM_NAMES = { ios: "iPhone", ipados: "iPad", tvos: "Apple TV", android: "Android", androidtv: "Android TV", web: "Web browser" };
  const SCOPES = [
    { id: "read", label: "Read", hint: "Pull library & progress" },
    { id: "write", label: "Write", hint: "Push changes" },
    { id: "secrets", label: "Secrets", hint: "Passwords, API keys, PINs" },
  ];

  // ---------- formatting ----------
  const rtf = typeof Intl !== "undefined" && Intl.RelativeTimeFormat ? new Intl.RelativeTimeFormat(undefined, { numeric: "auto" }) : null;
  function ago(ms) {
    if (!ms) return "never";
    const diff = (ms - Date.now()) / 1000;
    const abs = Math.abs(diff);
    if (abs < 45) return "just now";
    const units = [["minute", 60], ["hour", 3600], ["day", 86400], ["week", 604800], ["month", 2629800], ["year", 31557600]];
    let u = units[0];
    for (const x of units) if (abs >= x[1]) u = x;
    const v = Math.round(diff / u[1]);
    return rtf ? rtf.format(v, u[0]) : `${Math.abs(v)} ${u[0]}s ago`;
  }
  function fullDate(ms) { return ms ? new Date(ms).toLocaleString() : "—"; }
  function timeEl(ms) { return h("time", { datetime: ms ? new Date(ms).toISOString() : null, title: fullDate(ms) }, ago(ms)); }
  function num(n) { return (n || 0).toLocaleString(); }

  // ---------- API ----------
  class ApiError extends Error {
    constructor(msg, code, status) { super(msg); this.code = code; this.status = status; }
  }
  async function api(method, path, body) {
    const headers = {};
    if (state.token) headers.Authorization = "Bearer " + state.token;
    if (body !== undefined) headers["Content-Type"] = "application/json";
    let res;
    try {
      res = await fetch(path, { method, headers, body: body !== undefined ? JSON.stringify(body) : undefined, credentials: "omit", cache: "no-store" });
    } catch (e) {
      throw new ApiError("Can't reach the server.", "network", 0);
    }
    if (res.status === 204) return null;
    let data = null;
    try { data = await res.json(); } catch { /* not JSON */ }
    if (!res.ok) {
      if (res.status === 401 && state.token && !path.startsWith("/api/auth/")) {
        signedOut("Your session ended. Sign in again.");
      }
      if (res.status === 429) {
        const ra = parseInt(res.headers.get("Retry-After") || "0", 10);
        throw new ApiError(`Too many attempts. Try again in ${Math.max(1, Math.ceil(ra / 60))} min.`, "rate_limited", 429);
      }
      throw new ApiError((data && data.error) || res.statusText || "Request failed", data && data.code, res.status);
    }
    return data;
  }

  // ---------- toasts & dialogs ----------
  function toast(msg, kind) {
    const el = h("div", { class: "toast " + (kind || "") }, msg);
    document.getElementById("toasts").append(el);
    setTimeout(() => el.remove(), kind === "error" ? 6000 : 3500);
  }
  function showDialog(build) {
    return new Promise((resolve) => {
      fill($dialog);
      const close = (v) => { $dialog.close(); resolve(v); };
      $dialog.append(build(close));
      $dialog.onclose = () => resolve(undefined);
      $dialog.onclick = (e) => { if (e.target === $dialog) close(undefined); };
      $dialog.showModal();
      const first = $dialog.querySelector("input, select, button.primary, button.danger");
      if (first) first.focus();
    });
  }
  function confirmDialog(title, text, okLabel, danger) {
    return showDialog((close) => h("div", { class: "dlg" },
      h("h3", null, title), h("p", null, text),
      h("div", { class: "btns" },
        h("button", { class: "btn ghost", onclick: () => close(false) }, "Cancel"),
        h("button", { class: "btn " + (danger ? "danger" : "primary"), onclick: () => close(true) }, okLabel))));
  }
  function promptDialog(title, text, field) {
    return showDialog((close) => {
      const input = h("input", { class: "input", type: field.type || "text", value: field.value || "", placeholder: field.placeholder || "", autocomplete: field.autocomplete || "off", minlength: field.minlength, required: true });
      const form = h("form", { class: "dlg", onsubmit: (e) => { e.preventDefault(); close(input.value); } },
        h("h3", null, title), text ? h("p", null, text) : null,
        h("label", { class: "field" }, h("span", null, field.label), input),
        h("div", { class: "btns" },
          h("button", { type: "button", class: "btn ghost", onclick: () => close(undefined) }, "Cancel"),
          h("button", { type: "submit", class: "btn primary" }, field.ok || "Save")));
      return form;
    });
  }

  function busy(btn, fn) {
    return async (...args) => {
      if (btn.disabled) return;
      btn.disabled = true;
      try { await fn(...args); } finally { btn.disabled = false; }
    };
  }

  // ---------- auth flows ----------
  function signedOut(msg) {
    state.token = null; state.me = null;
    sessionSet(TOKEN_KEY, null); localSet(TOKEN_KEY, null);
    if (msg) toast(msg);
    render();
  }
  async function signIn(token, stay) {
    state.token = token;
    if (stay) localSet(TOKEN_KEY, token); else sessionSet(TOKEN_KEY, token);
    if (state.setup) state.setup.needsSetup = false;
    state.me = await api("GET", "/api/me");
    if (!location.hash || location.hash === "#/") location.hash = "#/overview";
    render();
  }
  async function signOut() {
    try { await api("POST", "/api/auth/logout"); } catch { /* token may already be gone */ }
    signedOut("Signed out.");
  }

  function authCard(title, lead, form) {
    const name = (state.setup && state.setup.name) || "StreamForge Sync";
    return h("div", { class: "auth" },
      h("div", { class: "auth-card" },
        h("div", { class: "brand" }, brandMark(), h("div", null, h("div", { class: "brand-name" }, name))),
        h("h1", null, title), h("p", { class: "lead" }, lead), form,
        h("div", { class: "auth-foot" }, "StreamForge Sync ", (state.setup && state.setup.version) || "")));
  }

  function viewSetup() {
    const err = h("div", { class: "form-error" });
    const u = h("input", { class: "input", name: "username", autocomplete: "username", required: true, autofocus: true, placeholder: "e.g. mo" });
    const p1 = h("input", { class: "input", type: "password", autocomplete: "new-password", required: true, minlength: 8 });
    const p2 = h("input", { class: "input", type: "password", autocomplete: "new-password", required: true, minlength: 8 });
    const btn = h("button", { class: "btn primary block", type: "submit" }, "Create admin account");
    const form = h("form", {
      onsubmit: (e) => { e.preventDefault(); submit(); },
    },
      h("label", { class: "field" }, h("span", null, "Username"), u),
      h("label", { class: "field" }, h("span", null, "Password"), p1),
      h("label", { class: "field" }, h("span", null, "Confirm password"), p2),
      err, btn);
    const submit = busy(btn, async () => {
      err.textContent = "";
      if (p1.value !== p2.value) { err.textContent = "Passwords don't match."; return; }
      try {
        const r = await api("POST", "/api/setup", { username: u.value.trim(), password: p1.value, device: { name: browserName(), platform: "web" } });
        await signIn(r.token);
        toast("Welcome! Your server is ready.", "ok");
      } catch (e) { err.textContent = e.message; }
    });
    return authCard("Set up your server", "Create the first account. It will be the administrator.", h("div", null, form,
      h("button", { class: "btn ghost block", type: "button", onclick: async () => { if (await restoreDialog("/api/setup/restore", false)) waitForRestart(); } }, "Restore a backup instead")));
  }

  function viewSignIn() {
    const err = h("div", { class: "form-error" });
    const u = h("input", { class: "input", autocomplete: "username", required: true, autofocus: true });
    const p = h("input", { class: "input", type: "password", autocomplete: "current-password", required: true });
    const c = h("input", { class: "input", autocomplete: "one-time-code", maxlength: "20", placeholder: "123456 or a recovery code" });
    const stay = h("input", { type: "checkbox", class: "chk", checked: installed });
    const codeRow = h("label", { class: "field", hidden: true }, h("span", null, "Code from your authenticator app"), c);
    const btn = h("button", { class: "btn primary block", type: "submit" }, "Sign in");
    const form = h("form", { onsubmit: (e) => { e.preventDefault(); submit(); } },
      h("label", { class: "field" }, h("span", null, "Username"), u),
      h("label", { class: "field" }, h("span", null, "Password"), p),
      codeRow, h("label", { class: "inline-check" }, stay, "Stay signed in on this device"), err, btn);
    const submit = busy(btn, async () => {
      err.textContent = "";
      try {
        const r = await api("POST", "/api/auth/login", { username: u.value.trim(), password: p.value, code: c.value.trim(), device: { name: browserName(), platform: "web" } });
        await signIn(r.token, stay.checked);
      } catch (e) {
        if (e.code === "code_required") {
          if (!codeRow.hidden) err.textContent = "That code isn't right, or it was already used.";
          codeRow.hidden = false; c.value = ""; c.focus();
        } else if (e.code === "no_account") {
          fill(err, "There is no account called “" + u.value.trim() + "” yet. ", h("button", { class: "linkish", type: "button", onclick: () => createAccount(u.value.trim()) }, "Create it"));
        } else { err.textContent = e.message; p.select(); }
      }
    });
    const createAccount = (name) => { state.signup = name; render(); };
    return authCard("Sign in", "Manage devices, pair a TV and control access.", h("div", null, form,
      state.setup && state.setup.openSignup ? h("button", { class: "btn ghost block", type: "button", onclick: () => createAccount(u.value.trim()) }, "Create an account") : null));
  }

  function viewSignUp() {
    const err = h("div", { class: "form-error", role: "alert" });
    const u = h("input", { class: "input", autocomplete: "username", required: true, value: state.signup });
    const p1 = h("input", { class: "input", type: "password", autocomplete: "new-password", required: true, minlength: 8 });
    const p2 = h("input", { class: "input", type: "password", autocomplete: "new-password", required: true, minlength: 8 });
    const btn = h("button", { class: "btn primary block", type: "submit" }, "Create account");
    const submit = busy(btn, async () => {
      err.textContent = "";
      if (p1.value !== p2.value) { err.textContent = "Passwords don't match."; return; }
      try {
        const r = await api("POST", "/api/auth/signup", { username: u.value.trim(), password: p1.value, device: { name: browserName(), platform: "web" } });
        state.signup = null;
        await signIn(r.token);
        toast("Welcome! Your account is ready.", "ok");
      } catch (e) { err.textContent = e.message; }
    });
    return authCard("Create an account", "It has its own library, progress and settings.", h("div", null,
      h("form", { onsubmit: (e) => { e.preventDefault(); submit(); } },
        h("label", { class: "field" }, h("span", null, "Username"), u),
        h("label", { class: "field" }, h("span", null, "Password (at least 8 characters)"), p1),
        h("label", { class: "field" }, h("span", null, "Confirm password"), p2), err, btn),
      h("button", { class: "btn ghost block", type: "button", onclick: () => { state.signup = null; render(); } }, "I have an account")));
  }

  // Opened from an invite link: #/invite?t=… (after the #, so it stays out of server logs).
  function viewInvite() {
    const token = qparam("t");
    const box = h("div", null, authCard("Invitation", "Checking your invite…", null));
    const leave = () => { location.hash = "#/"; render(); };
    api("GET", "/api/invite/" + enc(token)).then((inv) => {
      const err = h("div", { class: "form-error" });
      const u = h("input", { class: "input", autocomplete: "username", required: true });
      const p1 = h("input", { class: "input", type: "password", autocomplete: "new-password", required: true, minlength: 8 });
      const p2 = h("input", { class: "input", type: "password", autocomplete: "new-password", required: true, minlength: 8 });
      const btn = h("button", { class: "btn primary block", type: "submit" }, "Create account");
      const submit = busy(btn, async () => {
        err.textContent = "";
        if (p1.value !== p2.value) { err.textContent = "Passwords don't match."; return; }
        try {
          const r = await api("POST", "/api/invite/" + enc(token), { username: u.value.trim(), password: p1.value, device: { name: browserName(), platform: "web" } });
          location.hash = "#/account";
          await signIn(r.token);
          toast("Welcome! Your account is ready.", "ok");
        } catch (e) { err.textContent = e.message; }
      });
      fill(box, authCard("Create your account", "You're invited to " + inv.server + "." + (inv.guestUntil ? " This guest account works until " + fullDate(inv.guestUntil) + "." : ""),
        h("form", { onsubmit: (e) => { e.preventDefault(); submit(); } },
          h("label", { class: "field" }, h("span", null, "Username"), u),
          h("label", { class: "field" }, h("span", null, "Password"), p1),
          h("label", { class: "field" }, h("span", null, "Confirm password"), p2), err, btn)));
    }).catch((e) => fill(box, authCard("Invitation", e.message, h("button", { class: "btn block", type: "button", onclick: leave }, "Go to sign in"))));
    return box;
  }

  function browserName() {
    const ua = navigator.userAgent;
    const b = /Edg\//.test(ua) ? "Edge" : /Firefox\//.test(ua) ? "Firefox" : /Chrome\//.test(ua) ? "Chrome" : /Safari\//.test(ua) ? "Safari" : "Browser";
    const os = /iPhone|iPad/.test(ua) ? "iOS" : /Android/.test(ua) ? "Android" : /Mac OS X/.test(ua) ? "macOS" : /Windows/.test(ua) ? "Windows" : /Linux/.test(ua) ? "Linux" : "";
    return `Web admin · ${b}${os ? " on " + os : ""}`;
  }

  // ---------- shell ----------
  const ROUTES = [
    { id: "overview", label: "Overview", view: viewOverview },
    { id: "backups", label: "Backups", view: viewBackups, admin: true },
    { id: "devices", label: "Devices", view: viewDevices },
    { id: "pair", label: "Pair a TV", view: viewPair },
    { id: "playlists", label: "Playlists", view: viewPlaylists },
    { id: "channels", label: "Channels", view: viewChannels, hidden: true, parent: "playlists" },
    { id: "recordings", label: "Recordings", view: viewRecordings },
    { id: "history", label: "Watch history", view: viewHistory },
    { id: "lists", label: "Lists & requests", view: viewLists },
    { id: "messages", label: "Messages", view: viewMessages },
    { id: "users", label: "Users", view: viewUsers, admin: true },
    { id: "user", label: "User", view: viewUser, admin: true, hidden: true, parent: "users" },
    { id: "dispatcharr", label: "Dispatcharr", view: viewDispatcharr, admin: true },
    { id: "addons", label: "Addons", view: viewAddons, admin: true },
    { id: "defaults", label: "Default settings", view: viewDefaults, admin: true },
    { id: "activity", label: "Activity", view: viewActivity },
    { id: "account", label: "Account", view: viewAccount },
  ];

  function currentRoute() {
    const id = (location.hash.replace(/^#\/?/, "").split("?")[0]) || "overview";
    const isAdmin = state.me && state.me.user.role === "admin";
    return ROUTES.find((r) => r.id === id && (!r.admin || isAdmin)) || ROUTES[0];
  }

  function shell(route, content) {
    const me = state.me;
    const isAdmin = me.user.role === "admin";
    return h("div", { class: "shell" },
      h("aside", { class: "sidebar" },
        h("a", { class: "brand", href: "#/overview" }, brandMark(),
          h("div", null, h("div", { class: "brand-name" }, "StreamForge"), h("div", { class: "brand-sub" }, me.server.name))),
        h("nav", { class: "nav", "aria-label": "Main" },
          ROUTES.filter((r) => (!r.admin || isAdmin) && !r.hidden).map((r) => {
            const active = r.id === (route.parent || route.id);
            return h("a", { href: "#/" + r.id, class: active ? "active" : null, "aria-current": active ? "page" : null }, icon(r.id), r.label);
          })),
        h("div", { class: "sidebar-foot" },
          h("div", { class: "avatar", "aria-hidden": "true" }, me.user.username.slice(0, 1).toUpperCase()),
          h("div", { class: "who" }, h("b", null, me.user.username), h("small", null, me.user.role === "admin" ? "Administrator" : "Member")),
          inApp ? null : h("button", { class: "btn ghost sm", title: "Sign out", "aria-label": "Sign out", onclick: signOut }, icon("logout")))),
      h("main", { class: "main" }, content));
  }

  function pageHead(title, sub, actions) {
    return h("div", { class: "page-head" }, h("div", null, h("h1", null, title), sub ? h("p", null, sub) : null), actions || null);
  }

  // ---------- Overview ----------
  function viewOverview() {
    const root = h("div", null, pageHead("Overview", "What's synced for your account on " + state.me.server.name + "."));
    const body = h("div", null, h("div", { class: "card" }, h("div", { class: "empty" }, "Loading…")));
    root.append(body);
    if (state.me.user.role === "admin") { root.prepend(operationsPanel()); root.prepend(updateCard()); }
    (async () => {
      try {
        const [s, d] = await Promise.all([api("GET", "/api/stats"), api("GET", "/api/devices")]);
        const max = Math.max(1, ...s.collections.map((c) => c.count + c.deleted));
        const bars = s.collections.length ? h("div", { class: "bars" }, s.collections.map((c) => {
          const fill = h("div", { class: "bar-fill" });
          fill.style.width = Math.max(1, (c.count / max) * 100) + "%";
          return h("div", { class: "bar-row" },
            h("div", { class: "name", title: c.collection }, c.collection),
            h("div", { class: "bar-track" }, fill),
            h("div", { class: "num" }, num(c.count), c.deleted ? h("small", null, num(c.deleted) + " deleted") : null));
        })) : h("div", { class: "empty" }, "Nothing synced yet. Sign in from the StreamForge app to start syncing.");
        const lastDevice = d.devices.filter((x) => x.platform !== "web").sort((a, b) => b.lastSeenAt - a.lastSeenAt)[0];
        fill(body, 
          h("div", { class: "stats" },
            stat("Records", num(s.records), "across " + s.collections.length + " collections"),
            stat("Devices", num(s.devices), lastDevice ? "latest: " + lastDevice.name : "none paired yet"),
            stat("Last sync", s.lastSyncAt ? ago(s.lastSyncAt) : "never", s.lastSyncAt ? fullDate(s.lastSyncAt) : ""),
            stat("Revision", num(s.rev), "server change counter")),
          h("div", { class: "card" }, h("h2", null, "Collections"), h("p", { class: "sub" }, "Live records per collection. Deleted items are kept as tombstones for 180 days."), bars),
          h("div", { class: "card accent" },
            h("div", { class: "row" },
              h("div", { class: "field" }, h("h2", null, "Got a TV?"), h("p", { class: "sub" }, "Pair an Apple TV or Android TV with a short code — no typing passwords with a remote.")),
              h("a", { class: "btn primary", href: "#/pair" }, "Pair a TV"))));
      } catch (e) { fill(body, h("div", { class: "card" }, h("div", { class: "empty" }, e.message))); }
    })();
    return root;
  }
  function stat(label, value, hint) {
    return h("div", { class: "stat" }, h("div", { class: "label" }, label), h("div", { class: "value" }, value), h("div", { class: "hint" }, hint));
  }

  function updateCard() {
    const box = h("div", null);
    if (state.me.user.role === "admin") api("GET", "/api/admin/update").then((u) => {
      if (!u.available) return;
      fill(box, h("div", { class: "card" }, h("h2", null, "Version " + u.version + " is out"), h("p", { class: "sub" }, "This server runs " + u.current + ". With Docker Compose, update it with:"),
        h("pre", { class: "mono codes" }, "docker compose pull && docker compose up -d"),
        u.changes.length ? h("details", null, h("summary", null, "What changed"), h("ul", null, u.changes.map((c) => h("li", null, c)))) : null,
        h("p", null, h("a", { href: u.url, target: "_blank", rel: "noopener noreferrer" }, "Release page"))));
    }).catch(() => {});
    return box;
  }
  function operationsPanel() {
    const panel = h("div", { class: "card" }, h("h2", null, "Server health"), h("p", null, "Checking…"));
    api("GET", "/api/admin/operations").then(s => fill(panel, 
      h("div", { class: "card-head" }, h("h2", null, "Server health"), h("span", { class: "badge accent" }, "Database healthy · " + s.version)),
      h("div", { class: "stats" }, stat("Users", num(s.users), "server-wide"), stat("Recent devices", num(s.recentDevices), "seen in the last 15 minutes"),
        stat("Storage", (s.databaseBytes / 1048576).toFixed(1) + " MB", "database and write-ahead log"),
        stat("Last backup", s.lastBackupAt ? ago(s.lastBackupAt) : "None", "7 snapshots retained")),
      h("div", { class: "btns" }, h("a", { class: "btn", href: "#/backups" }, "Manage backups"),
        h("a", { class: "btn", href: "#/dispatcharr" }, "Test providers"), h("a", { class: "btn", href: "#/devices" }, "Device health")),
      h("p", { class: "sub" }, "Recent activity indicates contact with the server, not whether a device is watching.")))
      .catch(e => fill(panel, h("h2", null, "Server health"), h("p", { role: "alert" }, e.message)));
    return panel;
  }

  function providerTestButton(path) {
    const result = h("span", { class: "small muted", role: "status", "aria-live": "polite" });
    const button = h("button", { class: "btn sm", type: "button" }, "Test connection");
    button.addEventListener("click", busy(button, async () => {
      result.textContent = "Testing…";
      try { const r = await api("POST", path, {}); result.textContent = r.message + " (" + r.latencyMs + " ms)"; }
      catch(e) { result.textContent = e.message; }
    }));
    return h("div", null, button, result);
  }

  function viewBackups() {
    const list = h("div", null, loadingCard());
    const status = h("p", { role: "status", "aria-live": "polite" });
    const create = h("button", { class: "btn primary", type: "button" }, "Create backup");
    const daily = h("input", { type: "checkbox", class: "chk" });
    create.addEventListener("click", busy(create, async () => {
      status.textContent = "Creating a consistent snapshot…";
      try { await api("POST", "/api/admin/backups", {}); status.textContent = "Backup ready."; await load(); }
      catch(e) { status.textContent = e.message; }
    }));
    daily.addEventListener("change", async () => {
      daily.disabled = true;
      try { await api("PUT", "/api/admin/backups/schedule", { daily: daily.checked }); status.textContent = daily.checked ? "Daily backups enabled. The hourly scheduler creates the next due snapshot." : "Daily backups disabled."; }
      catch(e) { daily.checked = !daily.checked; status.textContent = e.message; }
      finally { daily.disabled = false; }
    });
    async function download(name, button) {
      if (inApp) { inApp.download("/api/admin/backups/" + enc(name), name); return; }
      button.disabled = true;
      try {
        const r = await fetch("/api/admin/backups/" + enc(name), { headers: { Authorization: "Bearer " + state.token }, cache: "no-store", credentials: "omit" });
        if (!r.ok) throw new Error("Download failed. Check your session and Secrets scope.");
        const url = URL.createObjectURL(await r.blob());
        const a = h("a", { href: url, download: name }); document.body.append(a); a.click(); a.remove(); setTimeout(() => URL.revokeObjectURL(url), 30000);
      } catch(e) { status.textContent = e.message; }
      finally { button.disabled = false; }
    }
    async function load() {
      try {
        const r = await api("GET", "/api/admin/backups"); daily.checked = r.daily;
        fill(list, ...(r.backups.length ? r.backups.map(b => {
          const button = h("button", { class: "btn", type: "button" }, "Download");
          button.addEventListener("click", () => download(b.name, button));
          return h("div", { class: "card" }, h("div", { class: "card-head" },
            h("div", null, h("h3", null, fullDate(b.createdAt)), h("p", { class: "sub" }, (b.size/1048576).toFixed(1) + " MB · " + b.name)), button));
        }) : [messageCard("No backups yet. Create your first snapshot above.")]));
      } catch(e) { fill(list, messageCard(e.message)); create.disabled = daily.disabled = true; }
    }
    load();
    return h("div", null, pageHead("Backups", "Database and matching encryption key. The newest seven snapshots are retained."),
      h("div", { class: "card" }, h("div", { class: "btns" }, create, h("label", null, daily, " Daily backups")), status,
        h("p", { class: "sub" }, "Backups contain credentials and sign-in tokens. Store downloaded archives privately. Keep a copy outside this server.")),
      list, offsiteCard(),
      h("div", { class: "card" }, h("h2", null, "Restore a backup"),
        h("p", { class: "sub" }, "Everything on this server goes back to how it was in the backup, also accounts, passwords and signed-in devices. Current data is saved as a backup first. The server restarts by itself."),
        h("button", { class: "btn danger", type: "button", onclick: async () => { if (await restoreDialog("/api/admin/restore", true)) waitForRestart(); } }, "Restore from a file")));
  }

  // ---------- Devices ----------
  function b64json(v) { return btoa(String.fromCharCode(...new TextEncoder().encode(JSON.stringify(v)))); }

  // Uploads a backup. Resolves to true once the server accepted it and is restarting.
  function restoreDialog(path, needPassword) {
    return showDialog((close) => {
      const file = h("input", { class: "input", type: "file", required: true, accept: ".zip,.sfbackup" });
      const phrase = h("input", { class: "input", type: "password", autocomplete: "off", placeholder: "only for .sfbackup files" });
      const pw = needPassword ? h("input", { class: "input", type: "password", autocomplete: "current-password", required: true }) : null;
      const err = h("div", { class: "form-error", role: "alert" });
      const btn = h("button", { class: "btn " + (needPassword ? "danger" : "primary"), type: "submit" }, "Restore");
      const submit = busy(btn, async () => {
        err.textContent = ""; btn.textContent = "Uploading and checking…";
        try {
          const headers = { "Content-Type": "application/octet-stream", "X-Restore": b64json({ password: pw ? pw.value : "", passphrase: phrase.value }) };
          if (state.token) headers.Authorization = "Bearer " + state.token;
          const res = await fetch(path, { method: "POST", headers, body: file.files[0], credentials: "omit", cache: "no-store" }).catch(() => { throw new Error("Can't reach the server."); });
          if (!res.ok) throw new Error(((await res.json().catch(() => null)) || {}).error || "The restore failed.");
          close(true);
        } catch (e) { err.textContent = e.message; btn.textContent = "Restore"; }
      });
      return h("form", { class: "dlg", onsubmit: (e) => { e.preventDefault(); submit(); } },
        h("h3", null, "Restore a backup"),
        h("label", { class: "field" }, h("span", null, "Backup file"), file),
        h("label", { class: "field" }, h("span", null, "Passphrase"), phrase),
        pw ? h("label", { class: "field" }, h("span", null, "Your password"), pw) : null, err,
        h("div", { class: "btns" }, h("button", { type: "button", class: "btn ghost", onclick: () => close(undefined) }, "Cancel"), btn));
    });
  }
  async function waitForRestart() {
    toast("Backup accepted. The server is restarting…");
    for (let i = 0; i < 60; i++) {
      await new Promise((ok) => setTimeout(ok, 1500));
      try { if ((await fetch("/healthz", { cache: "no-store" })).ok) break; } catch { /* still restarting */ }
    }
    sessionSet(TOKEN_KEY, null); localSet(TOKEN_KEY, null); location.reload();
  }

  function offsiteCard() {
    const box = h("div", null, "Loading…");
    let timer = null;
    async function load() {
      clearTimeout(timer);
      try {
        const o = await api("GET", "/api/admin/backups/offsite");
        if (o.on) {
          const off = h("button", { class: "btn danger", type: "button", onclick: async () => {
            if (!await confirmDialog("Stop copying backups?", "Copies that are already there stay.", "Stop", true)) return;
            try { await api("PUT", "/api/admin/backups/offsite", { off: true }); } catch (e) { toast(e.message, "error"); }
            load();
          } }, "Stop");
          fill(box, h("p", null, "Every new backup is copied to ", h("span", { class: "mono" }, o.url), "."),
            o.copying ? h("p", { role: "status" }, "Copying…") : null,
            o.error ? h("p", { class: "form-error" }, "Last copy failed: " + o.error + ". It's tried again every 10 minutes.") : null,
            o.lastAt ? h("p", { class: "muted small" }, "Last copy ", timeEl(o.lastAt), ", " + plural(o.copies, "copy").replace("copys", "copies") + " kept.") : null,
            h("div", { class: "btns" }, h("button", { class: "btn", type: "button", onclick: () => edit(o) }, "Change"), off));
          if (o.copying) timer = setTimeout(() => { if (box.isConnected) load(); }, 2000);
        } else fill(box, h("button", { class: "btn primary", type: "button", onclick: () => edit(o) }, "Set up"));
      } catch (e) { fill(box, e.message); }
    }
    async function edit(o) {
      const ok = await showDialog((close) => {
        const kind = h("select", { class: "input" }, h("option", { value: "webdav" }, "WebDAV (Nextcloud, NAS…)"), h("option", { value: "s3" }, "S3 (Backblaze B2, Cloudflare R2, MinIO…)"));
        kind.value = o.kind || "webdav";
        const inp = (type, value, extra) => h("input", Object.assign({ class: "input", type, value: value || "", autocomplete: "off", spellcheck: "false" }, extra));
        const url = inp("url", o.url, { required: true }), user = inp("text", o.user), pw = inp("password", "", { autocomplete: "new-password", placeholder: o.on ? "saved, leave empty to keep it" : "" });
        const region = inp("text", o.region), phrase = inp("password", "", { autocomplete: "new-password", minlength: 10, required: !o.on, placeholder: o.on ? "saved, leave empty to keep it" : "at least 10 characters" });
        const userL = h("span"), pwL = h("span"), regionRow = h("label", { class: "field" }, h("span", null, "Region"), region);
        const sync = () => { const s3 = kind.value === "s3"; userL.textContent = s3 ? "Access key" : "Username"; pwL.textContent = s3 ? "Secret key" : "Password"; url.placeholder = s3 ? "https://server/bucket/folder" : "https://server/path/to/folder"; region.placeholder = "us-east-1"; regionRow.hidden = !s3; };
        kind.addEventListener("change", sync); sync();
        const err = h("div", { class: "form-error", role: "alert" }), btn = h("button", { class: "btn primary", type: "submit" }, "Test and save");
        const submit = busy(btn, async () => {
          err.textContent = "";
          try { await api("PUT", "/api/admin/backups/offsite", { kind: kind.value, url: url.value.trim(), user: user.value.trim(), password: pw.value, region: region.value.trim(), passphrase: phrase.value }); close(true); }
          catch (e) { err.textContent = e.message; }
        });
        return h("form", { class: "dlg", onsubmit: (e) => { e.preventDefault(); submit(); } }, h("h3", null, "Copy backups to another place"),
          h("label", { class: "field" }, h("span", null, "Type"), kind), h("label", { class: "field" }, h("span", null, "Address of an existing folder"), url),
          h("label", { class: "field" }, userL, user), h("label", { class: "field" }, pwL, pw), regionRow,
          h("label", { class: "field" }, h("span", null, "Passphrase"), phrase),
          h("p", { class: "sub" }, "Copies are encrypted with the passphrase. Keep it somewhere else: without it a copy can't be restored."), err,
          h("div", { class: "btns" }, h("button", { type: "button", class: "btn ghost", onclick: () => close(undefined) }, "Cancel"), btn));
      });
      if (ok) { toast("Saved. The newest backup is being copied.", "ok"); load(); }
    }
    load();
    return h("div", { class: "card" }, h("h2", null, "Copies in another place"), h("p", { class: "sub" }, "If this server's disk dies, its backups go with it. Turn on daily backups above and each one is copied; the newest seven stay."), box);
  }

  // A button that shows errors as a toast and can't be pressed twice.
  function actBtn(label, cls, fn) {
    const b = h("button", { class: "btn " + cls, type: "button" }, label);
    b.addEventListener("click", busy(b, async () => { try { await fn(); } catch (e) { toast(e.message, "error"); } }));
    return b;
  }
  function gb(bytes) { return bytes >= 1073741824 ? (bytes / 1073741824).toFixed(1) + " GB" : Math.max(bytes ? 1 : 0, Math.round(bytes / 1048576)) + " MB"; }
  function clock(ms) { return new Date(ms).toLocaleString(undefined, { weekday: "short", day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" }); }
  function duration(secs) { const m = Math.round(secs / 60); return m < 60 ? m + " min" : Math.floor(m / 60) + " h" + (m % 60 ? " " + (m % 60) + " min" : ""); }

  // ---------- recordings ----------
  function viewRecordings() {
    const plan = h("div", null), rules = h("div", null), list = h("div", null, loadingCard()), space = h("div", null);
    const isAdmin = state.me.user.role === "admin";
    let timer = null, planned = false;
    async function load() {
      clearTimeout(timer);
      try {
        const [r, series] = await Promise.all([api("GET", "/api/recordings"), api("GET", "/api/record/rules")]);
        fill(rules, series.rules.length ? h("div", { class: "card" }, h("h2", null, "Series"), series.rules.map(ruleRow)) : "");
        fill(list, ...(r.recordings.length ? r.recordings.map(row) : [messageCard("No recordings yet.")]));
        if (!planned) { planned = true; if (r.allowed) fill(plan, planCard()); else fill(plan, messageCard("The admin hasn't allowed recording for users.")); }
        fill(space, spaceCard(r));
        if (r.recordings.some((x) => x.status === "recording" || (x.status === "scheduled" && x.startAt < Date.now() + 60000))) timer = setTimeout(() => { if (list.isConnected) load(); }, 5000);
      } catch (e) { fill(list, messageCard(e.message)); }
    }
    function ruleRow(x) {
      return h("div", { class: "edit-row" }, h("span", { class: "grow" }, h("b", null, x.title), " ", h("span", { class: "muted small" }, x.channel + " · " + (x.planned ? x.planned + " planned" : "none planned yet") + (x.keep ? " · keeps the newest " + x.keep : "")),
        x.error ? h("div", { class: "form-error" }, "Not planning: " + x.error + ".") : null),
        actBtn("Keep…", "sm", async () => {
          const v = await formDialog(x.title, "When a new episode is recorded, older ones are deleted. 0 keeps all.", [{ key: "keep", label: "Newest episodes to keep", type: "number", value: x.keep }]);
          if (v) { await api("POST", "/api/record/rules", { serverId: x.serverId, channelId: x.channelId, channel: x.channel, title: x.title, keep: v.keep || 0 }); load(); }
        }),
        actBtn("Stop", "sm danger", async () => {
          if (!await confirmDialog("Stop recording " + x.title + "?", "Planned episodes are cancelled. Recorded ones stay.", "Stop", true)) return;
          await api("DELETE", "/api/record/rules/" + enc(x.id)); load();
        }));
    }
    function row(x) {
      const label = { scheduled: "Planned", recording: "Recording now", done: "Recorded", partial: "Not complete", failed: "Failed" }[x.status];
      const cls = { recording: "danger", done: "ok", failed: "danger" }[x.status] || "";
      return h("div", { class: "card" }, h("div", { class: "card-head" },
        h("div", null, h("h3", null, x.title), h("p", { class: "sub" }, x.channel + " · " + clock(x.startAt) + " to " + new Date(x.stopAt).toLocaleTimeString(undefined, { hour: "2-digit", minute: "2-digit" }) + (x.bytes ? " · " + gb(x.bytes) : ""))),
        h("div", { class: "btns" },
          x.path && x.status !== "recording" ? h("a", { class: "btn sm", href: x.path, download: x.title.replace(/[^\p{L}\p{N} ._-]+/gu, "") + "." + x.path.split(".").pop() }, "Download") : null,
          x.status === "recording" ? actBtn("Stop", "sm", async () => { await api("POST", "/api/recordings/" + enc(x.id) + "/stop", {}); setTimeout(load, 500); }) : null,
          actBtn(x.status === "scheduled" ? "Cancel" : "Delete", "sm danger", async () => {
            if (x.status !== "scheduled" && x.bytes && !await confirmDialog("Delete " + x.title + "?", "The recording is deleted from the server.", "Delete", true)) return;
            await api("DELETE", "/api/recordings/" + enc(x.id)); load();
          }))),
        h("p", null, h("span", { class: "badge " + cls }, label), x.error ? h("span", { class: "muted small" }, " " + x.error) : null));
    }
    function planCard() {
      const src = h("select", { class: "input" }), find = h("input", { class: "input", type: "search", placeholder: "Find a channel", autocomplete: "off" });
      const chans = h("div", { class: "picker" }), step = h("div", null), err = h("div", { class: "form-error", role: "alert" });
      let channels = [];
      const show = () => {
        const q = find.value.trim().toLowerCase();
        const hits = channels.filter((c) => !q || c.name.toLowerCase().includes(q) || String(c.num) === q);
        fill(chans, ...hits.slice(0, 40).map((c) => h("button", { class: "btn sm", type: "button", onclick: () => choose(c) }, c.name)), hits.length > 40 ? h("span", { class: "muted small" }, "and " + (hits.length - 40) + " more, keep typing") : "");
      };
      const pick = async () => {
        err.textContent = ""; fill(step); channels = []; fill(chans, "Loading channels…");
        try { channels = (await api("GET", "/api/record/sources/" + enc(src.value) + "/channels")).channels; show(); } catch (e) { fill(chans); err.textContent = e.message; }
      };
      async function choose(c) {
        fill(step, h("p", null, "Loading the guide of " + c.name + "…"));
        const id = src.value;
        const save = async (title, startAt, stopAt, pad) => { await api("POST", "/api/recordings", { serverId: id, channelId: c.id, channel: c.name, title, startAt, stopAt, pad }); toast("Recording planned.", "ok"); fill(step); load(); };
        let list = [];
        try { list = (await api("GET", "/api/record/sources/" + enc(id) + "/channels/" + c.id + "/guide")).programmes; } catch { /* times can be typed */ }
        const local = (ms) => { const d = new Date(ms - new Date(ms).getTimezoneOffset() * 60000); return d.toISOString().slice(0, 16); };
        const from = h("input", { class: "input", type: "datetime-local", value: local(Date.now()) }), to = h("input", { class: "input", type: "datetime-local", value: local(Date.now() + 3600000) }), title = h("input", { class: "input", placeholder: c.name, maxlength: "200" });
        fill(step, h("h3", null, c.name),
          list.length ? h("div", { class: "picker tall" }, list.map((p) => h("div", { class: "row invite-row" }, h("span", null, h("b", null, p.title || "Programme"), " ", h("span", { class: "muted small" }, clock(p.startAt))), actBtn("Record", "sm", () => save(p.title, p.startAt, p.stopAt, true)),
            p.title ? actBtn("Series", "sm", async () => {
              const x = await api("POST", "/api/record/rules", { serverId: id, channelId: c.id, channel: c.name, title: p.title });
              toast("Recording every " + p.title + ". " + x.planned + " planned so far.", "ok"); fill(step); load();
            }) : null))) : h("p", { class: "muted small" }, "No guide for this channel."),
          h("details", null, h("summary", null, "Choose the times yourself"), h("div", { class: "row" }, h("label", { class: "field" }, h("span", null, "From"), from), h("label", { class: "field" }, h("span", null, "To"), to)),
            h("label", { class: "field" }, h("span", null, "Name"), title), actBtn("Plan recording", "primary", () => save(title.value.trim(), new Date(from.value).getTime(), new Date(to.value).getTime(), false))));
      }
      src.addEventListener("change", pick); find.addEventListener("input", show);
      const card = h("div", { class: "card" }, h("h2", null, "Plan a recording"), h("p", { class: "sub" }, "It runs on this server, also when every app is closed. Programmes are recorded from a minute before until three minutes after. Series records every airing; repeats are left out when the guide names or numbers the episodes."),
        h("div", { class: "row" }, h("label", { class: "field" }, h("span", null, "Source"), src), h("label", { class: "field" }, h("span", null, "Channel"), find)), chans, err, step);
      api("GET", "/api/record/sources").then((r) => {
        const ok = r.sources.filter((s) => s.ok), no = r.sources.filter((s) => !s.ok);
        if (no.length) card.append(h("p", { class: "muted small" }, no.map((s) => s.name).join(", ") + ": needs an XC password to be recorded here. Dispatcharr's own recordings still work from the app."));
        if (!ok.length) { fill(chans, "Add a playlist or a Dispatcharr server with an XC sign-in first."); return; }
        fill(src, ...ok.map((s) => h("option", { value: s.id }, s.name))); pick();
      }).catch((e) => { err.textContent = e.message; });
      return card;
    }
    function spaceCard(r) {
      if (!isAdmin) return h("p", { class: "muted small" }, gb(r.usedBytes) + " of " + r.limitGb + " GB used by all recordings.");
      const limit = h("input", { class: "input", type: "number", min: "1", value: String(r.limitGb) }), members = h("input", { type: "checkbox", class: "chk", checked: r.members });
      return h("div", { class: "card" }, h("h2", null, "Space and access"), h("p", { class: "sub" }, gb(r.usedBytes) + " used. Recording stops when the limit is reached or less than 2 GB is free on the disk."),
        h("div", { class: "row" }, h("label", { class: "field" }, h("span", null, "Limit in GB"), limit)), h("label", { class: "inline-check" }, members, "Let users who aren't admins record too"),
        h("div", { class: "btns" }, actBtn("Save", "primary", async () => { await api("PUT", "/api/admin/recordings", { limitGb: Number(limit.value), members: members.checked }); toast("Saved.", "ok"); load(); })));
    }
    load();
    return h("div", null, pageHead("Recordings", "Live TV recorded on this server. Watch it in the app, on any device, under Recordings."), plan, rules, list, space);
  }

  // ---------- watch history and limits ----------
  function viewHistory() {
    const box = h("div", null, loadingCard());
    const isAdmin = state.me.user.role === "admin", who = h("select", { class: "input", "aria-label": "User" });
    const q = () => (who.value && who.value !== state.me.user.id ? "?user=" + enc(who.value) : "");
    async function load() {
      try {
        const r = await api("GET", "/api/history" + q());
        const name = (id) => (r.profiles.find((p) => p.id === id) || { name: "Deleted profile" }).name;
        const days = [];
        for (let i = 13; i >= 0; i--) { const d = new Date(Date.now() - i * 86400000); const key = new Date(d - d.getTimezoneOffset() * 60000).toISOString().slice(0, 10); days.push({ key, label: d.toLocaleDateString(undefined, { weekday: "short", day: "numeric" }), secs: r.days.filter((x) => x.day === key).reduce((n, x) => n + x.seconds, 0) }); }
        const max = Math.max(1, ...days.map((d) => d.secs));
        fill(box, 
          h("div", { class: "card" }, h("h2", null, "Last 14 days"), h("p", { class: "sub" }, duration(days.reduce((n, d) => n + d.secs, 0)) + " in total, live TV included."),
            h("div", { class: "bars" }, days.map((d) => { const f = h("div", { class: "bar-fill" }); f.style.width = (d.secs ? Math.max(1, (d.secs / max) * 100) : 0) + "%"; return h("div", { class: "bar-row" }, h("div", { class: "name" }, d.label), h("div", { class: "bar-track" }, d.secs ? f : null), h("div", { class: "num" }, d.secs ? duration(d.secs) : "–")); }))),
          h("div", { class: "card" }, h("h2", null, "Profiles and limits"), h("p", { class: "sub" }, "A limit counts on all devices together. Give your own profile a PIN in the app, or a child can switch to it."),
            r.profiles.map((p) => {
              const l = p.limits, parts = [];
              if (l.minutes) parts.push(duration(l.minutes * 60) + " a day");
              if (l.from) parts.push(l.from + " to " + l.to);
              return h("div", { class: "row invite-row" }, h("span", null, h("b", null, p.name || "Profile"), p.kids ? h("span", { class: "badge" }, "Kids") : null, h("div", { class: "muted small" }, (p.today ? duration(p.today) + " today" : "Nothing today") + " · " + (parts.join(", ") || "no limit") + (p.now.allowed ? "" : " · blocked now"))),
                h("div", { class: "btns" }, l.minutes ? actBtn("+30 min today", "sm", async () => { await api("PUT", "/api/limits/" + enc(p.id) + q(), { addToday: 30 }); load(); }) : null, actBtn("Limits", "sm", () => limits(p))));
            })),
          h("div", { class: "card" }, h("h2", null, "Watched in the last 30 days"),
            r.items.length ? r.items.slice(0, 100).map((x) => h("div", { class: "row invite-row" }, h("span", null, h("b", null, x.title || "Untitled"), x.detail ? h("div", { class: "small" }, x.detail) : null, h("div", { class: "muted small" }, name(x.profile) + " · " + ({ live: "Live TV", movie: "Film", series: "Series" }[x.kind] || "Other") + " · " + clock(x.lastAt))), h("span", null, duration(x.seconds)))) : h("div", { class: "empty" }, "Nothing yet. It fills up while the updated apps play something."),
            !q() && r.items.length ? h("div", { class: "btns" }, actBtn("Clear history", "danger", async () => { if (await confirmDialog("Clear your watch history?", "Titles and times are deleted. Where you stopped in films and series stays.", "Clear", true)) { await api("DELETE", "/api/history"); load(); } })) : null));
      } catch (e) { fill(box, messageCard(e.message)); }
    }
    async function limits(p) {
      const ok = await showDialog((close) => {
        const min = h("input", { class: "input", type: "number", min: "0", max: "1440", value: p.limits.minutes ? String(p.limits.minutes) : "", placeholder: "no limit" });
        const from = h("input", { class: "input", type: "time", value: p.limits.from || "" }), to = h("input", { class: "input", type: "time", value: p.limits.to || "" });
        const err = h("div", { class: "form-error", role: "alert" }), zone = p.limits.zone || Intl.DateTimeFormat().resolvedOptions().timeZone || "UTC";
        const btn = h("button", { class: "btn primary", type: "submit" }, "Save");
        const submit = busy(btn, async () => { err.textContent = ""; try { await api("PUT", "/api/limits/" + enc(p.id) + q(), { minutes: Number(min.value) || 0, from: from.value.slice(0, 5), to: to.value.slice(0, 5), zone }); close(true); } catch (e) { err.textContent = e.message; } });
        return h("form", { class: "dlg", onsubmit: (e) => { e.preventDefault(); submit(); } }, h("h3", null, "Limits for " + (p.name || "this profile")),
          h("label", { class: "field" }, h("span", null, "Minutes a day"), min),
          h("div", { class: "row" }, h("label", { class: "field" }, h("span", null, "Allowed from"), from), h("label", { class: "field" }, h("span", null, "until"), to)),
          h("p", { class: "sub" }, "Leave a field empty for no limit. Times are in " + zone + "."), err,
          h("div", { class: "btns" }, h("button", { type: "button", class: "btn ghost", onclick: () => close(undefined) }, "Cancel"), btn));
      });
      if (ok) load();
    }
    who.addEventListener("change", load);
    if (isAdmin) api("GET", "/api/users").then((r) => { fill(who, ...r.users.map((u) => h("option", { value: u.id }, u.username))); who.value = state.me.user.id; }).catch(() => {});
    load();
    return h("div", null, pageHead("Watch history", isAdmin ? "What was watched and for how long." : "What you watched and for how long. The admin can see it too.", isAdmin ? h("div", null, who) : null), box);
  }

  // ---------- shared lists and requests ----------
  function titleLine(t) { return h("span", null, t.imdbId ? h("a", { href: "https://www.imdb.com/title/" + t.imdbId + "/", target: "_blank", rel: "noopener noreferrer" }, t.title) : t.title, h("span", { class: "muted small" }, (t.year ? " " + t.year : "") + (t.type === "series" ? " · Series" : ""))); }
  function searchTitle(heading, ok) {
    return showDialog((close) => {
      const q = h("input", { class: "input", type: "search", placeholder: "Film or series", autocomplete: "off" }), out = h("div", { class: "picker tall" });
      const btn = h("button", { class: "btn primary", type: "submit" }, "Search");
      const find = busy(btn, async () => { fill(out, "Searching…"); try { const r = await api("GET", "/api/titles?q=" + enc(q.value.trim())); fill(out, ...(r.titles.length ? r.titles.map((t) => h("div", { class: "row invite-row" }, titleLine(t), h("button", { class: "btn sm", type: "button", onclick: () => close(t) }, ok))) : ["Nothing found."])); } catch (e) { fill(out, e.message); } });
      return h("form", { class: "dlg", onsubmit: (e) => { e.preventDefault(); find(); } }, h("h3", null, heading), h("div", { class: "row" }, h("div", { class: "field" }, q), btn), out, h("div", { class: "btns" }, h("button", { type: "button", class: "btn ghost", onclick: () => close(undefined) }, "Cancel")));
    });
  }
  function viewLists() {
    const lists = h("div", null, loadingCard()), reqs = h("div", null, loadingCard());
    const isAdmin = state.me.user.role === "admin";
    async function editList(l) {
      const v = await formDialog(l ? "Change " + l.name : "New shared list", "Everyone on the list sees it in their app and can add to it.", [
        { key: "name", label: "Name", value: l ? l.name : "", required: true, placeholder: "e.g. Movie night" },
        { key: "members", label: "Usernames, with commas", value: l ? l.members.slice(1).join(", ") : "", placeholder: "sara, tom" }]);
      if (!v) return;
      await api(l ? "PATCH" : "POST", "/api/lists" + (l ? "/" + enc(l.id) : ""), { name: v.name, members: v.members.split(",").map((x) => x.trim()).filter(Boolean) }); loadLists();
    }
    async function loadLists() {
      try {
        const r = await api("GET", "/api/lists");
        fill(lists, ...(r.lists.length ? r.lists.map((l) => {
          const base = "/api/lists/" + enc(l.id);
          return h("div", { class: "card" }, h("div", { class: "card-head" }, h("div", null, h("h3", null, l.name), h("p", { class: "sub" }, l.members.join(", "))),
            h("div", { class: "btns" }, actBtn("Add title", "sm primary", async () => { const t = await searchTitle("Add to " + l.name, "Add"); if (t) { await api("POST", base + "/items", { item: t }); loadLists(); } }),
              l.mine ? actBtn("Change", "sm", () => editList(l)) : null,
              actBtn(l.mine ? "Delete" : "Leave", "sm danger", async () => { if (await confirmDialog((l.mine ? "Delete " : "Leave ") + l.name + "?", l.mine ? "It disappears for everyone on it." : "You no longer see it.", l.mine ? "Delete" : "Leave", true)) { await api("DELETE", base); loadLists(); } }))),
            l.items.length ? l.items.map((x) => h("div", { class: "row invite-row" }, h("span", null, titleLine(x.item), h("div", { class: "muted small" }, "added by " + x.addedBy)), actBtn("Remove", "sm", async () => { await api("POST", base + "/items", { item: x.item, remove: true }); loadLists(); }))) : h("p", { class: "muted small" }, "Empty."));
        }) : [messageCard("No shared lists yet.")]));
      } catch (e) { fill(lists, messageCard(e.message)); }
    }
    async function loadReqs() {
      try {
        const r = await api("GET", "/api/requests");
        const word = { open: "Waiting", approved: "Approved", added: "Ready to watch", declined: "Declined" };
        fill(reqs, h("div", { class: "card" }, r.requests.length ? r.requests.map((q) => {
          const answer = async (status, title) => {
            let text = "";
            if (status === "declined") { const v = await formDialog(title, "They get your answer as a message.", [{ key: "a", label: "Reason (optional)" }], "Decline"); if (!v) return; text = v.a; }
            await api("PATCH", "/api/requests/" + enc(q.id), { status, answer: text }); loadReqs();
          };
          return h("div", { class: "row invite-row" }, h("span", null, titleLine(q.item), h("div", { class: "muted small" }, (isAdmin ? q.user + " · " : "") + ago(q.createdAt) + (q.note ? " · “" + q.note + "”" : "")), h("div", null, h("span", { class: "badge " + ({ added: "ok", declined: "danger" }[q.status] || "") }, word[q.status]), q.answer ? h("span", { class: "muted small" }, " " + q.answer) : null)),
            h("div", { class: "btns" },
              isAdmin && q.status === "open" ? [actBtn("Approve", "sm primary", () => answer("approved")), actBtn("Decline", "sm", () => answer("declined", "Decline " + q.item.title))] : null,
              isAdmin && (q.status === "open" || q.status === "approved") ? actBtn("It's there", "sm", () => answer("added")) : null,
              q.mine || isAdmin ? actBtn("Delete", "sm ghost", async () => { await api("DELETE", "/api/requests/" + enc(q.id)); loadReqs(); }) : null));
        }) : h("div", { class: "empty" }, "No requests.")));
      } catch (e) { fill(reqs, messageCard(e.message)); }
    }
    loadLists(); loadReqs();
    return h("div", null, pageHead("Lists & requests", "Watchlists you share with other users, and films or series people ask for."),
      h("div", { class: "page-head" }, h("h2", null, "Shared lists"), actBtn("New list", "", () => editList(null))), lists,
      h("div", { class: "page-head" }, h("h2", null, "Requests"), actBtn("Ask for a title", "", async () => { const t = await searchTitle("Ask for a film or series", "Ask"); if (t) { await api("POST", "/api/requests", { item: t }); toast("Request sent.", "ok"); loadReqs(); } })), reqs);
  }

  // ---------- messages ----------
  function viewMessages() {
    const mine = h("div", null, loadingCard()), server = h("div", null);
    const act = (label, cls, fn) => { const b = h("button", { class: "btn " + cls, type: "button" }, label); b.addEventListener("click", busy(b, async () => { try { await fn(); } catch (e) { toast(e.message, "error"); } })); return b; };
    const isAdmin = state.me.user.role === "admin";
    async function load() {
      try {
        const m = await api("GET", "/api/me/notify");
        const check = (key, label) => { const c = h("input", { type: "checkbox", class: "chk", checked: m[key] }); c.addEventListener("change", async () => { try { await api("PUT", "/api/me/notify", { [key]: c.checked }); } catch (e) { c.checked = !c.checked; toast(e.message, "error"); } }); return h("div", null, h("label", { class: "inline-check" }, c, label)); };
        const none = !m.telegramBot && !m.emailAvailable;
        fill(mine, 
          h("div", { class: "card" }, h("h2", null, "Where to reach you"),
            none ? h("p", { class: "sub" }, isAdmin ? "First set up Telegram or email for this server below." : "The admin hasn't set up Telegram or email on this server yet.") : null,
            m.telegramBot || m.telegramOn ? h("div", { class: "row invite-row" }, h("span", null, h("b", null, "Telegram "), h("span", { class: "muted small" }, m.telegramOn ? "connected" + (m.telegram ? " as " + m.telegram : "") : "not connected")),
              m.telegramOn ? act("Disconnect", "sm", async () => { await api("PUT", "/api/me/notify", { removeTelegram: true }); load(); }) : act("Connect", "sm primary", connectTelegram)) : null,
            m.emailAvailable || m.email ? h("div", { class: "row invite-row" }, h("span", null, h("b", null, "Email "), h("span", { class: "muted small" }, m.email || "not connected")),
              m.email ? act("Remove", "sm", async () => { await api("PUT", "/api/me/notify", { removeEmail: true }); load(); }) : act("Connect", "sm primary", connectEmail)) : null,
            m.telegramOn || m.email ? act("Send a test", "", async () => { await api("POST", "/api/me/notify/test", {}); toast("Test sent.", "ok"); }) : null),
          h("div", { class: "card" }, h("h2", null, "Tell me about"),
            check("episodes", "New episodes of series on my watchlist or watched in the last 60 days"),
            check("requests", isAdmin ? "Requests from users, and answers to mine" : "Answers to my requests"),
            check("problems", isAdmin ? "Problems: playlists, guides, Dispatcharr, backups, and new server versions" : "Problems with my playlists")));
      } catch (e) { fill(mine, messageCard(e.message)); }
    }
    async function connectTelegram() {
      const { link } = await api("POST", "/api/me/notify/telegram", {});
      await showDialog((close) => {
        const err = h("div", { class: "form-error", role: "alert" }), btn = h("button", { class: "btn primary", type: "button" }, "Done");
        btn.addEventListener("click", busy(btn, async () => { err.textContent = ""; try { await api("POST", "/api/me/notify/telegram", { confirm: true }); toast("Telegram connected.", "ok"); close(true); } catch (e) { err.textContent = e.message; } }));
        return h("div", { class: "dlg" }, h("h3", null, "Connect Telegram"), h("p", null, "1. ", h("a", { href: link, target: "_blank", rel: "noopener noreferrer" }, "Open the bot in Telegram"), " and press Start."), h("p", null, "2. Come back and press Done."), err,
          h("div", { class: "btns" }, h("button", { class: "btn ghost", type: "button", onclick: () => close(undefined) }, "Cancel"), btn));
      });
      load();
    }
    async function connectEmail() {
      const email = await promptDialog("Connect email", "We send a code to this address.", { label: "Email address", type: "email", autocomplete: "email", ok: "Send code" });
      if (!email) return;
      await api("POST", "/api/me/notify/email", { email });
      const code = await promptDialog("Connect email", "Type the code from the message.", { label: "Code", autocomplete: "one-time-code", ok: "Confirm" });
      if (!code) return;
      await api("POST", "/api/me/notify/email", { code }); toast("Email connected.", "ok"); load();
    }
    async function loadServer() {
      const s = await api("GET", "/api/admin/notify");
      const token = h("input", { class: "input", type: "password", autocomplete: "off", placeholder: s.telegramBot ? "saved" : "123456:ABC…" });
      const inp = (value, extra) => h("input", Object.assign({ class: "input", value: value || "", autocomplete: "off", spellcheck: "false" }, extra));
      const host = inp(s.smtpHost, { placeholder: "smtp.example.com" }), port = inp(s.smtpPort ? String(s.smtpPort) : "587", { type: "number", min: "1", max: "65535" });
      const user = inp(s.smtpUser), pw = inp("", { type: "password", autocomplete: "new-password", placeholder: s.smtpPasswordSet ? "saved, leave empty to keep it" : "" }), from = inp(s.smtpFrom, { placeholder: "you@example.com" });
      const save = async (body, msg) => { await api("PUT", "/api/admin/notify", body); toast(msg, "ok"); loadServer(); load(); };
      fill(server, 
        h("div", { class: "card" }, h("h2", null, "Telegram for this server"), h("p", { class: "sub" }, "In Telegram, write to @BotFather, send /newbot, and paste the token it gives you."),
          s.telegramBot ? h("p", null, "Bot: @" + s.telegramBot) : null,
          h("label", { class: "field" }, h("span", null, "Bot token"), token),
          h("div", { class: "btns" }, s.telegramBot ? act("Turn off", "danger", () => save({ telegramToken: "" }, "Telegram is off.")) : null, act("Save", "primary", async () => { if (token.value.trim()) await save({ telegramToken: token.value.trim() }, "Telegram is ready."); }))),
        h("div", { class: "card" }, h("h2", null, "Email for this server"), h("p", { class: "sub" }, "The outgoing mail server of your provider. Many need an app password."),
          h("div", { class: "row" }, h("label", { class: "field" }, h("span", null, "Mail server"), host), h("label", { class: "field" }, h("span", null, "Port"), port)),
          h("div", { class: "row" }, h("label", { class: "field" }, h("span", null, "Username"), user), h("label", { class: "field" }, h("span", null, "Password"), pw)),
          h("label", { class: "field" }, h("span", null, "Sender address"), from),
          h("div", { class: "btns" }, s.smtpHost ? act("Turn off", "danger", () => save({ smtpHost: "" }, "Email is off.")) : null,
            act("Save", "primary", () => save({ smtpHost: host.value.trim(), smtpPort: Number(port.value), smtpUser: user.value.trim(), smtpPassword: pw.value, smtpFrom: from.value.trim() }, "Email is ready. Connect your address above to test it.")))));
    }
    load();
    if (isAdmin) loadServer().catch((e) => fill(server, messageCard(e.message)));
    return h("div", null, pageHead("Messages", "Get a message on Telegram or by email when something needs you."), mine, server);
  }

  function viewDevices() {
    const isAdmin = state.me.user.role === "admin";
    let targetUser = new URLSearchParams(location.hash.split("?")[1] || "").get("user") || "";
    const list = h("div", { class: "devices" }, h("div", { class: "card" }, h("div", { class: "empty" }, "Loading…")));
    const toolbar = h("div", { class: "toolbar" }, h("a", { class: "btn primary", href: "#/pair" }, icon("pair"), "Pair a TV"));
    const root = h("div", null, pageHead("Devices", "Every app or browser signed in to your account. Revoke anything you don't recognise.", toolbar), list);

    if (isAdmin) {
      const sel = h("select", { class: "input", "aria-label": "Show devices of user", onchange: () => { targetUser = sel.value; location.hash = "#/devices" + (sel.value ? "?user=" + encodeURIComponent(sel.value) : ""); } },
        h("option", { value: "" }, "My devices"));
      toolbar.prepend(sel);
      api("GET", "/api/users").then((r) => {
        for (const u of r.users) if (u.id !== state.me.user.id) sel.append(h("option", { value: u.id }, u.username + "'s devices"));
        sel.value = targetUser;
      }).catch(() => {});
    }

    async function load() {
      try {
        const r = await api("GET", "/api/devices" + (targetUser ? "?user=" + encodeURIComponent(targetUser) : ""));
        const devs = r.devices.sort((a, b) => (b.current - a.current) || (b.lastSeenAt - a.lastSeenAt));
        fill(list, ...(devs.length ? devs.map(deviceCard) : [h("div", { class: "card" }, h("div", { class: "empty" }, "No devices."))]));
      } catch (e) { fill(list, h("div", { class: "card" }, h("div", { class: "empty" }, e.message))); }
    }

    function deviceCard(d) {
      const titleBox = h("div", { class: "device-title" });
      const renderTitle = () => fill(titleBox, 
        h("span", null, d.name),
        d.current ? h("span", { class: "badge accent" }, "This device") : null);
      renderTitle();

      const scopeBtns = SCOPES.map((s) => {
        const b = h("button", { class: "scope" + (d.scopes.includes(s.id) ? " on" : ""), type: "button", title: s.hint, "aria-pressed": String(d.scopes.includes(s.id)) }, s.label);
        b.addEventListener("click", busy(b, async () => {
          const next = d.scopes.includes(s.id) ? d.scopes.filter((x) => x !== s.id) : d.scopes.concat(s.id);
          if (!next.length) { toast("A device needs at least one scope — revoke it instead.", "error"); return; }
          if (d.current && !next.includes("read")) {
            const ok = await confirmDialog("Restrict this browser?", "Removing scopes from the device you're using can lock you out of features here.", "Restrict", true);
            if (!ok) return;
          }
          try {
            const upd = await api("PATCH", "/api/devices/" + encodeURIComponent(d.id), { scopes: next });
            Object.assign(d, upd);
            scopeBtns.forEach((btn, i) => { const on = d.scopes.includes(SCOPES[i].id); btn.classList.toggle("on", on); btn.setAttribute("aria-pressed", String(on)); });
            toast("Access updated for " + d.name + ".", "ok");
          } catch (e) { toast(e.message, "error"); }
        }));
        return b;
      });

      const renameBtn = h("button", { class: "btn sm", type: "button" }, "Rename");
      renameBtn.addEventListener("click", async () => {
        const name = await promptDialog("Rename device", null, { label: "Name", value: d.name, ok: "Rename" });
        if (name == null || !name.trim() || name.trim() === d.name) return;
        try {
          const upd = await api("PATCH", "/api/devices/" + encodeURIComponent(d.id), { name: name.trim() });
          Object.assign(d, upd); renderTitle(); toast("Renamed.", "ok");
        } catch (e) { toast(e.message, "error"); }
      });
      const revokeBtn = h("button", { class: "btn sm danger", type: "button" }, "Revoke");
      revokeBtn.addEventListener("click", async () => {
        const ok = await confirmDialog("Revoke " + d.name + "?",
          d.current ? "This signs out this browser." : "The device is signed out immediately. Its local data stays on the device; it just stops syncing.",
          "Revoke", true);
        if (!ok) return;
        try {
          await api("DELETE", "/api/devices/" + encodeURIComponent(d.id));
          if (d.current) { signedOut("This browser was signed out."); return; }
          toast(d.name + " revoked.", "ok"); load();
        } catch (e) { toast(e.message, "error"); }
      });

      return h("div", { class: "device" + (d.current ? " current" : "") },
        h("div", { class: "device-icon" }, icon(d.platform)),
        h("div", { class: "info" }, titleBox,
          h("div", { class: "device-meta" },
            h("span", null, PLATFORM_NAMES[d.platform] || d.platform),
            h("span", { class: "badge" }, Date.now() - d.lastSeenAt < 900000 ? "Seen recently" : "Inactive"),
            h("span", null, "last seen ", timeEl(d.lastSeenAt)),
            h("span", null, "last successful sync: ", d.lastSyncAt ? timeEl(d.lastSyncAt) : "not recorded"),
            d.lastIp ? h("span", { class: "mono" }, d.lastIp) : null,
            h("span", null, "added ", timeEl(d.createdAt)))),
        h("div", { class: "device-actions" },
          h("div", { class: "scopes", role: "group", "aria-label": "Access scopes" }, scopeBtns),
          h("div", { class: "btns" }, renameBtn, revokeBtn)));
    }

    load();
    return root;
  }

  // ---------- Pair a TV ----------
  function viewPair() {
    const err = h("div", { class: "form-error" });
    const code = h("input", { class: "input code-input", maxlength: 7, placeholder: "K7Q-4MX", autocomplete: "off", autocapitalize: "characters", spellcheck: "false", "aria-label": "Pairing code", required: true, autofocus: true });
    code.addEventListener("input", () => {
      let v = code.value.toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 6);
      if (v.length > 3) v = v.slice(0, 3) + "-" + v.slice(3);
      code.value = v;
    });
    const mine = state.me.device.scopes;
    const checks = SCOPES.map((s) => {
      const id = "scope-" + s.id;
      const allowed = mine.includes(s.id);
      return h("div", { class: "check-pill" },
        h("input", { type: "checkbox", id, value: s.id, checked: allowed, disabled: !allowed }),
        h("label", { for: id, title: allowed ? "" : "This browser doesn't have this scope" }, h("b", null, s.label), h("small", null, s.hint)));
    });
    const btn = h("button", { class: "btn primary", type: "submit" }, "Approve TV");
    const result = h("div");
    const form = h("form", { onsubmit: (e) => { e.preventDefault(); submit(); } },
      h("label", { class: "field" }, h("span", null, "Code shown on the TV"), code),
      h("div", { class: "field" }, h("span", null, "Allow this TV to"), h("div", { class: "check-pills" }, checks)),
      err, btn, result);
    const submit = busy(btn, async () => {
      err.textContent = "";
      const scopes = checks.map((c) => c.querySelector("input")).filter((i) => i.checked).map((i) => i.value);
      if (!scopes.length) { err.textContent = "Choose at least one permission."; return; }
      try {
        const r = await api("POST", "/api/pair/approve", { code: code.value, scopes });
        code.value = "";
        fill(result, h("div", { class: "card accent" },
          h("h2", null, "✓ " + r.device.name + " is paired"),
          h("p", { class: "sub" }, "The TV will sign in within a couple of seconds with: " + r.device.scopes.join(", ") + "."),
          h("a", { class: "btn sm", href: "#/devices" }, "View devices")));
        toast(r.device.name + " paired.", "ok");
      } catch (e) {
        err.textContent = e.code === "invalid_code" ? "That code doesn't match a TV waiting to pair. Check it and try again."
          : e.code === "expired" ? "That code expired. Start pairing again on the TV." : e.message;
      }
    });
    return h("div", null,
      pageHead("Pair a TV", "Sign in an Apple TV or Android TV without typing a password with the remote."),
      h("div", { class: "card" },
        h("div", { class: "pair-grid" }, form,
          h("div", null, h("h2", null, "How it works"),
            h("ol", { class: "steps" },
              h("li", null, h("span", null, "On the TV, open StreamForge’s ", h("b", null, "sync settings"), " and choose to ", h("b", null, "pair with a code"), ".")),
              h("li", null, h("span", null, "The TV shows a 6-character code like ", h("b", { class: "mono" }, "K7Q-4MX"), ". It's valid for 10 minutes.")),
              h("li", null, h("span", null, "Type it here, choose what the TV may access, and approve.")),
              h("li", null, h("span", null, "Leave ", h("b", null, "Secrets"), " off for shared or kids' TVs — they'll never receive passwords, API keys or PINs.")))))));
  }

  // ---------- Users ----------
  function viewUsers() {
    const tbody = h("tbody", null, h("tr", null, h("td", { colspan: 5, class: "empty" }, "Loading…")));
    const err = h("div", { class: "form-error" });
    const u = h("input", { class: "input", required: true, autocomplete: "off", placeholder: "username" });
    const p = h("input", { class: "input", type: "password", required: true, minlength: 8, autocomplete: "new-password", placeholder: "at least 8 characters" });
    const role = h("select", { class: "input" }, h("option", { value: "member" }, "Member"), h("option", { value: "admin" }, "Admin"));
    const btn = h("button", { class: "btn primary", type: "submit" }, "Create user");
    const assignBox = h("div", { class: "assign-new" });
    const form = h("form", { onsubmit: (e) => { e.preventDefault(); create(); } },
      h("div", { class: "row" },
        h("label", { class: "field" }, h("span", null, "Username"), u),
        h("label", { class: "field" }, h("span", null, "Password"), p),
        h("label", { class: "field" }, h("span", null, "Role"), role),
        btn), assignBox, err);
    let pickers = { servers: () => [], addons: () => [], reset: () => {} };
    const create = busy(btn, async () => {
      err.textContent = "";
      try {
        const body = { username: u.value.trim(), password: p.value, role: role.value };
        const ds = pickers.servers(), ad = pickers.addons();
        if (ds.length) body.dispatcharr = ds;
        if (ad.length) body.addons = ad;
        const nu = await api("POST", "/api/users", body);
        u.value = ""; p.value = ""; role.value = "member"; pickers.reset();
        toast("Created " + nu.username + (ds.length || ad.length ? " with " + plural(ds.length, "server") + " and " + plural(ad.length, "addon") + "." : "."), "ok");
        load();
      } catch (e) { err.textContent = e.message; }
    });
    // Optional: assign Dispatcharr connections and addons right away.
    Promise.all([api("GET", "/api/admin/dispatcharr"), api("GET", "/api/admin/addons")]).then(([ds, lib]) => {
      pickers = newUserPickers(ds.servers, lib.addons);
      fill(assignBox, pickers.el);
    }).catch(() => {});

    async function load() {
      try {
        const r = await api("GET", "/api/users");
        fill(tbody, ...r.users.map(row));
      } catch (e) { fill(tbody, h("tr", null, h("td", { colspan: 5, class: "empty" }, e.message))); }
    }
    async function patch(user, body, okMsg) {
      try { await api("PATCH", "/api/users/" + encodeURIComponent(user.id), body); toast(okMsg, "ok"); }
      catch (e) { toast(e.message, "error"); }
      load();
    }
    function row(user) {
      const self = user.id === state.me.user.id;
      const roleSel = h("select", { class: "input", "aria-label": "Role of " + user.username, disabled: self },
        h("option", { value: "member" }, "Member"), h("option", { value: "admin" }, "Admin"));
      roleSel.value = user.role;
      roleSel.addEventListener("change", () => patch(user, { role: roleSel.value }, user.username + " is now " + roleSel.value + "."));
      const resetBtn = h("button", { class: "btn sm", type: "button", onclick: async () => {
        const pw = await promptDialog("Reset password", "Set a new password for " + user.username + ". Their signed-in devices stay signed in.", { label: "New password", type: "password", minlength: 8, autocomplete: "new-password", ok: "Reset" });
        if (pw) patch(user, { password: pw }, "Password reset for " + user.username + ".");
      } }, "Reset password");
      const disBtn = h("button", { class: "btn sm", type: "button", disabled: self, onclick: async () => {
        if (!user.disabled) {
          const ok = await confirmDialog("Disable " + user.username + "?", "They're signed out on every device and can't sign in until re-enabled. Their data is kept.", "Disable", true);
          if (!ok) return;
        }
        patch(user, { disabled: !user.disabled }, user.username + (user.disabled ? " enabled." : " disabled."));
      } }, user.disabled ? "Enable" : "Disable");
      const guestBtn = user.role === "admin" ? null : h("button", { class: "btn sm", type: "button", onclick: async () => {
        const v = await guestDialog(user);
        if (v !== undefined) patch(user, { expiresAt: v }, v ? user.username + " has access until " + fullDate(v) + "." : user.username + "'s account no longer ends.");
      } }, "Guest date");
      const stepBtn = h("button", { class: "btn sm", type: "button", onclick: async () => {
        if (await confirmDialog("Turn off two-step sign-in for " + user.username + "?", "Use this when they lost their phone and recovery codes. They can turn it on again.", "Turn off", true)) patch(user, { resetTwoStep: true }, "Two-step sign-in is off for " + user.username + ".");
      } }, "Reset two-step");
      const delBtn = h("button", { class: "btn sm danger", type: "button", disabled: self, onclick: async () => {
        const typed = await promptDialog("Delete " + user.username + "?", "This permanently deletes the account, all its devices and all its synced data. Type the username to confirm.", { label: "Username", ok: "Delete forever" });
        if (typed == null) return;
        if (typed.trim().toLowerCase() !== user.username.toLowerCase()) { toast("Username didn't match — nothing deleted.", "error"); return; }
        try { await api("DELETE", "/api/users/" + encodeURIComponent(user.id)); toast(user.username + " deleted.", "ok"); } catch (e) { toast(e.message, "error"); }
        load();
      } }, "Delete");
      return h("tr", null,
        h("td", null, h("a", { class: "user-link", href: "#/user?id=" + encodeURIComponent(user.id) }, h("b", null, user.username)), self ? h("span", { class: "badge accent" }, " you") : null),
        h("td", null, roleSel),
        h("td", null, user.disabled ? h("span", { class: "badge danger" }, "Disabled") : h("span", { class: "badge ok" }, "Active"), user.expiresAt ? h("div", { class: "muted small" }, (user.disabled ? "ended " : "until ") + new Date(user.expiresAt).toLocaleDateString()) : null),
        h("td", { class: "muted" }, timeEl(user.createdAt)),
        h("td", { class: "actions" },
          h("a", { class: "btn sm", href: "#/user?id=" + encodeURIComponent(user.id) }, "Manage"),
          h("a", { class: "btn sm ghost", href: "#/devices?user=" + encodeURIComponent(user.id) }, "Devices"),
          resetBtn, guestBtn, stepBtn, disBtn, delBtn));
    }
    load();
    return h("div", null,
      pageHead("Users", "Each user has their own completely separate library, progress and settings."),
      h("div", { class: "card" }, h("h2", null, "Add a user"), h("p", { class: "sub" }, "They sign in from the app with this username and password. Default settings and addons for all users are applied automatically."), form),
      signupCard(), invitesCard(),
      h("div", { class: "card" }, h("div", { class: "table-wrap" },
        h("table", null, h("thead", null, h("tr", null, h("th", null, "User"), h("th", null, "Role"), h("th", null, "Status"), h("th", null, "Created"), h("th", null, ""))), tbody))));
  }

  // End of the chosen day, in this browser's time zone.
  function endOfDay(v) { return v ? new Date(v + "T23:59:59").getTime() : 0; }
  function dateInput(ms) {
    const d = ms ? new Date(ms) : null, z = (n) => String(n).padStart(2, "0"), t = new Date();
    return h("input", { class: "input", type: "date", min: t.getFullYear() + "-" + z(t.getMonth() + 1) + "-" + z(t.getDate()), value: d ? d.getFullYear() + "-" + z(d.getMonth() + 1) + "-" + z(d.getDate()) : "" });
  }
  function guestDialog(user) {
    return showDialog((close) => {
      const d = dateInput(user.expiresAt);
      return h("form", { class: "dlg", onsubmit: (e) => { e.preventDefault(); close(endOfDay(d.value)); } },
        h("h3", null, "Guest access for " + user.username), h("p", null, "The account is disabled and signed out everywhere after this day. Its data is kept. Leave it empty for no end."),
        h("label", { class: "field" }, h("span", null, "Last day"), d),
        h("div", { class: "btns" }, h("button", { type: "button", class: "btn ghost", onclick: () => close(undefined) }, "Cancel"), h("button", { type: "submit", class: "btn primary" }, "Save")));
    });
  }
  async function copyText(text) {
    if (inApp) { inApp.copy(text); toast("Copied.", "ok"); return; }
    try { await navigator.clipboard.writeText(text); toast("Copied.", "ok"); } catch { toast("Select the text and copy it yourself."); }
  }

  function signupCard() {
    const mode = h("select", { class: "input", "aria-label": "Who can create an account", disabled: true },
      h("option", { value: "home" }, "People on your home network or VPN"), h("option", { value: "anyone" }, "Anyone who can reach this server"), h("option", { value: "off" }, "Nobody, only admins add users"));
    let saved = "";
    const show = (r) => { saved = mode.value = r.mode; };
    api("GET", "/api/admin/signup").then((r) => { show(r); mode.disabled = false; }).catch((e) => toast(e.message, "error"));
    mode.addEventListener("change", async () => {
      if (mode.value === "anyone" && !await confirmDialog("Let anyone create an account?", "Everyone who can open this server's address can then sign up and gets the addons and default settings you gave to all users.", "Allow", true)) { mode.value = saved; return; }
      mode.disabled = true;
      try { show(await api("PUT", "/api/admin/signup", { mode: mode.value })); toast("Saved.", "ok"); } catch (e) { mode.value = saved; toast(e.message, "error"); }
      mode.disabled = false;
    });
    return h("div", { class: "card" }, h("h2", null, "New accounts"), h("p", { class: "sub" }, "Who can create an account in the app by themselves. They always become members, never admins."),
      h("label", { class: "field" }, h("span", null, "Who can create an account"), mode));
  }

  function invitesCard() {
    const list = h("div", null), result = h("div", null), picks = h("div", null), err = h("div", { class: "form-error" });
    const note = h("input", { class: "input", maxlength: "100", placeholder: "e.g. Sara", autocomplete: "off" });
    const days = h("select", { class: "input" }, [1, 7, 30].map((n) => h("option", { value: String(n) }, plural(n, "day"))));
    days.value = "7";
    const until = dateInput(0);
    let pickers = null, lists = [];
    const btn = h("button", { class: "btn primary", type: "submit" }, "Create invite link");
    const submit = busy(btn, async () => {
      err.textContent = "";
      try {
        const inv = await api("POST", "/api/admin/invites", { note: note.value.trim(), days: Number(days.value), guestUntil: endOfDay(until.value),
          dispatcharr: pickers ? pickers.servers() : [], addons: pickers ? pickers.addons() : [], playlists: lists.filter((x) => x.el.checked).map((x) => x.id) });
        const link = location.origin + "/#/invite?t=" + inv.token;
        fill(result, h("p", null, "Send this link. It works once and isn't shown again."),
          h("div", { class: "row" }, h("input", { class: "input mono", readonly: true, value: link, "aria-label": "Invite link", onclick: (e) => e.target.select() }), h("button", { class: "btn", type: "button", onclick: () => copyText(link) }, "Copy")));
        note.value = until.value = ""; if (pickers) pickers.reset(); lists.forEach((x) => { x.el.checked = false; });
        load();
      } catch (e) { err.textContent = e.message; }
    });
    Promise.all([api("GET", "/api/admin/dispatcharr"), api("GET", "/api/admin/addons"), api("GET", "/api/playlists")]).then(([ds, lib, pl]) => {
      pickers = newUserPickers(ds.servers, lib.addons);
      lists = pl.playlists.map((p) => ({ id: p.id, label: p.label, el: h("input", { type: "checkbox", class: "chk" }) }));
      fill(picks, pickers.el, lists.length ? h("div", null, h("h4", null, "Share your playlists"), lists.map((x) => h("div", null, h("label", { class: "inline-check" }, x.el, x.label)))) : "");
    }).catch(() => {});
    async function load() {
      try {
        const r = await api("GET", "/api/admin/invites");
        fill(list, ...r.invites.map((i) => {
          const st = i.usedAt ? "used by " + i.usedBy : i.expiresAt < Date.now() ? "expired" : "open until " + new Date(i.expiresAt).toLocaleDateString();
          const del = h("button", { class: "btn sm", type: "button", onclick: async () => { try { await api("DELETE", "/api/admin/invites/" + enc(i.id)); } catch (e) { toast(e.message, "error"); } load(); } }, i.usedAt || i.expiresAt < Date.now() ? "Remove" : "Withdraw");
          return h("div", { class: "row invite-row" }, h("span", null, h("b", null, i.note || "Invite"), " ", h("span", { class: "muted small" }, st)), del);
        }));
      } catch { /* the rest of the page still works */ }
    }
    load();
    return h("div", { class: "card" }, h("h2", null, "Invite someone"), h("p", { class: "sub" }, "They open the link and choose their own username and password."),
      h("form", { onsubmit: (e) => { e.preventDefault(); submit(); } },
        h("div", { class: "row" }, h("label", { class: "field" }, h("span", null, "Note for you"), note), h("label", { class: "field" }, h("span", null, "Link works for"), days),
          h("label", { class: "field" }, h("span", null, "Guest until (optional)"), until), btn), picks, err), result, list);
  }

  // ---------- managed configuration: shared helpers ----------
  const enc = encodeURIComponent;
  function qparam(name) { return new URLSearchParams(location.hash.split("?")[1] || "").get(name) || ""; }
  function plural(n, word) { return n + " " + word + (n === 1 ? "" : "s"); }
  function loadingCard() { return h("div", { class: "card" }, h("div", { class: "empty" }, "Loading…")); }
  function messageCard(msg) { return h("div", { class: "card" }, h("div", { class: "empty" }, msg)); }

  const AUTH_MODES = [
    { id: "xc", label: "XC (Xtream Codes)", short: "XC" },
    { id: "web", label: "Web account", short: "Web" },
    { id: "apiKey", label: "API key", short: "API key" },
  ];
  function authLabel(m) { const x = AUTH_MODES.find((a) => a.id === m); return x ? x.short : m || "—"; }
  const CRED_FIELDS = [
    { key: "xcPassword", has: "hasXcPassword", label: "XC password" },
    { key: "webPassword", has: "hasWebPassword", label: "Web password" },
    { key: "apiKey", has: "hasApiKey", label: "API key" },
  ];
  function credBadges(x) {
    return h("span", { class: "cred-badges" }, CRED_FIELDS.map((f) =>
      h("span", { class: "badge " + (x[f.has] ? "ok" : ""), title: f.label + (x[f.has] ? " is set" : " is not set") }, f.label.replace(" password", "") + (x[f.has] ? " ✓" : " –"))),
      x.credentialsUnreadable ? h("span", { class: "badge danger", title: "The stored credentials can't be decrypted; enter them again." }, "unreadable") : null);
  }
  function managedBadge(text) { return h("span", { class: "badge managed", title: "Managed by the admin: the user's devices can't change or remove it." }, text || "Managed"); }

  // Credentials dialog for a Dispatcharr assignment. Resolves to the PUT body or undefined.
  // Existing secrets are never shown: blank keeps them, "Clear" removes them.
  function credentialsDialog(title, existing) {
    return showDialog((close) => {
      const mode = h("select", { class: "input" }, AUTH_MODES.map((m) => h("option", { value: m.id }, m.label)));
      mode.value = existing ? existing.authMode : "xc";
      const uname = h("input", { class: "input", value: existing ? existing.username : "", autocomplete: "off", spellcheck: "false", placeholder: "their Dispatcharr username" });
      const fields = CRED_FIELDS.map((f) => {
        const isSet = !!(existing && existing[f.has]);
        const input = h("input", { class: "input", type: "password", autocomplete: "new-password", placeholder: isSet ? "set — leave blank to keep" : "not set" });
        const clear = isSet ? h("input", { type: "checkbox", class: "chk" }) : null;
        const row = h("div", { class: "field" },
          h("span", null, f.label, " ", h("em", { class: "badge " + (isSet ? "ok" : "") }, isSet ? "set" : "not set")),
          input,
          clear ? h("label", { class: "inline-check" }, clear, "Clear the saved value") : null);
        return { f, input, clear, row };
      });
      const hint = h("p", { class: "hint" });
      const sync = () => {
        hint.textContent = mode.value === "xc" ? "XC uses the username and the XC password." : mode.value === "web" ? "Web account uses the username and the web password." : "API key mode only needs the API key.";
        for (const x of fields) x.row.classList.toggle("dim", !(mode.value === "xc" ? x.f.key === "xcPassword" : mode.value === "web" ? x.f.key === "webPassword" : x.f.key === "apiKey"));
      };
      mode.addEventListener("change", sync);
      sync();
      return h("form", { class: "dlg", onsubmit: (e) => {
        e.preventDefault();
        const body = { authMode: mode.value, username: uname.value.trim() };
        for (const x of fields) {
          if (x.input.value) body[x.f.key] = x.input.value;
          else if (x.clear && x.clear.checked) body[x.f.key] = "";
        }
        close(body);
      } },
        h("h3", null, title),
        h("p", null, "Dispatcharr accounts are per person. The credentials are encrypted on the server and only reach this user's devices that have the Secrets scope."),
        h("label", { class: "field" }, h("span", null, "Sign-in method"), mode), hint,
        h("label", { class: "field" }, h("span", null, "Username"), uname),
        fields.map((x) => x.row),
        h("div", { class: "btns" },
          h("button", { type: "button", class: "btn ghost", onclick: () => close(undefined) }, "Cancel"),
          h("button", { type: "submit", class: "btn primary" }, existing ? "Save" : "Assign")));
    });
  }

  // Simple form dialog: fields [{key, label, value, type, placeholder}] → object or undefined.
  function formDialog(title, text, fields, ok) {
    return showDialog((close) => {
      const inputs = fields.map((f) => ({ f, el: h("input", { class: "input", type: f.type || "text", value: f.value == null ? "" : String(f.value), placeholder: f.placeholder || "", autocomplete: "off", required: !!f.required }) }));
      return h("form", { class: "dlg", onsubmit: (e) => {
        e.preventDefault();
        const out = {};
        for (const x of inputs) out[x.f.key] = x.f.type === "number" ? (x.el.value === "" ? null : Number(x.el.value)) : x.el.value.trim();
        close(out);
      } },
        h("h3", null, title), text ? h("p", null, text) : null,
        inputs.map((x) => h("label", { class: "field" }, h("span", null, x.f.label), x.el)),
        h("div", { class: "btns" },
          h("button", { type: "button", class: "btn ghost", onclick: () => close(undefined) }, "Cancel"),
          h("button", { type: "submit", class: "btn primary" }, ok || "Save")));
    });
  }

  function addonLogo(logo) {
    return logo ? h("img", { class: "addon-logo", src: logo, alt: "" }) : h("div", { class: "addon-logo ph", "aria-hidden": "true" }, icon("addons"));
  }

  function fmtSetting(v) {
    if (v === null || v === undefined) return "—";
    if (v === true) return "On";
    if (v === false) return "Off";
    if (v === "") return "(empty)";
    return String(v);
  }

  // One editable control per synced settings key. initial === null means "not managed".
  function settingControl(spec, initial) {
    let el, read;
    if (spec.type === "bool" || spec.type === "enum") {
      const opts = spec.type === "bool" ? [["", "— not set"], ["true", "On"], ["false", "Off"]] : [["", "— not set"]].concat(spec.options.map((o) => [o, o]));
      el = h("select", { class: "input", "aria-label": spec.label }, opts.map(([v, l]) => h("option", { value: v }, l)));
      el.value = initial === null ? "" : String(initial);
      read = () => el.value === "" ? null : spec.type === "bool" ? el.value === "true" : el.value;
    } else if (spec.type === "int" || spec.type === "number") {
      el = h("input", { class: "input", type: "number", "aria-label": spec.label, step: spec.type === "int" ? "1" : "0.05", min: spec.min, max: spec.max, placeholder: "— not set" });
      el.value = initial === null ? "" : String(initial);
      read = () => el.value === "" ? null : Number(el.value);
    } else {
      el = h("input", { class: "input", type: "text", "aria-label": spec.label, placeholder: "— not set", spellcheck: "false" });
      el.value = initial === null ? "" : String(initial);
      read = () => el.value === "" ? null : el.value;
    }
    return { el, read, initial };
  }

  // rows: [{spec, current?, managedValue (null = not managed)}]. Returns {el, changes()}.
  function settingsEditor(rows, showCurrent) {
    const controls = rows.map((r) => ({ r, c: settingControl(r.spec, r.managedValue) }));
    const tbody = h("tbody", null, controls.map(({ r, c }) => h("tr", null,
      h("td", null, h("div", null, r.spec.label), h("div", { class: "mono muted small" }, r.spec.key)),
      showCurrent ? h("td", { class: "muted" }, fmtSetting(r.current)) : null,
      h("td", { class: "setting-input" }, c.el),
      h("td", null, r.managedValue !== null ? managedBadge(showCurrent ? "Locked" : "Default") : null))));
    const el = h("div", { class: "table-wrap" }, h("table", { class: "settings-table" },
      h("thead", null, h("tr", null, h("th", null, "Setting"), showCurrent ? h("th", null, "On their devices") : null, h("th", null, showCurrent ? "Managed value" : "Default value"), h("th", null, ""))),
      tbody));
    return {
      el,
      changes() {
        const out = {};
        for (const { r, c } of controls) {
          const now = c.read();
          if (JSON.stringify(now) !== JSON.stringify(c.initial)) out[r.spec.key] = now;
        }
        return out;
      },
    };
  }

  // Pickers on the "Add a user" form.
  function newUserPickers(servers, addons) {
    const serverRows = servers.map((s) => {
      const cb = h("input", { type: "checkbox", class: "chk" });
      const mode = h("select", { class: "input", "aria-label": "Sign-in method" }, AUTH_MODES.map((m) => h("option", { value: m.id }, m.label)));
      const uname = h("input", { class: "input", placeholder: "Dispatcharr username", autocomplete: "off", spellcheck: "false" });
      const secret = h("input", { class: "input", type: "password", autocomplete: "new-password" });
      const syncPh = () => { secret.placeholder = mode.value === "xc" ? "XC password" : mode.value === "web" ? "Web password" : "API key"; };
      mode.addEventListener("change", syncPh); syncPh();
      const creds = h("div", { class: "row creds", hidden: true }, h("div", { class: "field" }, mode), h("div", { class: "field" }, uname), h("div", { class: "field" }, secret));
      cb.addEventListener("change", () => { creds.hidden = !cb.checked; });
      const el = h("div", { class: "pick" }, h("label", { class: "inline-check" }, cb, h("b", null, s.name), h("span", { class: "muted mono small" }, s.url)), creds);
      return {
        el,
        value: () => {
          if (!cb.checked) return null;
          const v = { serverId: s.id, authMode: mode.value, username: uname.value.trim() };
          v[mode.value === "xc" ? "xcPassword" : mode.value === "web" ? "webPassword" : "apiKey"] = secret.value;
          return v;
        },
        reset: () => { cb.checked = false; creds.hidden = true; uname.value = ""; secret.value = ""; mode.value = "xc"; syncPh(); },
      };
    });
    const forAll = addons.filter((a) => a.allUsers);
    const addonRows = addons.filter((a) => !a.allUsers).map((a) => {
      const cb = h("input", { type: "checkbox", class: "chk" });
      return { el: h("label", { class: "inline-check pick-addon" }, cb, addonLogo(a.logo), h("b", null, a.name)), value: () => cb.checked ? a.id : null, reset: () => { cb.checked = false; } };
    });
    const el = h("details", { class: "assign-details" },
      h("summary", null, "Assign Dispatcharr and addons right away (optional)"),
      h("div", { class: "assign-grid" },
        h("div", null, h("h4", null, "Dispatcharr"),
          serverRows.length ? serverRows.map((r) => r.el) : h("p", { class: "muted small" }, "No connections yet — add them on the ", h("a", { href: "#/dispatcharr" }, "Dispatcharr"), " page.")),
        h("div", null, h("h4", null, "Addons"),
          addonRows.length ? addonRows.map((r) => r.el) : h("p", { class: "muted small" }, "No addons to pick — manage the library on the ", h("a", { href: "#/addons" }, "Addons"), " page."),
          forAll.length ? h("p", { class: "muted small" }, plural(forAll.length, "addon") + " for all users are added automatically: " + forAll.map((a) => a.name).join(", ") + ".") : null)));
    return {
      el,
      servers: () => serverRows.map((r) => r.value()).filter(Boolean),
      addons: () => addonRows.map((r) => r.value()).filter(Boolean),
      reset: () => { serverRows.forEach((r) => r.reset()); addonRows.forEach((r) => r.reset()); el.open = false; },
    };
  }

  // ---------- Dispatcharr ----------
  function viewDispatcharr() {
    const list = h("div", null, loadingCard());
    const err = h("div", { class: "form-error" });
    const name = h("input", { class: "input", required: true, placeholder: "e.g. Home IPTV", autocomplete: "off" });
    const url = h("input", { class: "input", required: true, placeholder: "http://192.168.1.10:9191", autocomplete: "off", spellcheck: "false", inputmode: "url" });
    const btn = h("button", { class: "btn primary", type: "submit" }, "Add connection");
    const form = h("form", { onsubmit: (e) => { e.preventDefault(); add(); } },
      h("div", { class: "row" },
        h("label", { class: "field" }, h("span", null, "Name"), name),
        h("label", { class: "field" }, h("span", null, "URL"), url), btn), err);
    const add = busy(btn, async () => {
      err.textContent = "";
      try {
        const s = await api("POST", "/api/admin/dispatcharr", { name: name.value.trim(), url: url.value.trim() });
        name.value = url.value = "";
        toast("Added " + s.name + ". Tick the users who should get it.", "ok"); load();
      } catch (e) { err.textContent = e.message; }
    });

    let users = [];
    async function load() {
      try {
        const [s, u] = await Promise.all([api("GET", "/api/admin/dispatcharr"), api("GET", "/api/users")]);
        users = u.users;
        fill(list, ...(s.servers.length ? s.servers.map(serverCard) : [messageCard("No Dispatcharr connections yet. Add one above, then tick the users who should get it.")]));
      } catch (e) { fill(list, messageCard(e.message)); }
    }

    function serverCard(s) {
      const byUser = Object.fromEntries(s.assignments.map((x) => [x.userId, x]));
      const base = "/api/admin/dispatcharr/" + enc(s.id);
      const rows = users.map((u) => {
        const x = byUser[u.id];
        const cb = h("input", { type: "checkbox", class: "chk", checked: !!x, "aria-label": "Assign " + s.name + " to " + u.username });
        cb.addEventListener("change", async () => {
          if (cb.checked) {
            const body = await credentialsDialog("Assign " + s.name + " to " + u.username, null);
            if (!body) { cb.checked = false; return; }
            try { await api("PUT", base + "/users/" + enc(u.id), body); toast(s.name + " assigned to " + u.username + ".", "ok"); load(); }
            catch (e) { cb.checked = false; toast(e.message, "error"); }
          } else {
            const ok = await confirmDialog("Remove " + s.name + " from " + u.username + "?", "It disappears from all of their devices on the next sync, together with its saved credentials.", "Remove", true);
            if (!ok) { cb.checked = true; return; }
            try { await api("DELETE", base + "/users/" + enc(u.id)); toast(s.name + " removed from " + u.username + ".", "ok"); load(); }
            catch (e) { cb.checked = true; toast(e.message, "error"); }
          }
        });
        const credBtn = x ? h("button", { class: "btn sm", type: "button", onclick: async () => {
          const body = await credentialsDialog(s.name + " · " + u.username, x);
          if (!body) return;
          try { await api("PUT", base + "/users/" + enc(u.id), body); toast("Credentials updated for " + u.username + ".", "ok"); load(); }
          catch (e) { toast(e.message, "error"); }
        } }, "Credentials") : null;
        return h("tr", { class: x ? "on" : null },
          h("td", { class: "chk-cell" }, cb),
          h("td", null, h("a", { class: "user-link", href: "#/user?id=" + enc(u.id) }, u.username), u.disabled ? h("span", { class: "badge danger" }, "Disabled") : null),
          h("td", null, x ? [authLabel(x.authMode), x.username ? h("span", { class: "muted" }, " · " + x.username) : null] : h("span", { class: "muted" }, "—")),
          h("td", null, x ? credBadges(x) : null),
          h("td", { class: "actions" }, x ? providerTestButton(base + "/users/" + enc(u.id) + "/test") : null, credBtn));
      });
      const editBtn = h("button", { class: "btn sm", type: "button", onclick: async () => {
        const v = await formDialog("Edit " + s.name, "Changes reach every assigned user's devices on their next sync.", [
          { key: "name", label: "Name", value: s.name, required: true },
          { key: "url", label: "URL", value: s.url, required: true },
          { key: "order", label: "Order (lower comes first)", value: s.order, type: "number" },
        ]);
        if (!v) return;
        const body = { name: v.name, url: v.url };
        if (v.order != null) body.order = v.order;
        try { await api("PATCH", base, body); toast("Saved.", "ok"); load(); } catch (e) { toast(e.message, "error"); }
      } }, "Edit");
      const delBtn = h("button", { class: "btn sm danger", type: "button", onclick: async () => {
        const ok = await confirmDialog("Delete " + s.name + "?", s.assignments.length ? "It is removed from " + plural(s.assignments.length, "user") + " and their devices, with its credentials." : "Nobody is using it.", "Delete", true);
        if (!ok) return;
        try { await api("DELETE", base); toast(s.name + " deleted.", "ok"); load(); } catch (e) { toast(e.message, "error"); }
      } }, "Delete");
      return h("div", { class: "card" },
        h("div", { class: "card-head" },
          h("div", { class: "card-title" }, h("div", { class: "device-icon" }, icon("dispatcharr")),
            h("div", null, h("h2", null, s.name), h("div", { class: "mono muted small" }, s.url), h("div", { class: "muted small" }, plural(s.assignments.length, "user") + " · id " + s.id))),
          h("div", { class: "btns" }, editBtn, delBtn)),
        h("div", { class: "table-wrap" }, h("table", { class: "assign-table" },
          h("thead", null, h("tr", null, h("th", null, ""), h("th", null, "User"), h("th", null, "Account"), h("th", null, "Credentials"), h("th", null, ""))),
          h("tbody", null, rows))));
    }

    load();
    return h("div", null,
      pageHead("Dispatcharr", "Connections you manage for your users. Each assigned user gets the server (and, on devices with the Secrets scope, their own credentials) and can't remove it."),
      h("div", { class: "card" }, h("h2", null, "Add a connection"), h("p", { class: "sub" }, "The URL your users' devices use to reach Dispatcharr."), form),
      list);
  }

  // Connection settings: the request headers that channels are opened with, the two usual ones by name. `used`: what goes
  // along where nothing is entered. `value()` gives the headers.
  function connectionFields(had, used, intro, extra, open) {
    const more = (x) => Object.keys(x || {}).filter((k) => k !== "User-Agent" && k !== "Referer").map((k) => k + ": " + x[k]).join("\n");
    const line = (name, hint) => h("input", { class: "input", autocomplete: "off", spellcheck: "false", value: had[name] || "", placeholder: used[name] ? "now " + used[name] : hint });
    const agent = line("User-Agent", "if your provider gave you one"), referer = line("Referer", "https://…");
    const others = h("textarea", { class: "input", rows: "2", autocomplete: "off", spellcheck: "false", placeholder: more(used) ? "now " + more(used) : "Origin: https://…", value: more(had) });
    const field = (label, el, hint) => h("label", { class: "field" }, h("span", null, label), el, hint ? h("small", { class: "muted" }, hint) : null);
    const box = h("details", { class: "assign-details connect", open: Object.keys(had).length > 0 || open }, h("summary", null, "Connection settings"),
      h("p", { class: "muted small" }, intro), extra, field("User-Agent", agent), field("Referer", referer), field("Other headers", others, "One per line, as Name: value."));
    const check = () => others.setCustomValidity(others.value.split("\n").every((x) => !x.trim() || /^[^:\s]+:\s*\S/.test(x.trim())) ? "" : "Write each line as Name: value.");
    others.addEventListener("input", check);
    others.addEventListener("invalid", () => { box.open = true; });
    return { box, value() {
      const out = {};
      if (agent.value.trim()) out["User-Agent"] = agent.value.trim();
      if (referer.value.trim()) out.Referer = referer.value.trim();
      for (const x of others.value.split("\n")) { const i = x.indexOf(":"); if (i > 0) out[x.slice(0, i).trim()] = x.slice(i + 1).trim(); }
      return out;
    }, clear() { agent.value = referer.value = others.value = ""; box.open = false; } };
  }

  // ---------- Playlists (the user's own) ----------
  function viewPlaylists() {
    const list = h("div", null, loadingCard());
    const field = (label, el, hint, cls) => h("label", { class: "field " + (cls || "") }, h("span", null, label), el, hint ? h("small", { class: "muted" }, hint) : null);
    const text = (placeholder, extra) => h("input", Object.assign({ class: "input", placeholder, autocomplete: "off", spellcheck: "false" }, extra));

    // Add and edit share one form; in edit mode empty links keep what is saved.
    function playlistForm(p, done) {
      const label = text("e.g. Free channels", { required: true, maxlength: "60", value: p ? p.label : "" });
      const url = text(p ? "saved, leave empty to keep it" : "https://…/playlist.m3u", { inputmode: "url", type: "url" });
      const file = h("input", { class: "input", type: "file", accept: ".m3u,.m3u8,.txt,audio/x-mpegurl,application/x-mpegurl,application/vnd.apple.mpegurl" });
      const guide = text(p && p.guides.length ? "https://…/another-guide.xml" : "found in the playlist when it names one", { inputmode: "url", type: "url" });
      const guides = p ? p.guides.slice() : [], guideRows = h("div");
      const drawGuides = () => fill(guideRows, ...guides.map((g, i) => {
        const move = (d) => { [guides[i], guides[i + d]] = [guides[i + d], guides[i]]; drawGuides(); };
        return h("div", { class: "edit-row" }, h("span", { class: "grow" }, h("span", { class: "muted small" }, "Guide " + (i + 1) + " "), g.host),
          h("button", { class: "btn sm", type: "button", disabled: i === 0, "aria-label": "Use guide " + (i + 1) + " earlier", onclick: () => move(-1) }, "↑"),
          h("button", { class: "btn sm", type: "button", disabled: i === guides.length - 1, "aria-label": "Use guide " + (i + 1) + " later", onclick: () => move(1) }, "↓"),
          h("button", { class: "btn sm danger", type: "button", onclick: () => { guides.splice(i, 1); drawGuides(); } }, "Take out"));
      }));
      drawGuides();
      const more = p ? text("https://…/another.m3u", { inputmode: "url", type: "url" }) : null;
      const daily = p ? h("input", { type: "checkbox", class: "chk", checked: p.checkDaily }) : null;
      const extraRows = p ? p.extra.map((x) => {
        const row = h("div", { class: "row" }, h("span", { class: "muted small" }, "Also from " + x.host), h("button", { class: "btn sm danger", type: "button", onclick: async () => {
          try { await api("PATCH", "/api/playlists/" + enc(p.id), { removeSource: x.id }); row.remove(); } catch (e) { toast(e.message, "error"); }
        } }, "Take out"));
        return row;
      }) : null;
      const saved = (p && p.connection) || { useOwn: true, headers: {} };
      const useOwn = h("input", { type: "checkbox", class: "chk", checked: saved.useOwn });
      const connection = connectionFields(saved.headers, {}, "Some channels only play with a certain User-Agent or Referer. Many playlists name it, and StreamForge uses that by itself. If your provider gave you one, enter it here for the channels whose playlist names none.",
        h("label", { class: "inline-check" }, useOwn, "Use what the playlist names"), !saved.useOwn);
      const address = text("https://sync.example.com", { required: true, inputmode: "url", type: "url", value: p ? p.address : location.origin });
      const err = h("div", { class: "form-error", role: "alert" });
      const btn = h("button", { class: "btn primary", type: "submit" }, p ? "Save" : "Add playlist");
      const submit = busy(btn, async () => {
        err.textContent = "";
        const body = { label: label.value.trim(), address: address.value.trim() };
        try {
          if (url.value.trim()) body.url = url.value.trim();
          else if (file.files[0]) {
            if (file.files[0].size > 6 * 1048576) throw new Error("That file is over 6 MB. Use a link instead.");
            body.content = await file.files[0].text();
          } else if (!p) throw new Error("Enter the playlist's link or choose a file.");
          if (more && more.value.trim()) body.addUrl = more.value.trim();
          if (daily) body.checkDaily = daily.checked;
          if (!p || p.connection) body.connection = { useOwn: useOwn.checked, headers: connection.value() };
          if (guide.value.trim()) body[p ? "addGuide" : "guide"] = guide.value.trim();
          if (/^https?:\/\/(localhost|127\.|\[::1\])/i.test(body.address)) throw new Error("Your phones and TVs can't open " + body.address + ". Enter this server's address on your network or on the internet.");
          if (p) {
            for (const g of p.guides) if (!guides.includes(g)) await api("PATCH", "/api/playlists/" + enc(p.id), { removeGuide: g.id });
            if (guides.length > 1) body.guideOrder = guides.map((g) => g.id);
          }
          await api(p ? "PATCH" : "POST", "/api/playlists" + (p ? "/" + enc(p.id) : ""), body);
          if (!p) { label.value = url.value = guide.value = ""; file.value = ""; connection.clear(); useOwn.checked = true; }
          done();
        } catch (e) { err.textContent = e.message; }
      });
      return h("form", { class: p ? "dlg" : null, onsubmit: (e) => { e.preventDefault(); submit(); } },
        p ? h("h3", null, "Edit " + p.label) : null,
        field("Label", label, "The name shown in StreamForge."),
        h("div", { class: "row" }, field("M3U link", url, null, "grow2"), field("or an M3U file", file)),
        guideRows,
        guides.length < 5 ? field(guides.length ? "Add another guide link, XMLTV" : "Guide link, XMLTV (optional)", guide,
          guides.length ? "Each channel takes the first guide that has it. Take all links out to use the playlist's own." : null) : null,
        extraRows,
        p ? field("Add another playlist under this label", more, "Its channels are added to the ones above.") : null,
        p ? h("label", { class: "inline-check" }, daily, "Check the channels every day") : null,
        !p || p.connection ? connection.box : null,
        field("This server's address", address, "Your phones and TVs must be able to open it. Change it if you use a different address away from home."),
        err,
        h("div", { class: "btns" }, p ? h("button", { class: "btn ghost", type: "button", onclick: () => done() }, "Cancel") : null, btn));
    }

    async function shareDialog(p) {
      const users = (await api("GET", "/api/users")).users.filter((u) => u.id !== state.me.user.id);
      if (!users.length) { toast("There are no other users on this server."); return; }
      const picked = await showDialog((close) => {
        const boxes = users.map((u) => ({ u, el: h("input", { type: "checkbox", class: "chk", checked: p.shared.includes(u.id) }) }));
        return h("form", { class: "dlg", onsubmit: (e) => { e.preventDefault(); close(boxes.filter((b) => b.el.checked).map((b) => b.u.id)); } },
          h("h3", null, "Share " + p.label), h("p", null, "They get the same channels and guide. Each of them can open the channels' own addresses, which may contain your sign-in, with your connection settings."),
          boxes.map((b) => h("div", null, h("label", { class: "inline-check" }, b.el, b.u.username))),
          h("div", { class: "btns" }, h("button", { class: "btn ghost", type: "button", onclick: () => close(undefined) }, "Cancel"), h("button", { class: "btn primary", type: "submit" }, "Save")));
      });
      if (picked) { await api("PUT", "/api/playlists/" + enc(p.id) + "/shares", { users: picked }); toast("Sharing saved.", "ok"); }
    }

    let timer = null;
    async function load() {
      clearTimeout(timer);
      try {
        const r = await api("GET", "/api/playlists");
        fill(list, ...(r.playlists.length ? r.playlists.map(card) : [messageCard("No playlists yet. Add your first one above.")]));
        if (r.playlists.some((p) => p.loading || p.checking)) timer = setTimeout(() => { if (list.isConnected) load(); }, 2000);
      } catch (e) { fill(list, messageCard(e.message)); }
    }

    function card(p) {
      const base = "/api/playlists/" + enc(p.id);
      const act = (label, cls, fn) => { const b = h("button", { class: "btn sm " + cls, type: "button" }, label); b.addEventListener("click", busy(b, async () => { try { await fn(); } catch (e) { toast(e.message, "error"); } })); return b; };
      let guide = "No guide: the playlist doesn't name one. Add a guide link to get programmes.";
      if (p.guideSource) guide = "Guide for " + num(p.guideChannels) + " of " + plural(p.channels, "channel") + (p.guideSource === "playlist" ? ", found in the playlist" : (p.guides.length > 1 ? ", from your " + p.guides.length + " guide links" : ", from your guide link")) + ".";
      return h("div", { class: "card" },
        h("div", { class: "card-head" },
          h("div", { class: "card-title" }, h("div", { class: "device-icon" }, icon("playlists")),
            h("div", null, h("h2", null, p.label), h("div", { class: "muted small" }, p.source === "file" ? "From a file" : "From " + p.source))),
          h("div", { class: "btns" },
            act("Refresh", "", async () => { await api("POST", base + "/refresh", {}); load(); }),
            h("a", { class: "btn sm", href: "#/channels?id=" + enc(p.id) }, "Channels"),
            act("Check", "", async () => { await api("POST", base + "/check", {}); load(); }),
            state.me.user.role === "admin" ? act("Share", "", async () => { await shareDialog(p); load(); }) : null,
            act("Edit", "", async () => { await showDialog((close) => playlistForm(p, () => close(true))); load(); }),
            act("Delete", "danger", async () => {
              if (!await confirmDialog("Delete " + p.label + "?", "Its channels disappear from your devices on the next sync.", "Delete", true)) return;
              await api("DELETE", base); toast(p.label + " deleted.", "ok"); load();
            }))),
        p.loading ? h("p", { role: "status" }, "Loading channels and guide…") : null,
        p.checking ? h("p", { role: "status" }, "Checking every channel…") : null,
        p.healthAt ? h("p", null, p.dead ? [h("a", { href: "#/channels?id=" + enc(p.id) + "&state=dead" }, plural(p.dead, "channel")), " stopped working" + (p.hideDead ? " and hidden" : "") + ". "] : "No dead channels. ",
          p.blocked ? [h("a", { href: "#/channels?id=" + enc(p.id) + "&state=blocked" }, plural(p.blocked, "channel")), " refused this server but may still work for you. "] : null, h("span", { class: "muted small" }, "Checked ", timeEl(p.healthAt), ".")) : null,
        p.shared.length ? h("p", { class: "muted small" }, "Shared with " + plural(p.shared.length, "user") + ".") : null,
        p.channels ? h("p", null, plural(p.channels, "channel"), ". ", guide) : null,
        p.channels && (p.ownSettings || (p.connection && Object.keys(p.connection.headers).length)) ? h("p", { class: "muted small" }, "Connection settings: ",
          [p.ownSettings ? "the playlist names them for " + plural(p.ownSettings, "channel") + (p.connection && !p.connection.useOwn ? ", which you turned off" : "") : null,
            p.connection && Object.keys(p.connection.headers).length ? "you entered " + Object.keys(p.connection.headers).join(", ") : null].filter(Boolean).join("; "), ".") : null,
        p.skipped ? h("p", { class: "muted small" }, plural(p.skipped, "entry").replace("entrys", "entries") + " left out (films, episodes or addresses StreamForge can't open).") : null,
        p.error ? h("p", { class: "form-error" }, p.error, p.channels ? " Your devices keep the channels loaded before." : "") : null,
        p.guideError ? h("p", { class: "form-error" }, "Guide: " + p.guideError) : null,
        p.removed ? h("p", null, "You removed this playlist in an app. ", act("Show it again", "", async () => { await api("PATCH", base, {}); load(); })) : null,
        p.loadedAt ? h("p", { class: "muted small" }, "Loaded ", timeEl(p.loadedAt), ". Checked again every 6 hours.") : null);
    }

    load();
    return h("div", null,
      pageHead("Playlists", "Your own M3U playlists. Their channels and guide appear on all your devices, in Live TV, under the label you choose."),
      h("div", { class: "card" }, h("h2", null, "Add a playlist"),
        h("p", { class: "sub" }, "Only add playlists you have the right to use. Links are stored encrypted and aren't shown again."),
        playlistForm(null, () => { toast("Playlist added.", "ok"); load(); })),
      list);
  }

  // Hide, rename, renumber and regroup the channels of one playlist.
  function viewChannels() {
    const asked = new URLSearchParams(location.hash.split("?")[1] || ""), id = asked.get("id") || "";
    const base = "/api/playlists/" + enc(id);
    const box = h("div", null, loadingCard());
    const STATES = { ok: ["ok", "Works"], failing: ["", "Failed once"], dead: ["danger", "Dead"], blocked: ["", "Refused this server"] };
    let data, edits, dirty = false;

    // What the channels can be narrowed by. `of` gives a channel's values, `name` what to call one.
    const picks = { state: asked.get("state") || "" }; // survive saving
    let jump = !!picks.state;
    let words = "";
    const off = (c) => c.hidden || (!(edits.channels[c.id] || {}).group && !!(edits.groups[c.source] || {}).hide) || (edits.hideDead && c.state === "dead");
    const regions = typeof Intl !== "undefined" && Intl.DisplayNames ? new Intl.DisplayNames(undefined, { type: "region" }) : null;
    const tongues = regions ? new Intl.DisplayNames(undefined, { type: "language" }) : null;
    const QUALITIES = { "4k": "4K", fhd: "Full HD", hd: "HD", sd: "SD" };
    const FILTERS = [
      { id: "group", label: "Group", of: (c) => [c.group], order: () => edits.order },
      { id: "state", label: "Check result", of: (c) => [c.state || "none"], name: (v) => v === "none" ? "Not checked" : STATES[v][1], order: () => [...Object.keys(STATES), "none"] },
      { id: "country", label: "Country", of: (c) => [c.country], name: (v) => regions ? regions.of(v) : v },
      { id: "language", label: "Language", of: (c) => c.languages, name: (v) => tongues && /^[a-z]{2,3}$/.test(v) ? tongues.of(v) : v },
      { id: "quality", label: "Quality", of: (c) => [c.quality], name: (v) => QUALITIES[v], order: () => Object.keys(QUALITIES) },
      { id: "guide", label: "TV guide", of: (c) => [c.guide ? "yes" : "no"], name: (v) => v === "yes" ? "With guide" : "No guide", order: () => ["yes", "no"] },
      { id: "shown", label: "On your devices", of: (c) => [off(c) ? "no" : "yes"], name: (v) => v === "yes" ? "Shown" : "Hidden", order: () => ["yes", "no"] },
      { id: "from", label: "From", of: (c) => [c.from] },
    ];
    // The channels left by the words and every filter, or every filter but one.
    const matching = (except) => {
      const q = words.trim().toLowerCase(), on = FILTERS.filter((f) => f !== except && picks[f.id]);
      return data.channels.filter((c) => (!q || c.name.toLowerCase().includes(q) || c.group.toLowerCase().includes(q) || String(c.num) === q) && on.every((f) => f.of(c).includes(picks[f.id])));
    };

    const save = h("button", { class: "btn primary", type: "button" }, "Save changes");
    save.addEventListener("click", busy(save, async () => {
      try { await api("PUT", base + "/edits", edits); dirty = false; toast("Saved. Open apps show it in a moment.", "ok"); await load(); }
      catch (e) { toast(e.message, "error"); }
    }));
    const change = (map, key, patch) => {
      const x = Object.assign({}, map[key], patch);
      for (const k of Object.keys(x)) if (!x[k]) delete x[k];
      if (Object.keys(x).length) map[key] = x; else delete map[key];
      dirty = true;
    };

    async function load() {
      try { data = await api("GET", base + "/channels"); } catch (e) { fill(box, messageCard(e.message)); return; }
      edits = { channels: data.edits.channels || {}, groups: data.edits.groups || {}, order: data.groups.slice(), hideDead: !!data.edits.hideDead, shift: data.edits.shift || 0 };
      draw();
    }

    // Everything about one channel. Resolves to the values, or undefined when cancelled.
    function channelDialog(c, had) {
      return showDialog((close) => {
        const inp = (value, extra) => h("input", Object.assign({ class: "input", autocomplete: "off", value: String(value) }, extra));
        const row = (label, el, hint) => h("label", { class: "field" }, h("span", null, label), el, hint ? h("small", { class: "muted" }, hint) : null);
        const name = inp(c.name, { required: true }), number = inp(c.num, { type: "number", min: "1" }), group = inp(c.group, { required: true });
        const logo = inp(had.logo || "", { type: "url", inputmode: "url", placeholder: c.logo ? "has a logo, enter a link to replace it" : "https://…/logo.png" });
        const shift = inp(had.shift || 0, { type: "number", min: "-720", max: "720" });
        let guide = had.guide || "", guideName = had.guide ? c.guideName : "";
        const now = h("p"), find = inp("", { type: "search", placeholder: "Search the guides", "aria-label": "Search the guides" }), hits = h("div", { class: "picker tall" });
        const pick = (ref, label) => { guide = ref; guideName = label; show(); };
        const show = () => fill(now, "Guide: ", h("b", null, guide === "-" ? "none" : guide ? guideName : had.guide || !c.guide ? "found by itself" : c.guideName + ", found by itself"), " ",
          guide ? h("button", { class: "btn sm", type: "button", onclick: () => pick("", "") }, "Find by itself") : null, " ",
          guide !== "-" ? h("button", { class: "btn sm", type: "button", onclick: () => pick("-", "") }, "No guide") : null);
        let last = 0;
        const search = async () => {
          const mine = ++last;
          await new Promise((ok) => setTimeout(ok, 250));
          if (mine !== last) return;
          try {
            const r = await api("GET", base + "/guide-channels?q=" + enc(find.value.trim()));
            if (mine !== last) return;
            fill(hits, ...(r.channels.length ? r.channels.map((x) => h("button", { class: "btn sm", type: "button", onclick: () => pick(x.ref, x.name) }, x.name, " ", h("span", { class: "muted small" }, x.host)))
              : [h("span", { class: "muted small" }, r.total ? "Nothing found." : "This playlist has no guide yet.")]));
          } catch (e) { fill(hits, e.message); }
        };
        const connection = data.canConnect ? connectionFields(had.headers || {}, c.headers || {}, "For this channel only. What you leave empty stays as the playlist has it.") : null;
        find.addEventListener("input", search);
        find.addEventListener("focus", () => { if (!last) search(); });
        find.addEventListener("keydown", (e) => { if (e.key === "Enter") e.preventDefault(); });
        show();
        return h("form", { class: "dlg", onsubmit: (e) => {
          e.preventDefault();
          close({ name: name.value.trim(), num: +number.value || 0, group: group.value.trim(), logo: logo.value.trim(), shift: Math.trunc(+shift.value) || 0, guide, guideName, headers: connection ? connection.value() : {} });
        } },
          h("h3", null, "Edit " + c.name), h("p", null, "In the playlist it's called " + c.original + "."),
          row("Name", name), h("div", { class: "row" }, row("Number", number), row("Group", group)), row("Logo link", logo),
          now, find, hits, row("Move its guide by minutes", shift, "Programmes show an hour early? Enter 60. An hour late? Enter -60."),
          connection ? connection.box : null,
          h("div", { class: "btns" }, h("button", { type: "button", class: "btn ghost", onclick: () => close(undefined) }, "Cancel"), h("button", { type: "submit", class: "btn primary" }, "Done")));
      });
    }

    function draw() {
      const hideDead = h("input", { type: "checkbox", class: "chk", checked: edits.hideDead, onchange: () => { edits.hideDead = hideDead.checked; dirty = true; drawChannels(); } });
      const shift = h("input", { class: "input", type: "number", min: "-720", max: "720", step: "15", value: String(edits.shift), onchange: () => { edits.shift = Math.trunc(+shift.value) || 0; dirty = true; } });
      const search = h("input", { class: "input", type: "search", placeholder: "Name, number or group", value: words });
      const groupList = h("div");
      const drawGroups = () => fill(groupList, ...edits.order.map((g, i) => {
        const inside = data.channels.filter((c) => c.group === g);
        const sources = [...new Set(inside.filter((c) => !(edits.channels[c.id] || {}).group).map((c) => c.source))];
        const show = h("input", { type: "checkbox", class: "chk", disabled: !sources.length, checked: !sources.length || sources.some((s) => !(edits.groups[s] || {}).hide), "aria-label": "Show " + g,
          onchange: () => { sources.forEach((s) => change(edits.groups, s, { hide: !show.checked })); drawChannels(); } });
        const move = (d) => { const o = edits.order; [o[i], o[i + d]] = [o[i + d], o[i]]; dirty = true; drawGroups(); };
        return h("div", { class: "edit-row" }, show, h("span", { class: "grow" }, g, " ", h("span", { class: "muted small" }, plural(inside.length, "channel"))),
          h("button", { class: "btn sm", type: "button", disabled: i === 0, "aria-label": "Move " + g + " up", onclick: () => move(-1) }, "↑"),
          h("button", { class: "btn sm", type: "button", disabled: i === edits.order.length - 1, "aria-label": "Move " + g + " down", onclick: () => move(1) }, "↓"),
          h("button", { class: "btn sm", type: "button", disabled: !sources.length, onclick: async () => {
            const n = await promptDialog("Rename group", null, { label: "Name", value: g, ok: "Rename" });
            if (!n || !n.trim() || n.trim() === g) return;
            sources.forEach((s) => change(edits.groups, s, { name: n.trim() === s ? "" : n.trim() }));
            inside.forEach((c) => { if ((edits.channels[c.id] || {}).group) change(edits.channels, c.id, { group: n.trim() }); c.group = n.trim(); });
            edits.order[i] = n.trim(); edits.order = [...new Set(edits.order)]; if (picks.group === g) picks.group = n.trim(); drawGroups(); drawChannels();
          } }, "Rename"));
      }));

      const rows = h("div"), more = h("p", { class: "muted small" }), found = h("div", { class: "found" });
      const boxes = FILTERS.map((f) => {
        const el = h("select", { class: "input", onchange: () => { picks[f.id] = el.value; drawChannels(); } });
        return { f, el, row: h("label", { class: "field" }, h("span", null, f.label), el) };
      });
      const count = (f, list) => {
        const counts = new Map();
        for (const c of list) for (const v of f.of(c)) if (v) counts.set(v, (counts.get(v) || 0) + 1);
        return counts;
      };
      // Each filter offers only what is left by the others, with how many. One that can't narrow this playlist isn't shown.
      const drawFilters = () => boxes.forEach(({ f, el, row }) => {
        const counts = count(f, matching(f)), whole = [...count(f, data.channels).values()];
        const picked = picks[f.id] || "";
        if (picked && !counts.has(picked)) counts.set(picked, 0);
        const name = (v) => (f.name && f.name(v)) || v, order = f.order ? f.order() : null;
        const values = [...counts.keys()].sort((a, b) => order ? order.indexOf(a) - order.indexOf(b) : name(a).localeCompare(name(b)));
        fill(el, h("option", { value: "" }, "Any"), values.map((v) => h("option", { value: v }, name(v) + " (" + num(counts.get(v)) + ")")));
        el.value = picked;
        row.hidden = !picked && (!whole.length || (whole.length === 1 && whole[0] === data.channels.length));
      });
      const drawFound = (hits) => {
        const narrowed = words.trim() || FILTERS.some((f) => picks[f.id]);
        const all = (hide) => {
          const list = hits.filter((c) => c.hidden !== hide);
          return list.length ? h("button", { class: "btn sm", type: "button", onclick: () => {
            for (const c of list) { c.hidden = hide; change(edits.channels, c.id, { hide }); }
            drawChannels(); toast(plural(list.length, "channel") + (hide ? " hidden" : " shown") + ". Save to keep it.");
          } }, (hide ? "Hide " : "Show ") + (list.length === hits.length ? "all " : "") + num(list.length)) : null;
        };
        fill(found, h("span", { class: "grow" }, narrowed ? h("b", null, num(hits.length)) : null, narrowed ? " of " + plural(data.channels.length, "channel") : plural(data.channels.length, "channel")),
          narrowed ? [all(true), all(false), h("button", { class: "btn ghost sm", type: "button", onclick: () => {
            for (const k of Object.keys(picks)) picks[k] = "";
            words = search.value = ""; drawChannels();
          } }, "Clear filters")] : null);
      };
      const drawChannels = () => {
        const hits = matching();
        drawFilters(); drawFound(hits);
        fill(rows, hits.length ? null : h("div", { class: "empty" }, "No channels match."), ...hits.slice(0, 200).map((c) => {
          const show = h("input", { type: "checkbox", class: "chk", checked: !c.hidden, "aria-label": "Show " + c.name, onchange: () => { c.hidden = !show.checked; change(edits.channels, c.id, { hide: c.hidden }); drawFound(matching()); } });
          const st = STATES[c.state];
          return h("div", { class: "edit-row" }, show, h("span", { class: "grow" }, h("span", { class: "muted small" }, c.num + " "), c.name, " ", h("span", { class: "muted small" }, c.group), " ",
            h("div", { class: "muted small" }, c.guide ? "Guide: " + c.guideName + (c.byHand ? " (chosen by you)" : "") : "No guide",
              (edits.channels[c.id] || {}).headers ? " · Connection settings by you" : c.headers ? " · Connection settings" : ""),
            st ? h("span", { class: "badge " + st[0] }, st[1]) : null),
            h("button", { class: "btn sm", type: "button", onclick: async () => {
              const v = await channelDialog(c, edits.channels[c.id] || {});
              if (!v) return;
              const patch = { logo: v.logo, guide: v.guide, shift: v.shift, headers: Object.keys(v.headers).length ? v.headers : null };
              if (v.name !== c.name) patch.name = v.name === c.original ? "" : v.name;
              if (v.num && v.num !== c.num) patch.num = v.num;
              if (v.group !== c.group) { patch.group = v.group; if (!edits.order.includes(v.group)) edits.order.push(v.group); }
              change(edits.channels, c.id, patch);
              Object.assign(c, { name: v.name, num: v.num || c.num, group: v.group, logo: v.logo || c.logo, guide: v.guide === "-" ? false : c.guide || !!v.guide, guideName: v.guide ? v.guideName : c.guideName, byHand: !!v.guide });
              drawChannels(); drawGroups();
            } }, "Edit"));
        }));
        more.textContent = hits.length > 200 ? "Showing the first 200 of " + num(hits.length) + ". Filter or search to find the rest." : "";
      };
      search.addEventListener("input", () => { words = search.value; drawChannels(); });
      const reset = h("button", { class: "btn ghost", type: "button", onclick: async () => {
        if (!await confirmDialog("Undo all changes?", "Names, groups, numbers, hidden channels and their connection settings go back to what the playlist says.", "Undo all", true)) return;
        edits = { channels: {}, groups: {}, order: [], hideDead: false, shift: 0 }; save.click();
      } }, "Undo all changes");
      const channels = h("div", { class: "card jump" }, h("h2", null, "Channels"),
        h("div", { class: "row filters" }, h("label", { class: "field grow2" }, h("span", null, "Find a channel"), search), boxes.map((b) => b.row)), found, rows, more);
      fill(box,
        h("div", { class: "card" }, h("label", { class: "inline-check" }, hideDead, "Hide channels that stopped working"),
          h("p", { class: "sub" }, "Dead means two checks in a row failed. A channel comes back when it works again."),
          h("label", { class: "field" }, h("span", null, "Move the whole guide by minutes"), shift, h("small", { class: "muted" }, "For a guide in the wrong time zone, e.g. 60 or -120. One channel can be moved under Edit.")), h("div", { class: "btns" }, save, reset)),
        // Folded when long, so that the channels aren't far below.
        h("details", { class: "card fold", open: edits.order.length <= 12 }, h("summary", null, h("h2", null, "Groups"), h("span", { class: "muted small" }, num(edits.order.length))), groupList),
        channels);
      drawGroups(); drawChannels();
      // Opened from "4 channels refused this server": straight to them.
      if (jump) { jump = false; channels.scrollIntoView(); }
    }
    load();
    return h("div", null, pageHead("Channels", "Changes stay when the playlist refreshes.", h("a", { class: "btn", href: "#/playlists", onclick: async (e) => {
      if (!dirty) return;
      e.preventDefault();
      if (await confirmDialog("Leave without saving?", "Your changes are lost.", "Leave", true)) location.hash = "#/playlists";
    } }, "Back")), box);
  }

  // ---------- Addons ----------
  function viewAddons() {
    const matrix = h("div", null, loadingCard());
    const err = h("div", { class: "form-error" });
    const url = h("input", { class: "input", required: true, placeholder: "https://…/manifest.json or stremio://…", autocomplete: "off", spellcheck: "false", inputmode: "url" });
    const name = h("input", { class: "input", placeholder: "from the manifest", autocomplete: "off" });
    const all = h("input", { type: "checkbox", class: "chk" });
    const btn = h("button", { class: "btn primary", type: "submit" }, "Add addon");
    const form = h("form", { onsubmit: (e) => { e.preventDefault(); add(); } },
      h("div", { class: "row" },
        h("label", { class: "field grow2" }, h("span", null, "Manifest URL"), url),
        h("label", { class: "field" }, h("span", null, "Name (optional)"), name),
        btn),
      h("label", { class: "inline-check" }, all, "Give it to all users (including users created later)"), err);
    const add = busy(btn, async () => {
      err.textContent = "";
      try {
        const v = await api("POST", "/api/admin/addons", { url: url.value.trim(), name: name.value.trim(), allUsers: all.checked });
        url.value = name.value = ""; all.checked = false;
        toast(v.fetchError ? "Added " + v.name + " (manifest: " + v.fetchError + ")." : "Added " + v.name + ".", v.fetchError ? "" : "ok");
        load();
      } catch (e) { err.textContent = e.message; }
    });

    async function load() {
      try {
        const [lib, u] = await Promise.all([api("GET", "/api/admin/addons"), api("GET", "/api/users")]);
        fill(matrix, lib.addons.length ? table(lib.addons, u.users) : messageCard("The library is empty. Add an addon above, then tick who gets it."));
      } catch (e) { fill(matrix, messageCard(e.message)); }
    }

    function table(addons, users) {
      const head = h("tr", null, h("th", null, "Addon"), h("th", { class: "center" }, "All users"),
        users.map((u) => h("th", { class: "center user-col" }, h("a", { class: "user-link", href: "#/user?id=" + enc(u.id) }, u.username))),
        h("th", null, ""));
      const rows = addons.map((v) => {
        const base = "/api/admin/addons/" + enc(v.id);
        const assigned = new Set(v.users.map((x) => x.id));
        const allCb = h("input", { type: "checkbox", class: "chk", checked: v.allUsers, "aria-label": v.name + " for all users" });
        allCb.addEventListener("change", async () => {
          const on = allCb.checked;
          if (!on) {
            const ok = await confirmDialog("Stop giving " + v.name + " to everyone?", "Users without a direct tick lose it on their next sync.", "Continue", true);
            if (!ok) { allCb.checked = true; return; }
          }
          try { await api("PATCH", base, { allUsers: on }); toast(v.name + (on ? " now goes to all users." : " is no longer for all users."), "ok"); load(); }
          catch (e) { allCb.checked = !on; toast(e.message, "error"); }
        });
        const cells = users.map((u) => {
          const cb = h("input", { type: "checkbox", class: "chk", checked: v.allUsers || assigned.has(u.id), disabled: v.allUsers, title: v.allUsers ? "Assigned to all users" : null, "aria-label": v.name + " for " + u.username });
          cb.addEventListener("change", async () => {
            try {
              await api(cb.checked ? "PUT" : "DELETE", base + "/users/" + enc(u.id));
              toast(v.name + (cb.checked ? " assigned to " : " removed from ") + u.username + ".", "ok");
            } catch (e) { cb.checked = !cb.checked; toast(e.message, "error"); }
          });
          return h("td", { class: "center" }, cb);
        });
        const refresh = h("button", { class: "btn sm", type: "button", title: "Test the connection and refresh the manifest" }, "Test & refresh");
        refresh.addEventListener("click", busy(refresh, async () => {
          try { const r = await api("POST", base + "/refresh"); toast(r.fetchError ? "Manifest: " + r.fetchError : "Manifest updated.", r.fetchError ? "error" : "ok"); load(); }
          catch (e) { toast(e.message, "error"); }
        }));
        const edit = h("button", { class: "btn sm", type: "button", onclick: async () => {
          const r = await formDialog("Edit " + v.name, "Leave the name empty to use the manifest's name.", [
            { key: "name", label: "Name", value: v.customName, placeholder: v.manifestName || "" },
            { key: "order", label: "Order (lower comes first)", value: v.order, type: "number" },
          ]);
          if (!r) return;
          const body = { name: r.name };
          if (r.order != null) body.order = r.order;
          try { await api("PATCH", base, body); toast("Saved.", "ok"); load(); } catch (e) { toast(e.message, "error"); }
        } }, "Edit");
        const del = h("button", { class: "btn sm danger", type: "button", onclick: async () => {
          const ok = await confirmDialog("Delete " + v.name + "?", "It is removed from the library and from every user it was assigned to.", "Delete", true);
          if (!ok) return;
          try { await api("DELETE", base); toast(v.name + " deleted.", "ok"); load(); } catch (e) { toast(e.message, "error"); }
        } }, "Delete");
        return h("tr", null,
          h("td", null, h("div", { class: "addon-cell" }, addonLogo(v.logo),
            h("div", { class: "addon-info" },
              h("div", null, h("b", null, v.name), v.version ? h("span", { class: "muted small" }, " v" + v.version) : null),
              v.description ? h("div", { class: "muted small clamp" }, v.description) : null,
              h("div", { class: "mono muted small url", title: v.transportUrl }, v.transportUrl),
              v.fetchError ? h("div", { class: "badge warn", title: v.fetchError }, "Manifest: " + v.fetchError) : null))),
          h("td", { class: "center" }, allCb),
          cells,
          h("td", { class: "actions" }, refresh, edit, del));
      });
      return h("div", { class: "card" },
        h("h2", null, "Who gets what"), h("p", { class: "sub" }, "Ticked users get the addon installed on all their devices and can't remove it. Unticking removes it from their devices."),
        h("div", { class: "table-wrap" }, h("table", { class: "matrix" }, h("thead", null, head), h("tbody", null, rows))));
    }

    load();
    return h("div", null,
      pageHead("Addons", "An addon library you manage. Devices fetch each manifest themselves; the server only checks it to show its name and logo."),
      h("div", { class: "card" }, h("h2", null, "Add an addon"), h("p", { class: "sub" }, "Paste the (configured) manifest link. stremio:// links work too."), form),
      matrix);
  }

  // ---------- Default settings ----------
  function viewDefaults() {
    const body = h("div", null, loadingCard());
    async function load() {
      try {
        const r = await api("GET", "/api/admin/settings");
        const editor = settingsEditor(r.keys.map((k) => ({ spec: k, managedValue: k.key in r.defaults ? r.defaults[k.key] : null })), false);
        const save = h("button", { class: "btn primary", type: "button" }, "Save defaults");
        save.addEventListener("click", busy(save, async () => {
          const values = editor.changes();
          if (!Object.keys(values).length) { toast("Nothing changed."); return; }
          try { await api("PUT", "/api/admin/settings/defaults", { values }); toast("Defaults saved. New users get them automatically.", "ok"); load(); }
          catch (e) { toast(e.message, "error"); }
        }));
        const push = h("button", { class: "btn", type: "button" }, "Push to all existing users");
        push.addEventListener("click", busy(push, async () => {
          if (Object.keys(editor.changes()).length) { toast("Save your changes first.", "error"); return; }
          const ok = await confirmDialog("Push defaults to everyone?", "Every existing user gets these values as managed (locked) settings, replacing their own values for these keys.", "Push to all users");
          if (!ok) return;
          try { const res = await api("POST", "/api/admin/settings/defaults/apply"); toast("Pushed to " + plural(res.users, "user") + ".", "ok"); }
          catch (e) { toast(e.message, "error"); }
        }));
        fill(body, h("div", { class: "card" },
          h("h2", null, "Defaults for all users"),
          h("p", { class: "sub" }, "Values set here are applied as managed settings to every user created from now on. Leave a setting at “— not set” to let users choose. Per-user overrides live on each user's page."),
          editor.el,
          h("div", { class: "btns end" }, push, save)));
      } catch (e) { fill(body, messageCard(e.message)); }
    }
    load();
    return h("div", null, pageHead("Default settings", "Synced app settings you set for everyone."), body);
  }

  // ---------- User detail ----------
  function viewUser() {
    const id = qparam("id");
    const root = h("div", null, pageHead("User", null), loadingCard());
    if (!id) { fill(root, pageHead("User", null), messageCard("No user selected.")); return root; }
    const userBase = "/api/admin/users/" + enc(id);

    async function load() {
      try {
        const [d, conns, all] = await Promise.all([api("GET", userBase), api("GET", "/api/admin/dispatcharr"), api("GET", "/api/users")]);
        draw(d, conns.servers, all.users);
      } catch (e) { fill(root, pageHead("User", null), messageCard(e.message)); }
    }

    function draw(d, conns, allUsers) {
      const u = d.user;
      const copyBtn = h("button", { class: "btn", type: "button", onclick: () => copyFrom(u, allUsers) }, "Copy from user…");
      const head = pageHead(u.username,
        (u.role === "admin" ? "Administrator" : "Member") + " · created " + fullDate(u.createdAt),
        h("div", { class: "toolbar" }, h("a", { class: "btn ghost", href: "#/users" }, "← Users"), copyBtn));
      const s = d.stats;
      const stats = h("div", { class: "stats" },
        stat("Records", num(s.records), "across " + s.collections.length + " collections"),
        stat("Devices", num(d.devices.length), d.devices.length ? "latest: " + d.devices.slice().sort((a, b) => b.lastSeenAt - a.lastSeenAt)[0].name : "none yet"),
        stat("Last sync", s.lastSyncAt ? ago(s.lastSyncAt) : "never", s.lastSyncAt ? fullDate(s.lastSyncAt) : ""),
        stat("Revision", num(s.rev), "server change counter"));
      const notes = [];
      if (u.disabled) notes.push(h("div", { class: "card warn-card" }, "This account is disabled. Assignments are kept and apply again when it is re-enabled."));
      if (u.role === "admin") notes.push(h("div", { class: "card note-card" }, "Administrators' own devices may change managed records of their account; members' devices can't."));
      fill(root, ...[head, ...notes, stats,
        devicesCard(d), dispatcharrCard(d, conns), addonsCard(d), settingsCard(d), dismissedCard(d), countsCard(d)].filter(Boolean));
    }

    function dismissedCard(d) {
      const list = d.dismissed || [];
      if (!list.length) return null;
      const kinds = { servers: "Dispatcharr", addons: "Addon", settings: "Setting" };
      const rows = list.map((x) => {
        const btn = h("button", { class: "btn sm", type: "button" }, "Push again");
        btn.addEventListener("click", busy(btn, async () => {
          const ok = await confirmDialog("Push " + x.name + " again?", "It comes back on " + d.user.username + "'s devices on their next sync. They can remove it again.", "Push again", false);
          if (!ok) return;
          try { await api("POST", userBase + "/dismissed/restore", { collection: x.collection, id: x.id }); toast(x.name + " pushed again.", "ok"); load(); }
          catch (e) { toast(e.message, "error"); }
        }));
        return h("tr", null,
          h("td", null, h("b", null, x.name), x.collection !== "settings" ? h("div", { class: "mono muted small url", title: x.id }, x.id) : null),
          h("td", null, h("span", { class: "badge" }, kinds[x.collection] || x.collection)),
          h("td", { class: "muted" }, timeEl(x.dismissedAt)),
          h("td", { class: "actions" }, btn));
      });
      return h("div", { class: "card" },
        h("h2", null, "Removed by user"),
        h("p", { class: "sub" }, "Managed items " + d.user.username + " chose to continue without. They stay assigned but aren't sent to their devices until you push them again or they restore them in the app."),
        h("div", { class: "table-wrap" }, h("table", null, h("thead", null, h("tr", null, h("th", null, "Item"), h("th", null, "Kind"), h("th", null, "Removed"), h("th", null, ""))), h("tbody", null, rows))));
    }

    function devicesCard(d) {
      const rows = d.devices.sort((a, b) => b.lastSeenAt - a.lastSeenAt).map((x) => h("tr", null,
        h("td", null, h("div", { class: "mini-dev" }, h("span", { class: "mini-icon" }, icon(x.platform)), h("b", null, x.name))),
        h("td", { class: "muted" }, PLATFORM_NAMES[x.platform] || x.platform),
        h("td", null, h("span", { class: "scope-list" }, x.scopes.map((sc) => h("span", { class: "badge" + (sc === "secrets" ? " accent-soft" : "") }, sc)))),
        h("td", { class: "muted" }, timeEl(x.lastSeenAt))));
      return h("div", { class: "card" },
        h("div", { class: "card-head" }, h("div", null, h("h2", null, "Devices"), h("p", { class: "sub" }, "Signed-in apps and browsers. Only devices with the Secrets scope receive Dispatcharr credentials.")),
          h("a", { class: "btn sm", href: "#/devices?user=" + enc(id) }, "Manage devices")),
        rows.length ? h("div", { class: "table-wrap" }, h("table", null, h("thead", null, h("tr", null, h("th", null, "Device"), h("th", null, "Platform"), h("th", null, "Scopes"), h("th", null, "Active"))), h("tbody", null, rows)))
          : h("div", { class: "empty" }, "No devices yet."));
    }

    function dispatcharrCard(d, conns) {
      const assigned = new Set(d.dispatcharr.map((x) => x.serverId));
      const rows = d.dispatcharr.map((x) => {
        const base = "/api/admin/dispatcharr/" + enc(x.serverId) + "/users/" + enc(id);
        return h("tr", null,
          h("td", null, h("b", null, x.serverName), h("div", { class: "mono muted small" }, x.serverUrl)),
          h("td", null, authLabel(x.authMode), x.username ? h("span", { class: "muted" }, " · " + x.username) : null),
          h("td", null, credBadges(x)),
          h("td", { class: "actions" },
            h("button", { class: "btn sm", type: "button", onclick: async () => {
              const body = await credentialsDialog(x.serverName + " · " + d.user.username, x);
              if (!body) return;
              try { await api("PUT", base, body); toast("Credentials updated.", "ok"); load(); } catch (e) { toast(e.message, "error"); }
            } }, "Credentials"),
            h("button", { class: "btn sm danger", type: "button", onclick: async () => {
              const ok = await confirmDialog("Remove " + x.serverName + "?", "It disappears from " + d.user.username + "'s devices on their next sync, with its credentials.", "Remove", true);
              if (!ok) return;
              try { await api("DELETE", base); toast("Removed.", "ok"); load(); } catch (e) { toast(e.message, "error"); }
            } }, "Unassign")));
      });
      const avail = conns.filter((c) => !assigned.has(c.id));
      const sel = h("select", { class: "input", "aria-label": "Connection to assign" }, avail.map((c) => h("option", { value: c.id }, c.name)));
      const assignBtn = h("button", { class: "btn primary sm", type: "button", disabled: !avail.length, onclick: async () => {
        const c = avail.find((x) => x.id === sel.value);
        if (!c) return;
        const body = await credentialsDialog("Assign " + c.name + " to " + d.user.username, null);
        if (!body) return;
        try { await api("PUT", "/api/admin/dispatcharr/" + enc(c.id) + "/users/" + enc(id), body); toast(c.name + " assigned.", "ok"); load(); }
        catch (e) { toast(e.message, "error"); }
      } }, "Assign");
      const own = d.servers.filter((x) => !x.managed);
      return h("div", { class: "card" },
        h("div", { class: "card-head" }, h("div", null, h("h2", null, "Dispatcharr"), h("p", { class: "sub" }, "Managed connections with this user's own credentials.")),
          avail.length ? h("div", { class: "inline-assign" }, sel, assignBtn) : h("a", { class: "btn sm ghost", href: "#/dispatcharr" }, conns.length ? "All connections assigned" : "Add a connection")),
        rows.length ? h("div", { class: "table-wrap" }, h("table", null, h("thead", null, h("tr", null, h("th", null, "Connection"), h("th", null, "Account"), h("th", null, "Credentials"), h("th", null, ""))), h("tbody", null, rows)))
          : h("div", { class: "empty" }, "No managed Dispatcharr connections."),
        own.length ? h("div", { class: "subsection" }, h("h3", null, "Their own servers"), h("p", { class: "sub" }, "Added on their devices; synced but not managed."),
          h("ul", { class: "plain-list" }, own.map((x) => h("li", null, h("b", null, x.name || "Dispatcharr"), h("span", { class: "mono muted small" }, " " + x.url), x.authMode ? h("span", { class: "muted small" }, " · " + authLabel(x.authMode) + (x.username ? " · " + x.username : "")) : null)))) : null);
    }

    function addonsCard(d) {
      const rows = d.addons.map((x) => {
        const label = x.source === "all" ? managedBadge("All users") : x.managed ? managedBadge("Assigned") : h("span", { class: "badge" }, "Their own");
        const unassign = x.managed && x.source === "direct" && x.libraryId ? h("button", { class: "btn sm danger", type: "button", onclick: async () => {
          const ok = await confirmDialog("Remove " + x.name + "?", "It is uninstalled from " + d.user.username + "'s devices on their next sync.", "Remove", true);
          if (!ok) return;
          try { await api("DELETE", "/api/admin/addons/" + enc(x.libraryId) + "/users/" + enc(id)); toast("Removed.", "ok"); load(); } catch (e) { toast(e.message, "error"); }
        } }, "Unassign") : x.source === "all" ? h("a", { class: "btn sm ghost", href: "#/addons", title: "Assigned to all users — change it on the Addons page" }, "Addons page") : null;
        return h("tr", null,
          h("td", null, h("div", { class: "addon-cell" }, addonLogo(x.logo), h("div", { class: "addon-info" },
            h("b", null, x.name || "Addon"), h("div", { class: "mono muted small url", title: x.transportUrl }, x.transportUrl)))),
          h("td", null, x.enabled ? h("span", { class: "badge ok" }, "Enabled") : h("span", { class: "badge" }, "Disabled")),
          h("td", null, label),
          h("td", { class: "actions" }, unassign));
      });
      const avail = d.libraryAddons.filter((a) => !a.allUsers && !a.assigned);
      const sel = h("select", { class: "input", "aria-label": "Addon to assign" }, avail.map((a) => h("option", { value: a.id }, a.name)));
      const assignBtn = h("button", { class: "btn primary sm", type: "button" }, "Assign");
      assignBtn.addEventListener("click", busy(assignBtn, async () => {
        if (!sel.value) return;
        try { await api("PUT", "/api/admin/addons/" + enc(sel.value) + "/users/" + enc(id)); toast("Addon assigned.", "ok"); load(); } catch (e) { toast(e.message, "error"); }
      }));
      return h("div", { class: "card" },
        h("div", { class: "card-head" }, h("div", null, h("h2", null, "Addons"), h("p", { class: "sub" }, "Everything installed for this user — managed by you, or added on their devices.")),
          avail.length ? h("div", { class: "inline-assign" }, sel, assignBtn) : h("a", { class: "btn sm ghost", href: "#/addons" }, "Addon library")),
        rows.length ? h("div", { class: "table-wrap" }, h("table", null, h("thead", null, h("tr", null, h("th", null, "Addon"), h("th", null, "State"), h("th", null, "Source"), h("th", null, ""))), h("tbody", null, rows)))
          : h("div", { class: "empty" }, "No addons synced yet."));
    }

    function settingsCard(d) {
      const editor = settingsEditor(d.settings.map((x) => ({ spec: x, current: x.value, managedValue: x.managed ? x.managedValue : null })), true);
      const save = h("button", { class: "btn primary", type: "button" }, "Save managed settings");
      save.addEventListener("click", busy(save, async () => {
        const values = editor.changes();
        if (!Object.keys(values).length) { toast("Nothing changed."); return; }
        try { await api("PUT", userBase + "/settings", { values }); toast("Settings saved. Their devices pick them up on the next sync.", "ok"); load(); }
        catch (e) { toast(e.message, "error"); }
      }));
      return h("div", { class: "card" },
        h("h2", null, "Settings"),
        h("p", { class: "sub" }, "A managed value is pushed to all of this user's devices and locked there. Set it back to “— not set” to release it (the value stays, but they can change it again)."),
        editor.el, h("div", { class: "btns end" }, save));
    }

    function countsCard(d) {
      const cs = d.stats.collections;
      const max = Math.max(1, ...cs.map((c) => c.count + c.deleted));
      return h("div", { class: "card" }, h("h2", null, "Records"), h("p", { class: "sub" }, "Synced records per collection."),
        cs.length ? h("div", { class: "bars" }, cs.map((c) => {
          const fill = h("div", { class: "bar-fill" });
          fill.style.width = Math.max(1, (c.count / max) * 100) + "%";
          return h("div", { class: "bar-row" }, h("div", { class: "name", title: c.collection }, c.collection), h("div", { class: "bar-track" }, fill),
            h("div", { class: "num" }, num(c.count), c.deleted ? h("small", null, num(c.deleted) + " deleted") : null));
        })) : h("div", { class: "empty" }, "Nothing synced yet."));
    }

    async function copyFrom(target, allUsers) {
      const others = allUsers.filter((x) => x.id !== target.id);
      if (!others.length) { toast("There's no other user to copy from.", "error"); return; }
      const res = await showDialog((close) => {
        const sel = h("select", { class: "input" }, others.map((x) => h("option", { value: x.id }, x.username)));
        const boxes = [["addons", "Addons"], ["servers", "Dispatcharr servers (with their credentials)"], ["settings", "Settings"]].map(([k, l]) => {
          const cb = h("input", { type: "checkbox", class: "chk", checked: true });
          return { k, cb, el: h("label", { class: "inline-check" }, cb, l) };
        });
        return h("form", { class: "dlg", onsubmit: (e) => {
          e.preventDefault();
          const body = { from: sel.value };
          for (const b of boxes) body[b.k] = b.cb.checked;
          close(body);
        } },
          h("h3", null, "Copy configuration to " + target.username),
          h("p", null, "Takes the other user's current addons, Dispatcharr servers and settings and assigns the same to " + target.username + " as managed configuration. Dispatcharr accounts are usually per person — review the credentials afterwards."),
          h("label", { class: "field" }, h("span", null, "Copy from"), sel),
          h("div", { class: "field" }, boxes.map((b) => b.el)),
          h("div", { class: "btns" },
            h("button", { type: "button", class: "btn ghost", onclick: () => close(undefined) }, "Cancel"),
            h("button", { type: "submit", class: "btn primary" }, "Copy")));
      });
      if (!res) return;
      try {
        const c = await api("POST", userBase + "/copy", res);
        toast("Copied " + plural(c.addons, "addon") + ", " + plural(c.servers, "server") + " and " + plural(c.settings, "setting") + ".", "ok");
        load();
      } catch (e) { toast(e.message, "error"); }
    }

    load();
    return root;
  }

  // ---------- Activity ----------
  function viewActivity() {
    const isAdmin = state.me.user.role === "admin";
    const tbody = h("tbody", null, h("tr", null, h("td", { colspan: 5, class: "empty" }, "Loading…")));
    const more = h("button", { class: "btn sm", type: "button", hidden: true }, "Load older");
    let before = 0;
    let first = true;
    async function load() {
      try {
        const r = await api("GET", "/api/audit?limit=100" + (before ? "&before=" + before : ""));
        if (first) { fill(tbody); first = false; }
        for (const e of r.events) tbody.append(row(e));
        if (!tbody.children.length) tbody.append(h("tr", null, h("td", { colspan: 5, class: "empty" }, "No activity yet.")));
        if (r.events.length) before = r.events[r.events.length - 1].id;
        more.hidden = r.events.length < 100;
      } catch (e) { fill(tbody, h("tr", null, h("td", { colspan: 5, class: "empty" }, e.message))); }
    }
    more.addEventListener("click", busy(more, load));
    function evClass(ev) {
      if (/failed/.test(ev)) return "bad";
      if (/^(device\.revoke|user\.(disable|delete)|logout)/.test(ev)) return "warn";
      if (/^pair/.test(ev)) return "pair";
      if (/^admin\./.test(ev)) return "admin";
      if (/^(login|signup|setup)/.test(ev)) return ev.split(".")[0];
      return "";
    }
    function row(e) {
      return h("tr", null,
        h("td", { class: "muted" }, timeEl(e.ts)),
        h("td", null, e.username || "—"),
        h("td", null, h("span", { class: "ev " + evClass(e.event) }, e.event)),
        h("td", null, e.detail),
        h("td", { class: "mono muted" }, e.ip));
    }
    load();
    return h("div", null,
      pageHead("Activity", isAdmin ? "Sign-ins, pairings, revocations and account changes on this server." : "Sign-ins, pairings and changes on your account."),
      h("div", { class: "card" }, h("div", { class: "table-wrap" },
        h("table", null, h("thead", null, h("tr", null, h("th", null, "When"), h("th", null, "User"), h("th", null, "Event"), h("th", null, "Details"), h("th", null, "IP"))), tbody))),
      more);
  }

  // ---------- Account ----------
  function viewAccount() {
    const me = state.me;
    const err = h("div", { class: "form-error" });
    const cur = h("input", { class: "input", type: "password", autocomplete: "current-password", required: true });
    const n1 = h("input", { class: "input", type: "password", autocomplete: "new-password", minlength: 8, required: true });
    const n2 = h("input", { class: "input", type: "password", autocomplete: "new-password", minlength: 8, required: true });
    const btn = h("button", { class: "btn primary", type: "submit" }, "Change password");
    const form = h("form", { onsubmit: (e) => { e.preventDefault(); submit(); } },
      h("label", { class: "field" }, h("span", null, "Current password"), cur),
      h("div", { class: "row" },
        h("label", { class: "field" }, h("span", null, "New password"), n1),
        h("label", { class: "field" }, h("span", null, "Repeat new password"), n2)),
      err, btn);
    const submit = busy(btn, async () => {
      err.textContent = "";
      if (n1.value !== n2.value) { err.textContent = "New passwords don't match."; return; }
      try {
        await api("POST", "/api/me/password", { current: cur.value, new: n1.value });
        cur.value = n1.value = n2.value = "";
        toast("Password changed.", "ok");
      } catch (e) { err.textContent = e.message; }
    });
    const origin = location.origin;
    return h("div", null,
      pageHead("Account", null),
      h("div", { class: "card" },
        h("h2", null, "Profile"), h("p", { class: "sub" }, "Your account on this server."),
        h("dl", { class: "kv" },
          h("dt", null, "Username"), h("dd", null, me.user.username),
          h("dt", null, "Role"), h("dd", null, me.user.role === "admin" ? "Administrator" : "Member"),
          h("dt", null, "Member since"), h("dd", null, fullDate(me.user.createdAt)),
          h("dt", null, "Server"), h("dd", null, me.server.name + " · v" + me.server.version),
          h("dt", null, "Server URL"), h("dd", { class: "mono" }, origin))),
      h("div", { class: "card" },
        h("h2", null, "Connect the app"),
        h("p", { class: "sub" }, "In StreamForge’s sync settings on iPhone, iPad or Android, enter the server URL above, then your username and password. On a TV, choose to pair with a code and approve it on the Pair a TV page.")),
      h("div", { class: "card" }, h("h2", null, "Change password"), h("p", { class: "sub" }, "Devices that are already signed in stay signed in."), form),
      twoStepCard());
  }

  function twoStepCard() {
    const box = h("div", null, "Loading…");
    const ask = (title, text) => promptDialog(title, text, { label: "Your password", type: "password", autocomplete: "current-password", ok: "Continue" });
    const act = (label, cls, fn) => { const b = h("button", { class: "btn " + cls, type: "button" }, label); b.addEventListener("click", busy(b, async () => { try { await fn(); } catch (e) { toast(e.message, "error"); } })); return b; };
    async function load() {
      try {
        const s = await api("GET", "/api/me/twostep");
        if (s.enabled) {
          fill(box, h("p", null, h("span", { class: "badge ok" }, "On"), " " + plural(s.recoveryLeft, "recovery code") + " left."),
            h("p", { class: "sub" }, "In the StreamForge app, type your password and, right after it, the 6-digit code. Or pair the device with a code on the Pair a TV page."),
            act("Turn off", "danger", async () => {
              const pw = await ask("Turn off two-step sign-in", "Only your password will be needed to sign in.");
              if (pw) { await api("POST", "/api/me/twostep/disable", { password: pw }); toast("Two-step sign-in is off."); load(); }
            }));
        } else {
          fill(box, act("Turn on", "primary", async () => {
            const pw = await ask("Turn on two-step sign-in", "You need an authenticator app, such as Passwords on iPhone or Google Authenticator.");
            if (pw) setup(await api("POST", "/api/me/twostep", { password: pw }));
          }));
        }
      } catch (e) { fill(box, e.message); }
    }
    function setup(s) {
      const code = h("input", { class: "input", inputmode: "numeric", autocomplete: "one-time-code", maxlength: "7", required: true, placeholder: "123456" });
      const err = h("div", { class: "form-error" });
      const btn = h("button", { class: "btn primary", type: "submit" }, "Turn on");
      const submit = busy(btn, async () => {
        err.textContent = "";
        try {
          const r = await api("POST", "/api/me/twostep/enable", { code: code.value });
          const text = r.recoveryCodes.join("\n");
          fill(box, h("p", null, h("b", null, "Save these recovery codes now.")), h("p", { class: "sub" }, "Each one signs you in once if you lose your phone. They aren't shown again."),
            h("pre", { class: "mono codes" }, text), h("div", { class: "btns" }, act("Copy", "", () => copyText(text)), act("I saved them", "primary", load)));
        } catch (e) { err.textContent = e.message; }
      });
      fill(box, h("form", { onsubmit: (e) => { e.preventDefault(); submit(); } },
        h("p", null, "1. On your phone, ", h("a", { href: s.link }, "open this in your authenticator app"), ", or add the key by hand:"),
        h("p", { class: "mono codes" }, s.secret.match(/.{1,4}/g).join(" ")),
        h("label", { class: "field" }, h("span", null, "2. Type the 6-digit code it shows"), code), err, btn));
    }
    load();
    return h("div", { class: "card" }, h("h2", null, "Two-step sign-in"), h("p", { class: "sub" }, "Asks for a code from your phone when someone signs in with your password."), box);
  }

  // ---------- render ----------
  function render() {
    if (state.setup && state.setup.needsSetup) { fill($app, viewSetup()); document.title = "Set up · StreamForge Sync"; return; }
    if (location.hash.startsWith("#/invite")) { fill($app, viewInvite()); document.title = "Invitation · StreamForge Sync"; return; }
    if (inApp && (!state.token || !state.me)) { fill($app, authCard("Signed out", "Close this page, then open the dashboard again. If that doesn't help, sign in again in the app's settings.", null)); return; }
    if (state.signup !== null && !state.me) { fill($app, viewSignUp()); document.title = "Create an account · StreamForge Sync"; return; }
    if (!state.token || !state.me) { fill($app, viewSignIn()); document.title = "Sign in · StreamForge Sync"; return; }
    const route = currentRoute();
    fill($app, shell(route, route.view()));
    document.title = route.label + " · " + state.me.server.name;
    // On a phone the menu is one row wider than the screen.
    const nav = $app.querySelector(".nav"), here = nav && nav.querySelector(".active");
    if (here) nav.scrollLeft = here.offsetLeft - nav.offsetLeft - (nav.clientWidth - here.offsetWidth) / 2;
    const auto = $app.querySelector("[autofocus]");
    if (auto) auto.focus();
  }

  if (inApp) document.addEventListener("click", (e) => {
    const a = e.target instanceof Element && e.target.closest("a[download]");
    if (a) { e.preventDefault(); inApp.download(a.getAttribute("href"), a.getAttribute("download")); }
  });
  window.addEventListener("hashchange", () => { if (state.me || location.hash.startsWith("#/invite")) render(); });

  async function boot() {
    try {
      state.setup = await api("GET", "/api/setup");
    } catch (e) {
      fill($app, h("div", { class: "auth" }, h("div", { class: "auth-card" }, h("h1", null, "Can't reach the server"), h("p", { class: "lead" }, e.message))));
      return;
    }
    if (!state.setup.needsSetup && state.token) {
      try { state.me = await api("GET", "/api/me"); }
      catch { state.token = null; sessionSet(TOKEN_KEY, null); localSet(TOKEN_KEY, null); }
    }
    render();
  }
  boot();
})();
