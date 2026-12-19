"use strict";

// AppMask: the hidden-app policy. The page edits a root-only file, then runs the
// mirror script so system_server can read it without root. Everything here goes
// through exec(), the same root shell the rest of the page uses.
const AM_POLICY = "/data/adb/nomount/appmask/policy";
const AM_MODULE = "/data/adb/modules/meta-nomount";
const AM_DEX = AM_MODULE + "/classes.dex";
const AM_SYNC = AM_MODULE + "/appmask-sync.sh";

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
  const m = await exec("test -s " + shq(AM_DEX) + " && echo ok");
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
  box.innerHTML = items.map(function (name) {
    return '<div class="blk"><span class="dot"></span><span class="bmid">' +
      '<span class="btop"><span class="bn">' + esc(name) + '</span></span></span>' +
      '<button class="bx" title="Remove" aria-label="Remove" data-act="amDel" data-am="' +
      esc(kind + "|" + name) + '">\u2715</button></div>';
  }).join("");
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
  const r = await exec("mkdir -p /data/adb/nomount/appmask && " +
    "printf '%s' " + shq(b64) + " | base64 -d > " + shq(AM_POLICY) + " && " +
    "chmod 600 " + shq(AM_POLICY) + " && " +
    "sh " + shq(AM_SYNC));
  done();
  if (r.errno !== 0) { toast(failText(r, "the policy could not be applied"), "bad"); return; }
  await amLoad(true);
  toast(AM.hide.length + " app(s) hidden. A detector that is already running keeps what it saw until it restarts.", "ok");
}

let AM_KIND = "hide";

function amKindSeg() {
  const seg = $("amKindSeg");
  if (!seg) return;
  seg.querySelectorAll(".seg-b").forEach(function (b) {
    const on = b.getAttribute("data-v") === AM_KIND;
    b.classList.toggle("on", on);
    b.setAttribute("aria-checked", on ? "true" : "false");
  });
}

function amKind(v) {
  if (v !== "hide" && v !== "scope" && v !== "exclude") return;
  AM_KIND = v;
  amKindSeg();
  amFilter();
}

// Every installed app, not just the hidden ones: the point of the picker is to
// find an app that is not on any list yet. System apps are included and marked,
// because hiding a preinstalled app is a real case.
function amPanelRows() {
  const q = (($("amfilter") || {}).value || "").trim().toLowerCase();
  const rows = (AM_PKGS || []).filter(function (p) {
    return !q || p.name.toLowerCase().indexOf(q) >= 0;
  });
  const box = $("ampanel");
  if (!box) return;
  if (!AM_PKGS) {
    box.innerHTML = '<div class="blk-none">Reading the package list...</div>';
    return;
  }
  if (!rows.length) {
    box.innerHTML = '<div class="blk-none">No installed app matches that.</div>';
    return;
  }
  const already = AM[AM_KIND] || [];
  box.innerHTML = rows.slice(0, 400).map(function (p) {
    const on = already.indexOf(p.name) >= 0;
    return '<div class="blk' + (on ? " live" : "") + '">' +
      '<span class="dot"></span>' +
      '<span class="bmid"><span class="btop"><span class="bn">' + esc(p.name) + '</span>' +
      (p.system ? '<span class="bs">system</span>' : "") +
      (on ? '<span class="bs">on this list</span>' : "") +
      '</span></span>' +
      '<button class="act u-btn-tight" data-act="amUse" data-am="' + esc(p.name) + '">' +
      (on ? "Remove" : "Add") + '</button></div>';
  }).join("");
}

function amFilter() { amPanelRows(); }

async function amPick() {
  const box = $("amfilter") && $("ampanel") ? $("ampicker") : null;
  if (!box) return;
  const closed = !box.classList.contains("u-hide");
  if (closed) {
    box.classList.add("u-hide");
    return;
  }
  box.classList.remove("u-hide");
  amKindSeg();
  if (!AM_PKGS) {
    amPanelRows();
    // -U keeps every uid with its package, so a shared uid shows both names; the
    // leading system check marks the preinstalled ones without a second call.
    const r = await exec("pm list packages -U 2>/dev/null | sort");
    const sys = await exec("pm list packages -s 2>/dev/null | sed 's/^package://'");
    const sysSet = new Set((sys.stdout || "").split("\n").map(function (x) { return x.trim(); }));
    AM_PKGS = (r.stdout || "").split("\n").map(function (l) {
      const m = l.match(/^package:(\S+)/);
      return m ? { name: m[1], system: sysSet.has(m[1]) } : null;
    }).filter(Boolean);
  }
  amPanelRows();
}

function amUse(name) {
  if (!name) return;
  const list = AM[AM_KIND] || [];
  const at = list.indexOf(name);
  if (at >= 0) list.splice(at, 1);
  else list.push(name);
  AM[AM_KIND] = list;
  amRender();
  amPanelRows();
}

async function refreshAppMask() {
  if (!AM.loaded) { await amLoad(true); return; }
  amRender();
}
