/**
 * Measures how a page loads and reacts on a mid-range phone, against the stack started by `bench.py up`.
 *
 *   node page.cjs NAME /nature [--click CSS_SELECTOR] [--rounds 5] [--shot]
 *
 * Saves NAME for `bench.py compare`. `--click` also times an interaction, from the click to the next painted frame.
 * `--shot` saves a screenshot, to check that the page under test really showed its data.
 */
const fs = require("node:fs");
const http = require("node:http");
const os = require("node:os");
const path = require("node:path");
const zlib = require("node:zlib");

const root = path.resolve(__dirname, "../../../..");
const { chromium } = require(require.resolve("playwright", { paths: [path.join(root, "frontend"), root] }));
const app = new URL(process.env.APP_URL || "http://127.0.0.1:13000");
const results = process.env.BENCH_RESULTS || path.join(os.tmpdir(), "cyprus-open-bench");

const args = process.argv.slice(2);
const option = (name) => {
  const at = args.indexOf(name);
  return at < 0 ? undefined : args.splice(at, 2)[1];
};
const click = option("--click");
const rounds = Number(option("--rounds") ?? 5);
const shot = args.includes("--shot");
const [name, page] = args.filter((arg) => !arg.startsWith("--"));
if (!name || !page?.startsWith("/")) throw new Error("Usage: page.cjs NAME /path [--click CSS] [--rounds N] [--shot]");

/** In production Cloudflare compresses responses; the app itself does not. Without this, text would weigh threefold. */
const edge = http.createServer((request, response) => {
  const upstream = http.request(
    { host: app.hostname, port: app.port, path: request.url, method: request.method,
      headers: { ...request.headers, host: app.host } },
    (answer) => {
      const headers = { ...answer.headers };
      if (!/text|javascript|json|svg/.test(headers["content-type"] ?? "")) {
        response.writeHead(answer.statusCode, headers);
        answer.pipe(response);
        return;
      }
      delete headers["content-length"];
      response.writeHead(answer.statusCode, { ...headers, "content-encoding": "gzip" });
      answer.pipe(zlib.createGzip()).pipe(response);
    },
  );
  upstream.on("error", () => response.writeHead(502).end());
  request.pipe(upstream);
});

async function main() {
  await new Promise((ready) => edge.listen(0, "127.0.0.1", ready));
  const origin = `http://127.0.0.1:${edge.address().port}`;
  // A cloud container has its own Chromium; elsewhere `pnpm exec playwright install chromium`, or an installed browser.
  const bundled = "/opt/pw-browsers/chromium";
  const browser = await chromium.launch({
    ...(fs.existsSync(bundled) ? { executablePath: bundled } : {}),
    ...(process.env.PLAYWRIGHT_BROWSER_CHANNEL ? { channel: process.env.PLAYWRIGHT_BROWSER_CHANNEL } : {}),
  });
  const metrics = {};
  const add = (metric, value) => (metrics[`${page} ${metric}`] ??= []).push(Math.round(value * 100) / 100);
  try {
    for (let round = 0; round < rounds; round++) {
      const viewport = { width: 390, height: 844 };
      const context = await browser.newContext({ viewport, isMobile: true, hasTouch: true });
      // Map tiles come from OpenStreetMap, whose policy forbids bulk use: a benchmark must never request them.
      await context.route((url) => url.origin !== origin && url.protocol.startsWith("http"), (route) => route.abort());
      const tab = await context.newPage();
      const cdp = await context.newCDPSession(tab);
      await cdp.send("Network.enable");
      // Lighthouse's mobile profile: slow 4G and a CPU four times slower.
      await cdp.send("Network.emulateNetworkConditions", {
        offline: false, latency: 150, downloadThroughput: (1.6 * 1024 * 1024) / 8, uploadThroughput: (750 * 1024) / 8,
      });
      await cdp.send("Emulation.setCPUThrottlingRate", { rate: 4 });
      let bytes = 0;
      let requests = 0;
      cdp.on("Network.loadingFinished", (event) => {
        bytes += event.encodedDataLength;
        requests++;
      });
      await tab.addInitScript(() => {
        window.bench = { lcp: 0, cls: 0, long: 0 };
        new PerformanceObserver((list) => (window.bench.lcp = list.getEntries().at(-1).startTime))
          .observe({ type: "largest-contentful-paint", buffered: true });
        new PerformanceObserver((list) => {
          for (const entry of list.getEntries()) if (!entry.hadRecentInput) window.bench.cls += entry.value;
        }).observe({ type: "layout-shift", buffered: true });
        new PerformanceObserver((list) => {
          for (const entry of list.getEntries()) window.bench.long += entry.duration - 50;
        }).observe({ type: "longtask", buffered: true });
      });
      await tab.goto(origin + page, { waitUntil: "networkidle", timeout: 60_000 });
      const { lcp, cls, long } = await tab.evaluate(() => window.bench);
      add("LCP ms", lcp);
      add("CLS", cls);
      add("blocking ms", long);
      add("KB received", bytes / 1024);
      add("requests", requests);
      if (click) {
        const target = tab.locator(click).first();
        await target.waitFor({ timeout: 10_000 });
        const duration = await target.evaluate((element) => new Promise((done) => {
          const start = performance.now();
          element.click();
          requestAnimationFrame(() => setTimeout(() => done(performance.now() - start)));
        }));
        add(`click ${click} ms`, duration);
      }
      if (shot && round === 0) {
        const file = path.join(results, `${name}.png`);
        await tab.screenshot({ path: file });
        console.log(`screenshot ${file}`);
      }
      await context.close();
    }
  } finally {
    await browser.close();
    edge.close();
  }
  fs.mkdirSync(results, { recursive: true });
  const file = path.join(results, `${name}.json`);
  fs.writeFileSync(file, JSON.stringify({ settings: {}, bodies: {}, metrics }, null, 1));
  for (const [metric, values] of Object.entries(metrics)) {
    const sorted = [...values].sort((a, b) => a - b);
    console.log(metric.padEnd(50), String(sorted[sorted.length >> 1]).padStart(10),
      `  rounds ${sorted[0]} - ${sorted.at(-1)}`);
  }
  console.log(`saved ${file}`);
}

main().catch((error) => {
  console.error(error);
  process.exit(1);
});
