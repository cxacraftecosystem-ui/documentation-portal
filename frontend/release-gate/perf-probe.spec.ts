import { test, expect, type Page } from "@playwright/test";
import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";

const API = (process.env.GATE_API ?? "").replace(/\/$/, "");
const WEB = (process.env.GATE_WEB ?? "").replace(/\/$/, "");
const OUT = process.env.GATE_OUT ?? "../perf-out";
const PORTAL = process.env.GATE_PORTAL ?? "portal";
const RUNS = Number(process.env.PERF_RUNS ?? "3");
const LISTS = (process.env.PERF_ROUTES ?? "").split(/\s+/).filter(Boolean);
const DETAILS = (process.env.PERF_DETAILS ?? "").split(/\s+/).filter(Boolean);
const DERIVED = (process.env.PERF_DERIVED ?? "").split(/\s+/).filter(Boolean);
const SAFE = new Set(["GET", "HEAD", "OPTIONS"]);

test.setTimeout(80 * 60_000);

let token = "";
async function signIn(page: Page) {
  const res = await page.request.post(`${API}/api/auth/login`, {
    data: { email: process.env.GATE_EMAIL ?? "", password: process.env.GATE_PASSWORD ?? "" }
  });
  expect(res.status(), "sign-in answered").toBe(200);
  const body = await res.json();
  token = (body.accessToken ?? body.access_token ?? "") as string;
  expect(token).not.toBe("");
  const common = { url: new URL(WEB).origin, secure: true, sameSite: "Lax" as const };
  await page.context().clearCookies();
  await page.context().addCookies([
    { name: "__Host-session", value: token, httpOnly: true, ...common },
    { name: "__Host-session-marker", value: `perf-${Date.now().toString(36)}`, httpOnly: false, ...common }
  ]);
}

function norm(path: string): string {
  return path
    .split("?")[0]
    .split("/")
    .map((s) => (/^\d+$/.test(s) || (s.length >= 12 && /\d/.test(s)) || s.includes("@") ? ":id" : s))
    .join("/");
}

const INIT = () => {
  const w = window as unknown as { __perf: { lcp: number; cls: number; lt: number[][] } };
  w.__perf = { lcp: 0, cls: 0, lt: [] };
  try {
    new PerformanceObserver((l) => {
      for (const e of l.getEntries() as PerformanceEntry[] & { renderTime?: number; loadTime?: number }[])
        w.__perf.lcp = (e as { renderTime?: number }).renderTime || (e as { loadTime?: number }).loadTime || e.startTime;
    }).observe({ type: "largest-contentful-paint", buffered: true });
    new PerformanceObserver((l) => {
      for (const e of l.getEntries() as unknown as { value: number; hadRecentInput: boolean }[])
        if (!e.hadRecentInput) w.__perf.cls += e.value;
    }).observe({ type: "layout-shift", buffered: true });
    new PerformanceObserver((l) => {
      for (const e of l.getEntries()) w.__perf.lt.push([e.startTime, e.duration]);
    }).observe({ type: "longtask", buffered: true });
  } catch {}
};

type Sample = Record<string, unknown>;

async function measure(page: Page, route: string, profile: string, run: number): Promise<Sample> {
  const started = Date.now();
  let error = "";
  try {
    await page.goto(WEB + route, { waitUntil: "load", timeout: 120_000 });
  } catch (e) {
    error = String(e).slice(0, 160);
  }
  try {
    await page.waitForLoadState("networkidle", { timeout: profile === "mobile" ? 60_000 : 30_000 });
  } catch {
    error = error || "networkidle-timeout";
  }
  await page.waitForTimeout(800);
  const wall = Date.now() - started;
  const m = await page.evaluate(() => {
    const nav = performance.getEntriesByType("navigation")[0] as PerformanceNavigationTiming;
    const paints = Object.fromEntries(performance.getEntriesByType("paint").map((p) => [p.name, p.startTime]));
    const res = (performance.getEntriesByType("resource") as PerformanceResourceTiming[]).map((r) => ({
      n: r.name,
      t: r.initiatorType,
      s: Math.round(r.startTime),
      rs: Math.round(r.responseStart),
      e: Math.round(r.responseEnd),
      tx: r.transferSize,
      enc: r.encodedBodySize,
      dec: r.decodedBodySize
    }));
    const w = window as unknown as { __perf: { lcp: number; cls: number; lt: number[][] } };
    return {
      path: location.pathname,
      nav: nav
        ? {
            ttfb: Math.round(nav.responseStart),
            dcl: Math.round(nav.domContentLoadedEventEnd),
            load: Math.round(nav.loadEventEnd),
            tx: nav.transferSize,
            dec: nav.decodedBodySize
          }
        : null,
      paints,
      perf: w.__perf ?? null,
      res
    };
  });
  const fcp = (m.paints["first-contentful-paint"] as number) ?? 0;
  const lt = (m.perf?.lt ?? []) as number[][];
  const tbt = lt.filter(([s]) => s >= fcp).reduce((a, [, d]) => a + Math.max(0, d - 50), 0);
  const origin = new URL(WEB).origin;
  const api = m.res.filter((r) => r.n.startsWith(origin + "/api/") || r.n.startsWith(API + "/api/"));
  const js = m.res.filter((r) => /\.m?js(\?|$)/.test(new URL(r.n).pathname) || r.t === "script");
  const css = m.res.filter((r) => /\.css(\?|$)/.test(new URL(r.n).pathname));
  const sorted = [...m.res].sort((a, b) => a.s - b.s);
  const depth: number[] = [];
  for (let i = 0; i < sorted.length; i++) {
    let d = 1;
    for (let j = 0; j < i; j++) if (sorted[j].e <= sorted[i].s) d = Math.max(d, depth[j] + 1);
    depth.push(d);
  }
  const apiDepth: number[] = [];
  const apiSorted = [...api].sort((a, b) => a.s - b.s);
  for (let i = 0; i < apiSorted.length; i++) {
    let d = 1;
    for (let j = 0; j < i; j++) if (apiSorted[j].e <= apiSorted[i].s) d = Math.max(d, apiDepth[j] + 1);
    apiDepth.push(d);
  }
  return {
    route,
    profile,
    run,
    finalPath: m.path,
    error,
    wallMs: wall,
    ttfb: m.nav?.ttfb ?? null,
    fcp,
    lcp: Math.round((m.perf?.lcp as number) ?? 0),
    cls: Number(((m.perf?.cls as number) ?? 0).toFixed(4)),
    tbt: Math.round(tbt),
    longTasks: lt.length,
    dcl: m.nav?.dcl ?? null,
    load: m.nav?.load ?? null,
    dataReady: api.length ? Math.max(...api.map((r) => r.e)) : null,
    firstApiStart: api.length ? Math.min(...api.map((r) => r.s)) : null,
    requests: m.res.length + 1,
    apiCalls: api.length,
    apiWaves: apiDepth.length ? Math.max(...apiDepth) : 0,
    chainDepth: depth.length ? Math.max(...depth) : 0,
    jsCount: js.length,
    jsTx: js.reduce((a, r) => a + r.tx, 0),
    jsDec: js.reduce((a, r) => a + r.dec, 0),
    cssTx: css.reduce((a, r) => a + r.tx, 0),
    allTx: m.res.reduce((a, r) => a + r.tx, 0) + (m.nav?.tx ?? 0),
    htmlTx: m.nav?.tx ?? 0,
    htmlDec: m.nav?.dec ?? 0,
    api: apiSorted.map((r) => ({ p: norm(new URL(r.n).pathname), q: new URL(r.n).search.length > 0, s: r.s, rs: r.rs, e: r.e, tx: r.tx })),
    waterfall:
      run === 1
        ? sorted.slice(0, 80).map((r) => ({
            p: norm(new URL(r.n).pathname).slice(0, 90),
            h: new URL(r.n).host === new URL(WEB).host ? "" : new URL(r.n).host,
            t: r.t,
            s: r.s,
            e: r.e,
            tx: r.tx,
            dec: r.dec
          }))
        : undefined,
    apiUrls: api.map((r) => new URL(r.n).pathname + new URL(r.n).search)
  };
}

test("perf probe signed in", async ({ page }) => {
  mkdirSync(OUT, { recursive: true });
  const file = join(OUT, `perf-${PORTAL}.json`);
  const blocked: string[] = [];
  await page.context().route("**/*", async (route) => {
    const req = route.request();
    const u = new URL(req.url());
    const touchesApi = u.origin === new URL(API).origin || u.pathname.startsWith("/api/");
    if (SAFE.has(req.method()) || !touchesApi || (req.method() === "POST" && u.pathname === "/api/auth/login")) return route.fallback();
    blocked.push(`${req.method()} ${norm(u.pathname)}`);
    return route.abort("blockedbyclient");
  });
  await page.addInitScript(INIT);
  await signIn(page);
  const result: Record<string, unknown> = { portal: PORTAL, startedAt: new Date().toISOString(), samples: [] as Sample[], blocked, discovered: {} };
  const save = () => writeFileSync(file, JSON.stringify(result));

  const routes = [...LISTS];
  const found: Record<string, string> = {};
  for (const list of LISTS) {
    await page.goto(WEB + list, { waitUntil: "load", timeout: 120_000 }).catch(() => undefined);
    await page.waitForLoadState("networkidle", { timeout: 30_000 }).catch(() => undefined);
    const hrefs = await page.$$eval("a[href]", (as) => as.map((a) => a.getAttribute("href") ?? ""));
    for (const prefix of DETAILS) {
      if (found[prefix]) continue;
      const hit = hrefs.find((h) => h.startsWith(prefix) && /^[^/?#]+$/.test(h.slice(prefix.length)) && !h.endsWith("/new"));
      if (hit) found[prefix] = hit;
    }
  }
  for (const prefix of DETAILS) if (found[prefix]) routes.push(found[prefix]);
  for (const d of DERIVED) {
    const [prefix, suffix] = d.split("|");
    if (found[prefix]) routes.push(found[prefix] + suffix);
  }
  result.discovered = Object.fromEntries(Object.entries(found).map(([k, v]) => [k, norm(v)]));
  result.routes = routes.map(norm);
  save();

  const cdp = await page.context().newCDPSession(page);
  await cdp.send("Network.enable");
  for (const profile of ["desktop", "mobile"]) {
    await signIn(page);
    if (profile === "mobile") {
      await page.setViewportSize({ width: 360, height: 640 });
      await cdp.send("Network.emulateNetworkConditions", {
        offline: false,
        latency: 562.5,
        downloadThroughput: (1474.56 * 1024) / 8,
        uploadThroughput: (675 * 1024) / 8
      });
      await cdp.send("Emulation.setCPUThrottlingRate", { rate: 4 });
    } else {
      await page.setViewportSize({ width: 1280, height: 800 });
    }
    for (let run = 1; run <= RUNS; run++) {
      for (const route of routes) {
        await cdp.send("Network.clearBrowserCache").catch(() => undefined);
        await page.goto("about:blank");
        let s = await measure(page, route, profile, run);
        if (String(s.finalPath).startsWith("/login")) {
          await signIn(page);
          s = await measure(page, route, profile, run);
          s.reSignedIn = true;
        }
        (result.samples as Sample[]).push(s);
        save();
      }
    }
    if (profile === "mobile") {
      await cdp.send("Network.emulateNetworkConditions", { offline: false, latency: 0, downloadThroughput: -1, uploadThroughput: -1 });
      await cdp.send("Emulation.setCPUThrottlingRate", { rate: 1 });
    }
  }

  await signIn(page);
  const seen = new Map<string, string>();
  for (const s of result.samples as Sample[]) {
    if (s.profile !== "desktop" || s.run !== 1) continue;
    for (const url of (s.apiUrls as string[]) ?? []) {
      const key = norm(url);
      if (!seen.has(key) && url.startsWith("/api/")) seen.set(key, url);
    }
  }
  const apiTimings: Sample[] = [];
  for (const [key, url] of [...seen.entries()].slice(0, 60)) {
    for (const [via, base, headers] of [
      ["vercel-proxy", WEB, {}],
      ["cloudfront-direct", API, { Authorization: `Bearer ${token}` }]
    ] as const) {
      const times: number[] = [];
      let status = 0;
      let bytes = 0;
      for (let i = 0; i < 10; i++) {
        const t0 = performance.now();
        try {
          const r = await page.request.get(base + url, { headers: { ...headers, "cache-control": "no-cache" }, timeout: 60_000 });
          const b = await r.body();
          times.push(performance.now() - t0);
          status = r.status();
          bytes = b.length;
        } catch {
          times.push(-1);
        }
      }
      const ok = times.filter((t) => t >= 0).sort((a, b) => a - b);
      apiTimings.push({
        endpoint: key,
        via,
        status,
        bytes,
        n: ok.length,
        p50: ok.length ? Math.round(ok[Math.floor((ok.length - 1) / 2)]) : null,
        p95: ok.length ? Math.round(ok[Math.min(ok.length - 1, Math.round(0.95 * (ok.length - 1)))]) : null,
        min: ok.length ? Math.round(ok[0]) : null
      });
    }
    result.apiTimings = apiTimings;
    save();
  }
  result.finishedAt = new Date().toISOString();
  save();
});
