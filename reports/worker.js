// Veil install reports: a Cloudflare Worker.
//
//   POST /v1/report     the anonymous report the installer sends, only after the person said yes
//   GET  /v1/tvs.json   public: TVs Veil is known to install and start on (3 or more different TVs)
//   GET  /v1/tvs.tsv    the same as plain text, for the macOS/Linux installer
//   GET  /              the private dashboard (user admin, password: the DASHBOARD_PASSWORD secret)
//
// Abuse protection: every field must match a fixed list or a strict pattern (there is no free text, so
// nothing can be posted but TV models and short codes), small bodies only, a few reports per minute per
// IP address (counted by Cloudflare in memory, never stored), a ceiling per day, and the same TV on the
// same day counts once. The Worker holds no GitHub token: a GitHub Action reads /v1/tvs.json.

const WORKS_AT = 3;          // different TVs that must have installed and started Veil
const DAILY_CAP = 5000;      // reports accepted per day, all together
const KEEP_DAYS = 400;

const NAME = /^[A-Za-z0-9 ._()+\/-]{1,48}$/;
const TV_ID = /^[a-f0-9]{32}$/;
const ANDROID = /^\d{1,2}(\.\d{1,2}){0,2}$/;
const VEIL = /^(v?\d{1,2}\.\d{1,3}\.\d{1,3}|test)$/;
const ERROR = /^(INSTALL_FAILED_[A-Z_]{1,40}|[a-z][a-z-]{0,23})?$/;
const ONE_OF = {
  os: ["windows", "macos", "linux", "android"],
  kind: ["install", "update"],
  result: ["ok", "failed", "stopped"],
  stage: ["download", "backup", "install", "setup", "done"],
};
const FIELDS = ["v", "tv", "brand", "manufacturer", "model", "device", "android", "sdk", "veil", "os", "kind",
  "result", "stage", "error", "started", "home_direct"];

export default {
  async fetch(req, env) {
    try {
      return await route(req, env);
    } catch (e) {
      console.log("error", e && e.stack || e);
      return text("Something went wrong", 500);
    }
  },
  async scheduled(_event, env) {
    const old = Math.floor(Date.now() / 1000) - KEEP_DAYS * 86400;
    await env.DB.prepare("DELETE FROM reports WHERE ts < ?").bind(old).run();
    await env.DB.prepare("DELETE FROM daily WHERE day < ?").bind(dayOf(Date.now() - 7 * 86400000)).run();
  },
};

async function route(req, env) {
  const url = new URL(req.url);
  const ip = req.headers.get("cf-connecting-ip") || "local";
  const p = url.pathname;
  if (p === "/v1/report") {
    if (req.method !== "POST") return text("Method not allowed", 405, { Allow: "POST" });
    if (!(await env.REPORT_LIMIT.limit({ key: ip })).success) return text("Too many reports, try later", 429);
    return report(req, env);
  }
  if (p === "/v1/tvs.json" || p === "/v1/tvs.tsv") {
    if (req.method !== "GET") return text("Method not allowed", 405, { Allow: "GET" });
    if (!(await env.READ_LIMIT.limit({ key: ip })).success) return text("Too many requests", 429);
    const tvs = await knownTvs(env);
    if (p.endsWith(".tsv")) {
      return text(tvs.map(t => `${t.key}\t${t.name}\t${t.tvs}`).join("\n") + "\n", 200, { "Cache-Control": "public, max-age=3600" });
    }
    return json({ v: 1, updated: dayOf(Date.now()), works_at: WORKS_AT, tvs }, 200, { "Cache-Control": "public, max-age=3600" });
  }
  if (p === "/" || p === "/hide" || p === "/delete") {
    if (!(await env.DASH_LIMIT.limit({ key: ip })).success) return text("Too many requests, wait a minute", 429);
    if (!(await authorized(req, env))) {
      return text("Veil install reports: sign in with the dashboard password.", 401, { "WWW-Authenticate": 'Basic realm="Veil reports", charset="UTF-8"' });
    }
    if (p === "/hide") return hide(req, env);
    if (p === "/delete") return remove(req, env);
    if (req.method !== "GET") return text("Method not allowed", 405);
    return dashboard(env);
  }
  if (p === "/robots.txt") return text("User-agent: *\nDisallow: /\n");
  return text("Not found", 404);
}

// ---- Reports ------------------------------------------------------------------------------------

async function report(req, env) {
  if ((req.headers.get("content-type") || "").split(";")[0].trim() !== "application/json") return text("Send JSON", 415);
  const body = await req.text();
  if (body.length > 1200) return text("Too large", 413);
  let r;
  try { r = JSON.parse(body); } catch { return text("Not JSON", 400); }
  const bad = check(r);
  if (bad) return text(`Rejected: ${bad}`, 400);

  const now = Date.now(), day = dayOf(now);
  const n = await env.DB.prepare("INSERT INTO daily (day, n) VALUES (?, 1) ON CONFLICT (day) DO UPDATE SET n = n + 1 RETURNING n")
    .bind(day).first("n");
  if (n > DAILY_CAP) return text("Busy, try tomorrow", 503);

  const key = `${r.brand}|${r.model}|${r.device}`.toLowerCase();
  await env.DB.prepare(
    `INSERT INTO reports (ts, day, tv, model_key, brand, manufacturer, model, device, android, sdk, veil, os, kind,
       result, stage, error, started, home_direct)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT (tv, day, kind, result, stage) DO UPDATE SET ts = excluded.ts, error = excluded.error,
       started = excluded.started, home_direct = excluded.home_direct, veil = excluded.veil`
  ).bind(Math.floor(now / 1000), day, r.tv, key, r.brand, r.manufacturer, r.model, r.device, r.android, r.sdk,
    r.veil, r.os, r.kind, r.result, r.stage, r.error, r.started ? 1 : 0, r.home_direct ? 1 : 0).run();
  return new Response(null, { status: 204 });
}

// Returns what's wrong with a report, or "" when it's fine. Unknown fields are refused too.
function check(r) {
  if (!r || typeof r !== "object" || Array.isArray(r)) return "not an object";
  for (const k of Object.keys(r)) if (!FIELDS.includes(k)) return `unknown field ${k}`;
  if (r.v !== 1) return "version";
  if (typeof r.tv !== "string" || !TV_ID.test(r.tv)) return "tv";
  for (const k of ["brand", "manufacturer", "model", "device"]) {
    if (typeof r[k] !== "string" || !NAME.test(r[k]) || r[k].trim() !== r[k]) return k;
  }
  if (typeof r.android !== "string" || !ANDROID.test(r.android)) return "android";
  if (!Number.isInteger(r.sdk) || r.sdk < 21 || r.sdk > 60) return "sdk";
  if (typeof r.veil !== "string" || !VEIL.test(r.veil)) return "veil";
  for (const [k, list] of Object.entries(ONE_OF)) if (!list.includes(r[k])) return k;
  if (typeof r.error !== "string" || !ERROR.test(r.error)) return "error";
  if (typeof r.started !== "boolean" || typeof r.home_direct !== "boolean") return "flags";
  if (r.result === "ok" && (r.stage !== "done" || r.error !== "")) return "ok with an error";
  return "";
}

// ---- Public list --------------------------------------------------------------------------------

async function knownTvs(env) {
  const { results } = await env.DB.prepare(
    `SELECT model_key AS key, COUNT(DISTINCT tv) AS tvs,
       (SELECT brand || '|' || manufacturer || '|' || model || '|' || device FROM reports r2
          WHERE r2.model_key = r.model_key ORDER BY ts DESC LIMIT 1) AS latest,
       GROUP_CONCAT(DISTINCT android) AS androids
     FROM reports r
     WHERE result = 'ok' AND started = 1 AND model_key NOT IN (SELECT model_key FROM hidden)
     GROUP BY model_key HAVING COUNT(DISTINCT tv) >= ? ORDER BY tvs DESC, key`
  ).bind(WORKS_AT).all();
  return results.map(row => {
    const [brand, manufacturer, model, device] = row.latest.split("|");
    return { key: row.key, name: prettyName(brand, manufacturer, model, device), tvs: row.tvs,
      android: sortVersions((row.androids || "").split(",")) };
  });
}

// ---- Names --------------------------------------------------------------------------------------
// The same rules are in install.ps1 and install.sh (Pretty-Name / pretty_name): keep them in step.

const CODENAMES = {
  kirkwood: "Google TV Streamer 4K", sabrina: "Chromecast with Google TV (4K)", boreal: "Chromecast with Google TV (HD)",
  mdarcy: "NVIDIA SHIELD TV Pro", sif: "NVIDIA SHIELD TV", darcy: "NVIDIA SHIELD TV", foster: "NVIDIA SHIELD TV",
};
const BRANDS = {
  tcl: "TCL", lg: "LG", lge: "LG", nvidia: "NVIDIA", tpv: "Philips", philips: "Philips", hisense: "Hisense",
  onn: "onn.", walmart: "onn.", xiaomi: "Xiaomi", sony: "Sony", sharp: "Sharp", google: "Google", jvc: "JVC",
  rca: "RCA", jbl: "JBL", mecool: "MECOOL", iffalcon: "iFFALCON", skyworth: "Skyworth", toshiba: "Toshiba",
  panasonic: "Panasonic", thomson: "Thomson", nokia: "Nokia", motorola: "Motorola", homatics: "Homatics",
  ugoos: "Ugoos", formuler: "Formuler", dune: "Dune HD", vu: "Vu", realme: "realme", bouygues: "Bouygues",
};
const GENERIC = ["android", "alps", "generic", "unknown", "rockchip", "amlogic", "mediatek", "mtk", "realtek", "allwinner", "atv", "full"];

function prettyName(brand, manufacturer, model, device) {
  const code = (device || "").toLowerCase();
  if (CODENAMES[code]) return CODENAMES[code];
  let b = [brand, manufacturer].find(x => x && !GENERIC.includes(x.toLowerCase())) || "";
  if (!b) return model;
  b = BRANDS[b.toLowerCase()] || (/^[a-z]+$|^[A-Z]{4,}$/.test(b) ? b[0].toUpperCase() + b.slice(1).toLowerCase() : b);
  if (model.toLowerCase().startsWith(b.toLowerCase().replace(/\.$/, ""))) return model;
  return `${b} ${model}`;
}

function sortVersions(list) {
  return [...new Set(list.filter(Boolean))].sort((a, b) => parseFloat(a) - parseFloat(b));
}

// ---- Dashboard ----------------------------------------------------------------------------------

async function authorized(req, env) {
  const want = env.DASHBOARD_PASSWORD;
  if (!want || want.length < 12) return false;   // no password set (or a weak one): the dashboard stays shut
  const h = req.headers.get("authorization") || "";
  if (!h.startsWith("Basic ")) return false;
  let user, pass;
  try { [user, ...pass] = atob(h.slice(6)).split(":"); pass = pass.join(":"); } catch { return false; }
  // User name and password are compared together, in constant time.
  const enc = new TextEncoder(), wantUser = env.DASHBOARD_USER || "admin";
  const [a, b] = await Promise.all([crypto.subtle.digest("SHA-256", enc.encode(`${user}\n${pass}`)), crypto.subtle.digest("SHA-256", enc.encode(`${wantUser}\n${want}`))]);
  return crypto.subtle.timingSafeEqual(a, b);
}

// Hiding a model from the public list. Only from the dashboard's own page: the custom header can't be sent
// by another website without a CORS preflight, which this Worker never allows.
async function hide(req, env) {
  if (req.method !== "POST" || req.headers.get("x-veil-dashboard") !== "1") return text("Not allowed", 403);
  let b;
  try { b = await req.json(); } catch { return text("Not JSON", 400); }
  if (typeof b.key !== "string" || b.key.length > 160 || typeof b.hidden !== "boolean") return text("Bad request", 400);
  if (b.hidden) await env.DB.prepare("INSERT OR IGNORE INTO hidden (model_key) VALUES (?)").bind(b.key).run();
  else await env.DB.prepare("DELETE FROM hidden WHERE model_key = ?").bind(b.key).run();
  return new Response(null, { status: 204 });
}

// Deleting reports (for example your own tests): one report, or everything from one TV. Same protection as /hide.
async function remove(req, env) {
  if (req.method !== "POST" || req.headers.get("x-veil-dashboard") !== "1") return text("Not allowed", 403);
  let b;
  try { b = await req.json(); } catch { return text("Not JSON", 400); }
  if (Number.isInteger(b.rid) && b.rid > 0) await env.DB.prepare("DELETE FROM reports WHERE rid = ?").bind(b.rid).run();
  else if (typeof b.tv === "string" && TV_ID.test(b.tv)) await env.DB.prepare("DELETE FROM reports WHERE tv = ?").bind(b.tv).run();
  else return text("Bad request", 400);
  return new Response(null, { status: 204 });
}

async function dashboard(env) {
  const now = Date.now();
  const since30 = Math.floor(now / 1000) - 30 * 86400;
  const q = (sql, ...args) => env.DB.prepare(sql).bind(...args).all().then(r => r.results);
  const [totals, models, problems, daily, oses, versions, recent] = await Promise.all([
    q(`SELECT
         (SELECT COUNT(DISTINCT tv) FROM reports WHERE result = 'ok') AS tvs,
         (SELECT COUNT(DISTINCT model_key) FROM reports) AS models,
         (SELECT COUNT(*) FROM reports WHERE ts >= ?) AS reports30,
         (SELECT COUNT(*) FROM reports WHERE ts >= ? AND result = 'ok') AS ok30,
         (SELECT COUNT(*) FROM reports WHERE ts >= ? AND result = 'failed') AS failed30,
         (SELECT COUNT(*) FROM reports WHERE ts >= ? AND result = 'stopped') AS stopped30`, since30, since30, since30, since30),
    q(`SELECT model_key AS key, MAX(ts) AS last,
         COUNT(DISTINCT CASE WHEN result = 'ok' AND started = 1 THEN tv END) AS works,
         COUNT(DISTINCT CASE WHEN result = 'ok' THEN tv END) AS ok,
         COUNT(DISTINCT CASE WHEN result = 'failed' THEN tv END) AS failed,
         COUNT(DISTINCT CASE WHEN result = 'stopped' THEN tv END) AS stopped,
         SUM(CASE WHEN result = 'ok' AND home_direct = 0 THEN 1 ELSE 0 END) AS via_google,
         GROUP_CONCAT(DISTINCT android) AS androids,
         (SELECT brand || '|' || manufacturer || '|' || model || '|' || device FROM reports r2
            WHERE r2.model_key = r.model_key ORDER BY ts DESC LIMIT 1) AS latest,
         (SELECT 1 FROM hidden h WHERE h.model_key = r.model_key) AS hidden
       FROM reports r GROUP BY model_key ORDER BY works DESC, last DESC`),
    q(`SELECT rid, tv, ts, brand, manufacturer, model, device, android, sdk, veil, os, kind, result, stage, error,
         (SELECT COUNT(*) FROM reports r2 WHERE r2.tv = r.tv) AS from_tv
       FROM reports r WHERE result != 'ok' ORDER BY ts DESC LIMIT 60`),
    q(`SELECT day, SUM(result = 'ok') AS ok, SUM(result = 'failed') AS failed, SUM(result = 'stopped') AS stopped
       FROM reports WHERE ts >= ? GROUP BY day`, since30),
    q(`SELECT os AS k, COUNT(*) AS n FROM reports WHERE ts >= ? GROUP BY os ORDER BY n DESC`, since30),
    q(`SELECT veil AS k, COUNT(*) AS n FROM reports WHERE ts >= ? GROUP BY veil ORDER BY n DESC LIMIT 6`, since30),
    q(`SELECT rid, tv, ts, brand, manufacturer, model, device, android, sdk, veil, os, kind, result, stage, error, started, home_direct,
         (SELECT COUNT(*) FROM reports r2 WHERE r2.tv = r.tv) AS from_tv
       FROM reports r ORDER BY ts DESC LIMIT 60`),
  ]);
  const t = totals[0];
  const rate = t.ok30 + t.failed30 ? Math.round(100 * t.ok30 / (t.ok30 + t.failed30)) : null;
  const name = row => prettyName(row.brand, row.manufacturer, row.model, row.device);

  const days = [];
  for (let i = 29; i >= 0; i--) {
    const d = dayOf(now - i * 86400000);
    const row = daily.find(r => r.day === d) || { ok: 0, failed: 0, stopped: 0 };
    days.push({ d, ok: row.ok, failed: row.failed, stopped: row.stopped });
  }

  const modelRows = models.map(m => {
    const [brand, manufacturer, model, device] = m.latest.split("|");
    const works = m.works >= WORKS_AT;
    const status = m.hidden ? `<span class="pill off">Hidden</span>`
      : works ? `<span class="pill ok">Works · shown to installers</span>`
      : m.works > 0 ? `<span class="pill soft">${m.works} of ${WORKS_AT}</span>`
      : m.ok ? `<span class="pill bad">Installed, Veil didn't start</span>` : m.failed ? `<span class="pill bad">Only problems</span>` : `<span class="pill soft">No installs yet</span>`;
    return `<tr data-q="${esc((name({ brand, manufacturer, model, device }) + " " + m.key).toLowerCase())}">
      <td><b>${esc(name({ brand, manufacturer, model, device }))}</b><small>${esc(brand)} · ${esc(model)} · ${esc(device)}</small></td>
      <td class="num">${m.ok}</td><td class="num ${m.failed ? "bad" : "dim"}">${m.failed}</td><td class="num dim">${m.stopped}</td>
      <td>${esc(sortVersions((m.androids || "").split(",")).join(", "))}</td>
      <td class="num ${m.via_google ? "" : "dim"}">${m.via_google}</td>
      <td>${status}</td><td class="dim">${ago(m.last, now)}</td>
      <td><button data-key="${esc(m.key)}" data-hidden="${m.hidden ? 1 : 0}">${m.hidden ? "Show" : "Hide"}</button></td>
    </tr>`;
  }).join("");

  // "When" shows the exact UTC time on hover; the TV cell names the TV's random number (to spot your own tests).
  const when = p => `<td class="dim" title="${esc(new Date(p.ts * 1000).toUTCString())}">${ago(p.ts, now)}</td>`;
  const tvCell = p => `<td><b>${esc(name(p))}</b><small>${esc(p.brand)} · ${esc(p.model)} · ${esc(p.device)}</small>
      <small>Android ${esc(p.android)} (SDK ${p.sdk}) · Veil ${esc(p.veil)} · TV <code>${esc(p.tv.slice(0, 6))}</code></small></td>`;
  const fromCell = p => `<td><span class="pill src">${esc(sourceName(p.os))}</span></td>`;
  const delCell = p => `<td class="acts"><button class="del" data-rid="${p.rid}">Delete</button>${p.from_tv > 1
      ? `<button class="del" data-tv="${esc(p.tv)}" data-n="${p.from_tv}" title="Every report from TV ${esc(p.tv.slice(0, 6))}">All ${p.from_tv} from this TV</button>` : ""}</td>`;

  const problemRows = problems.map(p => `<tr>
      ${when(p)}${tvCell(p)}${fromCell(p)}
      <td><span class="pill ${p.result === "failed" ? "bad" : "soft"}">${p.result === "failed" ? "Failed" : "Stopped"}</span><small>${p.kind === "update" ? "Updating" : "New install"}</small></td>
      <td>${esc(stageName(p.stage))}<small><code>${esc(p.error || "-")}</code> ${esc(errorName(p.error))}</small></td>
      ${delCell(p)}
    </tr>`).join("");

  const recentRows = recent.map(p => `<tr>
      ${when(p)}${tvCell(p)}${fromCell(p)}
      <td><span class="pill ${p.result === "ok" ? "ok" : p.result === "failed" ? "bad" : "soft"}">${p.result === "ok" ? "Worked" : p.result === "failed" ? "Failed" : "Stopped"}</span><small>${p.kind === "update" ? "Updating" : "New install"}</small></td>
      <td class="dim">${p.result === "ok" ? (p.started ? "Veil started" : "Veil didn't answer") + (p.home_direct ? "" : " · Home via Google") : esc(stageName(p.stage)) + (p.error ? ` · <code>${esc(p.error)}</code> ${esc(errorName(p.error))}` : "")}</td>
      ${delCell(p)}
    </tr>`).join("");

  const body = `
  <header><div class="brand"><span class="logo">${LOCK}</span><span>veil<span class="acc">.</span></span> <span class="dim">install reports</span></div>
    <div class="dim">Updated ${new Date(now).toUTCString().replace(" GMT", " UTC")}</div></header>
  <section class="tiles">
    ${tile("TVs with Veil", t.tvs, "installed and set up, all time")}
    ${tile("TV models", t.models, `${models.filter(m => m.works >= WORKS_AT && !m.hidden).length} confirmed working`)}
    ${tile("Reports", t.reports30, "last 30 days")}
    ${tile("Success rate", rate === null ? "–" : rate + "%", `${t.failed30} failed · ${t.stopped30} stopped, 30 days`, rate !== null && rate < 80)}
  </section>
  <section class="card"><h2>Last 30 days</h2>${chart(days)}
    <div class="legend"><span><i class="ok"></i>Worked</span><span><i class="bad"></i>Failed</span><span><i class="soft"></i>Stopped by the person</span></div></section>
  <section class="split">
    <div class="card"><h2>Installed from</h2>${bars(oses.map(o => ({ k: sourceName(o.k), n: o.n })))}</div>
    <div class="card"><h2>Veil versions</h2>${bars(versions)}</div>
  </section>
  <section class="card"><div class="head"><h2>TV models</h2><input id="find" placeholder="Filter models" autocomplete="off"></div>
    <p class="dim note">A model is shown to installers as "works on your TV" once ${WORKS_AT} different TVs installed and started Veil. Hide a model if its reports look fake.</p>
    <div class="scroll"><table id="models"><thead><tr><th>Model</th><th class="num">Worked</th><th class="num">Failed</th><th class="num">Stopped</th><th>Android</th><th class="num" title="Installs where Google's launcher opens first">Home via Google</th><th>Status</th><th>Last report</th><th></th></tr></thead>
    <tbody>${modelRows || `<tr><td colspan="9" class="empty">No reports yet</td></tr>`}</tbody></table></div></section>
  <section class="card"><h2>Problems</h2>
    <div class="scroll"><table><thead><tr><th>When</th><th>TV</th><th>Installed from</th><th>Result</th><th>Stopped at · code</th><th></th></tr></thead>
    <tbody>${problemRows || `<tr><td colspan="6" class="empty">No problems reported. Nice.</td></tr>`}</tbody></table></div></section>
  <section class="card"><h2>Latest reports</h2>
    <div class="scroll"><table><thead><tr><th>When</th><th>TV</th><th>Installed from</th><th>Result</th><th>Details</th><th></th></tr></thead>
    <tbody>${recentRows || `<tr><td colspan="6" class="empty">No reports yet</td></tr>`}</tbody></table></div></section>
  <footer class="dim">Reports are anonymous: TV brand, model and codename, Android and Veil version, which installer (Windows, macOS, Linux or the Android phone app), the result, and a random per-TV number. No IP addresses are stored. Kept ${KEEP_DAYS} days.</footer>`;

  return new Response(page(body), {
    headers: {
      "Content-Type": "text/html; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Robots-Tag": "noindex, nofollow",
      "X-Frame-Options": "DENY",
      "Referrer-Policy": "no-referrer",
      "Content-Security-Policy": "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; img-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
    },
  });
}

function tile(label, value, sub, warn) {
  return `<div class="tile"><div class="label">${esc(label)}</div><div class="value${warn ? " bad" : ""}">${esc(String(value))}</div><div class="sub">${esc(sub)}</div></div>`;
}

function chart(days) {
  const max = Math.max(4, ...days.map(d => d.ok + d.failed + d.stopped));
  const w = 900, h = 180, left = 34, bw = (w - left) / days.length, top = 10;
  let out = "";
  for (let g = 0; g <= 2; g++) {
    const y = top + (h - top) * g / 2;
    out += `<line x1="${left}" x2="${w}" y1="${y}" y2="${y}" class="grid"/><text x="${left - 8}" y="${y + 4}" class="axis" text-anchor="end">${Math.round(max * (2 - g) / 2)}</text>`;
  }
  days.forEach((d, i) => {
    let y = h;
    const x = left + i * bw + bw * 0.18, bwid = bw * 0.64;
    for (const [k, cls] of [["ok", "ok"], ["failed", "bad"], ["stopped", "soft"]]) {
      if (!d[k]) continue;
      const bh = (h - top) * d[k] / max;
      y -= bh;
      out += `<rect x="${x.toFixed(1)}" y="${y.toFixed(1)}" width="${bwid.toFixed(1)}" height="${Math.max(bh - 1, 1).toFixed(1)}" rx="3" class="${cls}"><title>${d.d}: ${d[k]} ${k}</title></rect>`;
    }
    if (i % 5 === 4 || i === 29) out += `<text x="${(left + i * bw + bw / 2).toFixed(1)}" y="${h + 18}" class="axis" text-anchor="middle">${d.d.slice(5)}</text>`;
  });
  return `<svg viewBox="0 0 ${w} ${h + 24}" role="img" aria-label="Reports per day">${out}</svg>`;
}

function bars(list) {
  if (!list.length) return `<p class="empty">Nothing yet</p>`;
  const max = Math.max(...list.map(x => x.n));
  return `<div class="bars">${list.map(x => `<div class="bar"><span>${esc(x.k)}</span><div><i style="width:${(100 * x.n / max).toFixed(1)}%"></i></div><b>${x.n}</b></div>`).join("")}</div>`;
}

const LOCK = `<svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round"><rect x="5" y="11" width="14" height="10" rx="2.5"/><path d="M8 11V8a4 4 0 0 1 8 0v3"/></svg>`;

function page(body) {
  return `<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Veil · install reports</title><meta name="robots" content="noindex">
<style>
:root { --bg:#0E1116; --raise:#161B23; --raise2:#1D2430; --line:rgba(255,255,255,.08); --text:#EEF1F6; --muted:#8B94A5; --acc:#D9FF6B; --ok:#7FE3A1; --bad:#FF7A7A; --soft:#5B6475; }
* { box-sizing: border-box; }
body { margin: 0; background: radial-gradient(1200px 500px at 20% -10%, rgba(217,255,107,.07), transparent), var(--bg); color: var(--text);
  font: 15px/1.5 Inter, ui-sans-serif, system-ui, -apple-system, "Segoe UI", Roboto, sans-serif; padding: 28px clamp(16px, 4vw, 48px) 48px; }
header { display: flex; justify-content: space-between; align-items: center; gap: 16px; flex-wrap: wrap; margin-bottom: 26px; }
.brand { display: flex; align-items: center; gap: 10px; font-weight: 800; font-size: 1.35rem; letter-spacing: -.02em; }
.logo { display: grid; place-items: center; width: 34px; height: 34px; border-radius: 50%; background: var(--raise2); color: var(--acc); }
.acc { color: var(--acc); } .dim { color: var(--muted); font-weight: 500; } .brand .dim { font-size: 1rem; }
.tiles { display: grid; grid-template-columns: repeat(auto-fit, minmax(200px, 1fr)); gap: 14px; margin-bottom: 14px; }
.tile, .card { background: linear-gradient(180deg, var(--raise), rgba(22,27,35,.7)); border: 1px solid var(--line); border-radius: 18px; }
.tile { padding: 18px 20px; }
.label { color: var(--muted); font-size: .8rem; font-weight: 600; text-transform: uppercase; letter-spacing: .08em; }
.value { font-size: 2.3rem; font-weight: 800; letter-spacing: -.03em; margin: 2px 0; }
.value.bad { color: var(--bad); } .sub { color: var(--muted); font-size: .85rem; }
.card { padding: 20px 22px; margin-bottom: 14px; }
.split { display: grid; grid-template-columns: repeat(auto-fit, minmax(300px, 1fr)); gap: 14px; }
.split .card { margin-bottom: 14px; }
h2 { margin: 0 0 14px; font-size: 1.05rem; letter-spacing: -.01em; }
.head { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; }
.head h2 { margin: 0; } .note { margin: 8px 0 14px; font-size: .85rem; }
input { background: var(--raise2); border: 1px solid var(--line); color: var(--text); border-radius: 999px; padding: 8px 14px; font: inherit; font-size: .9rem; min-width: 220px; outline: none; }
input:focus { border-color: rgba(217,255,107,.5); }
svg { width: 100%; height: auto; display: block; }
svg .grid { stroke: var(--line); } svg .axis { fill: var(--muted); font-size: 11px; }
svg .ok { fill: var(--ok); } svg .bad { fill: var(--bad); } svg .soft { fill: var(--soft); }
.legend { display: flex; gap: 18px; margin-top: 10px; color: var(--muted); font-size: .85rem; flex-wrap: wrap; }
.legend i { display: inline-block; width: 10px; height: 10px; border-radius: 3px; margin-right: 7px; vertical-align: -1px; }
.legend .ok { background: var(--ok); } .legend .bad { background: var(--bad); } .legend .soft { background: var(--soft); }
.bars { display: grid; gap: 10px; }
.bar { display: grid; grid-template-columns: 110px 1fr 44px; align-items: center; gap: 12px; font-size: .9rem; }
.bar div { height: 10px; background: var(--raise2); border-radius: 999px; overflow: hidden; }
.bar i { display: block; height: 100%; background: linear-gradient(90deg, #9BE15D, var(--acc)); border-radius: 999px; }
.bar b { text-align: right; font-variant-numeric: tabular-nums; }
.scroll { overflow-x: auto; }
table { width: 100%; border-collapse: collapse; font-size: .9rem; }
th { text-align: left; color: var(--muted); font-weight: 600; font-size: .75rem; text-transform: uppercase; letter-spacing: .07em; padding: 0 12px 10px; white-space: nowrap; }
td { padding: 11px 12px; border-top: 1px solid var(--line); vertical-align: middle; white-space: nowrap; }
td small { display: block; color: var(--muted); font-size: .78rem; }
.num { text-align: right; font-variant-numeric: tabular-nums; } td.bad { color: var(--bad); font-weight: 700; }
.pill { display: inline-block; padding: 3px 10px; border-radius: 999px; font-size: .78rem; font-weight: 700; }
.pill.ok { background: rgba(127,227,161,.14); color: var(--ok); } .pill.bad { background: rgba(255,122,122,.14); color: var(--bad); }
.pill.soft { background: var(--raise2); color: var(--muted); } .pill.off { background: rgba(255,255,255,.04); color: var(--soft); text-decoration: line-through; }
code { font: .82rem ui-monospace, "Cascadia Code", Menlo, monospace; color: #C9D1DD; }
button { background: var(--raise2); color: var(--text); border: 1px solid var(--line); border-radius: 999px; padding: 5px 14px; font: inherit; font-size: .82rem; font-weight: 600; cursor: pointer; }
button:hover { border-color: rgba(217,255,107,.5); color: var(--acc); }
button.del { padding: 4px 11px; font-size: .76rem; margin: 2px 4px 2px 0; white-space: nowrap; }
button.del:hover { border-color: rgba(255,122,122,.6); color: #ff9a9a; }
td.acts { text-align: right; }
.pill.src { background: rgba(94,230,200,.10); color: #8ff0db; }
.empty { color: var(--muted); text-align: center; padding: 26px; }
footer { margin-top: 22px; font-size: .82rem; max-width: 760px; }
</style></head><body>${body}
<script>
document.getElementById('find').addEventListener('input', function () {
  var q = this.value.trim().toLowerCase();
  document.querySelectorAll('#models tbody tr[data-q]').forEach(function (tr) { tr.style.display = !q || tr.dataset.q.indexOf(q) >= 0 ? '' : 'none'; });
});
document.querySelectorAll('button[data-key]').forEach(function (b) {
  b.addEventListener('click', function () {
    b.disabled = true;
    fetch('/hide', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Veil-Dashboard': '1' },
      body: JSON.stringify({ key: b.dataset.key, hidden: b.dataset.hidden !== '1' }) })
      .then(function (r) { if (r.ok) location.reload(); else { b.disabled = false; alert('Could not change it (' + r.status + ')'); } });
  });
});
document.querySelectorAll('button.del').forEach(function (b) {
  b.addEventListener('click', function () {
    var all = !!b.dataset.tv;
    if (!confirm(all ? 'Delete all ' + b.dataset.n + ' reports from this TV? This cannot be undone.' : 'Delete this report? This cannot be undone.')) return;
    b.disabled = true;
    fetch('/delete', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Veil-Dashboard': '1' },
      body: JSON.stringify(all ? { tv: b.dataset.tv } : { rid: Number(b.dataset.rid) }) })
      .then(function (r) { if (r.ok) location.reload(); else { b.disabled = false; alert('Could not delete it (' + r.status + ')'); } });
  });
});
</script></body></html>`;
}

// ---- Helpers ------------------------------------------------------------------------------------

function osName(k) { return { windows: "Windows", macos: "macOS", linux: "Linux", android: "Android phone" }[k] || k; }
function sourceName(k) { return { windows: "Windows PC", macos: "Mac", linux: "Linux PC", android: "Android phone app" }[k] || k; }
function errorName(k) {
  if (!k) return "";
  const known = {
    "said-no": "said no at a question", checksum: "download was damaged", "no-release": "no Veil release found",
    "install-failed": "Android refused the install", failed: "installer stopped with an error", unexpected: "installer crashed",
    INSTALL_FAILED_INSUFFICIENT_STORAGE: "TV is out of storage", INSTALL_FAILED_UPDATE_INCOMPATIBLE: "a differently signed Veil is installed",
    INSTALL_FAILED_VERSION_DOWNGRADE: "TV has a newer Veil", INSTALL_FAILED_OLDER_SDK: "TV's Android is too old",
    INSTALL_FAILED_USER_RESTRICTED: "TV blocks installs over USB/ADB", INSTALL_FAILED_VERIFICATION_FAILURE: "TV's app verification refused it",
    INSTALL_FAILED_ABORTED: "install was cancelled on the TV",
  };
  return known[k] ? `(${known[k]})` : "";
}
function stageName(k) {
  return { download: "Downloading Veil", backup: "Saving TV settings", install: "Installing", setup: "Setting up", done: "Finished" }[k] || k;
}
function ago(ts, now) {
  const s = Math.max(0, Math.floor(now / 1000) - ts);
  if (s < 90) return "just now";
  if (s < 5400) return `${Math.round(s / 60)} min ago`;
  if (s < 129600) return `${Math.round(s / 3600)} h ago`;
  return `${Math.round(s / 86400)} days ago`;
}
function dayOf(ms) { return new Date(ms).toISOString().slice(0, 10); }
function esc(s) {
  return String(s).replace(/[&<>"']/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);
}
function text(s, status = 200, headers = {}) {
  return new Response(s, { status, headers: { "Content-Type": "text/plain; charset=utf-8", "X-Robots-Tag": "noindex", ...headers } });
}
function json(o, status = 200, headers = {}) {
  return new Response(JSON.stringify(o), { status, headers: { "Content-Type": "application/json", ...headers } });
}
