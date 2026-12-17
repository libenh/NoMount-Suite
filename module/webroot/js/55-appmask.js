"use strict";

// AppMask: the hidden-app policy. The page edits a root-only file, then runs the
// mirror script so system_server can read it without root. Everything here goes
// through exec(), the same root shell the rest of the page uses.
const AM_POLICY = "/data/adb/nomount/appmask/policy";
const AM_MODULE = "/data/adb/modules/meta-nomount";

let AM = { hide: [], scope: [], exclude: [], present: true, loaded: false };
let AM_PKGS = null;

function amParse(text) {
  const out = { hide: [], scope: [], exclude: [] };
  String(text || "").split("\n").forEach(function (raw) {
    const line = raw.split("#")[0].trim();
    if (!line) return;
    const sp = line.indexOf(" ");
    if (sp < 0) return;
    const d = line.slice(0, sp);
    const v = line.slice(sp + 1).trim();
    if (!v) return;
    if (d === "hide" && out.hide.indexOf(v) < 0) out.hide.push(v);
    else if (d === "scope" && out.scope.indexOf(v) < 0) out.scope.push(v);
    else if (d === "exclude" && out.exclude.indexOf(v) < 0) out.exclude.push(v);
  });
  return out;
}

function amText() {
  const lines = [];
  AM.hide.forEach(function (p) { lines.push("hide " + p); });
  AM.scope.forEach(function (p) { lines.push("scope " + p); });
  AM.exclude.forEach(function (p) { lines.push("exclude " + p); });
  return lines.length ? lines.join("\n") + "\n" : "";
}

async function amLoad(force) {
  if (AM.loaded && !force) { amRender(); return; }
  const r = await exec("cat " + shq(AM_POLICY) + " 2>/dev/null");
  const m = await exec("test -s " + shq(AM_MODULE + "/classes.dex") + " && echo ok");
  const parsed = amParse(r.stdout);
  AM = {
    hide: parsed.hide,
    scope: parsed.scope,
    exclude: parsed.exclude,
    present: (m.stdout || "").trim() === "ok",
    loaded: true,
  };
  amRender();
}

function amPaintRows(box, kind, items) {
  if (!box) return;
  box.textContent = "";
  if (!items.length) {
    const d = document.createElement("div");
    d.className = "blk-none";
    d.textContent = kind === "hide" ? "No app is hidden."
      : kind === "scope" ? "Scope: every app."
      : "No exclusions.";
    box.append(d);
    return;
  }
  items.forEach(function (name) {
    const row = document.createElement("div");
    row.className = "blk";
    const dot = document.createElement("span");
    dot.className = "dot";
    const mid = document.createElement("span");
    mid.className = "bmid";
    const top = document.createElement("span");
    top.className = "btop";
    const nm = document.createElement("span");
    nm.className = "bn";
    nm.textContent = name;
    top.append(nm);
    mid.append(top);
    const x = document.createElement("button");
    x.className = "bx";
    x.setAttribute("data-act", "amDel");
    x.setAttribute("data-am", kind + "|" + name);
    x.setAttribute("aria-label", "Remove");
    x.title = "Remove";
    x.textContent = "\u2715";
    row.append(dot, mid, x);
    box.append(row);
  });
}

function amSegPaint() {
  const seg = $("amSeg");
  const mode = AM.scope.length ? "scope" : "all";
  if (seg) {
    seg.querySelectorAll(".seg-b").forEach(function (b) {
      const on = b.getAttribute("data-v") === mode;
      b.classList.toggle("on", on);
      b.setAttribute("aria-checked", on ? "true" : "false");
    });
  }
  const st = $("ammode");
  if (st) {
    st.textContent = mode === "scope"
      ? "Filtering only the " + AM.scope.length + " app(s) listed below."
      : "Filtering every app on this device.";
  }
}

function amRender() {
  const chip = $("amchip");
  if (!chip) return;
  chip.textContent = AM.present ? (AM.hide.length ? String(AM.hide.length) : "off") : "?";
  const note = $("amnote");
  if (note) {
    note.textContent = !AM.present
      ? "This build carries no AppMask payload, so hiding cannot run. Re-flash a build that includes it."
      : AM.hide.length
        ? "Hiding " + AM.hide.length + " app" + (AM.hide.length === 1 ? "" : "s") +
          ". Changes take effect after Save and apply."
        : "Nothing is hidden yet. Add a package name below.";
  }
  amPaintRows($("amhidelist"), "hide", AM.hide);
  amPaintRows($("amscopelist"), "scope", AM.scope);
  amPaintRows($("amexcludelist"), "exclude", AM.exclude);
  amSegPaint();
}

async function amAdd(kind, btn) {
  const input = $(kind === "hide" ? "amhide" : kind === "scope" ? "amscope" : "amexclude");
  if (!input) return;
  const v = input.value.trim();
  if (!v) { toast("Enter a package name first.", "bad"); return; }
  if (!/^[A-Za-z0-9._*]+$/.test(v)) {
    toast("Letters, digits, dots and underscores; * matches a prefix.", "bad");
    return;
  }
  if (AM[kind].indexOf(v) >= 0) { input.value = ""; return; }
  AM[kind].push(v);
  AM.loaded = true;
  input.value = "";
  amRender();
}

function amDel(target) {
  const sep = String(target || "").indexOf("|");
  if (sep < 0) return;
  const kind = target.slice(0, sep);
  const name = target.slice(sep + 1);
  if (!AM[kind]) return;
  AM[kind] = AM[kind].filter(function (x) { return x !== name; });
  amRender();
}

function amMode(v) {
  if (v === "all") {
    AM.scope = [];
    amRender();
    return;
  }
  if (!AM.scope.length) {
    toast("Add at least one app below; the scope is the list itself.", "bad");
    return;
  }
  amRender();
}

async function amSave(btn) {
  if (!AM.present) { toast("This build has no AppMask payload.", "bad"); return; }
  if (!AM.hide.length) { toast("Add at least one app to hide.", "bad"); return; }
  const done = busy(btn, "Applying...");
  let b64;
  try {
    b64 = btoa(unescape(encodeURIComponent(amText())));
  } catch (e) {
    done();
    toast("Could not encode the policy.", "bad");
    return;
  }
  const cmd = "mkdir -p /data/adb/nomount/appmask && " +
    "printf '%s' " + shq(b64) + " | base64 -d > " + shq(AM_POLICY) + " && " +
    "chmod 600 " + shq(AM_POLICY) + " && " +
    "sh " + shq(AM_MODULE + "/appmask-sync.sh");
  const r = await exec(cmd);
  done();
  if (r.errno !== 0) { toast(failText(r, "the policy could not be applied"), "bad"); return; }
  await amLoad(true);
  toast(AM.hide.length + " app(s) hidden. A detector that is already running keeps what it saw until it restarts.", "ok");
}

function amFillPkgs() {
  const dl = $("ampkgs");
  if (!dl || !AM_PKGS) return;
  dl.textContent = "";
  AM_PKGS.forEach(function (p) {
    const o = document.createElement("option");
    o.value = p;
    dl.append(o);
  });
}

async function amPick() {
  if (!AM_PKGS) {
    const r = await exec("pm list packages -3 2>/dev/null | sed 's/^package://' | sort");
    AM_PKGS = (r.stdout || "").split("\n").map(function (s) { return s.trim(); }).filter(Boolean);
  }
  amFillPkgs();
  if (!AM_PKGS.length) { toast("No third-party app could be listed.", "bad"); return; }
  toast(AM_PKGS.length + " installed apps. Type in a field to filter them.", "ok");
  const f = $("amhide");
  if (f && !f.value) f.focus();
}

async function refreshAppMask() {
  if (!AM.loaded) { await amLoad(true); return; }
  amRender();
}
