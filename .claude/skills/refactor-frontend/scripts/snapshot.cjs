// Records what the running app shows and does, so that two builds can be compared with `diff -r`:
//   node snapshot.cjs <output directory>        (APP_URL defaults to http://localhost:3000)
// Both runs need the same data: the same backend, on the same day.
const fs = require("node:fs/promises");
const path = require("node:path");
const playwright = process.env.PLAYWRIGHT_MODULE_PATH ||
  require.resolve("playwright", { paths: [path.resolve("frontend"), process.cwd()] });
const { chromium } = require(playwright);

const baseUrl = process.env.APP_URL || "http://localhost:3000";
const output = process.argv[2];
if (!output) throw new Error("Usage: node snapshot.cjs <output directory>");
const pages = ["/", "/parking", "/pharmacies", "/beaches", "/air", "/nature", "/services", "/recycling", "/tools", "/about", "/missing-page"];
const noon = new Date(new Date().toISOString().slice(0, 10) + "T10:00:00Z");

async function settled(page) {
  await page.locator("main h1").waitFor();
  await page.waitForLoadState("networkidle");
  // Charts load with a delay and draw for 0.7 s.
  await page.waitForTimeout(1200);
}

/** The page's HTML, one tag per line, without ids generated at run time and chart drawings (screenshots cover those). */
const html = (page) => page.evaluate(() => {
  const copy = document.body.cloneNode(true);
  copy.querySelectorAll("script, .chart svg").forEach((node) => node.remove());
  return copy.innerHTML
    .replace(/_r_\w+_|«\w+»|leaflet-tooltip-\d+|ec_\d+/g, "ID")
    .replace(/></g, ">\n<");
});

async function record(browser, route) {
  const name = route.slice(1) || "statistics";
  const facts = {};
  const context = await browser.newContext({ locale: "en-US", reducedMotion: "reduce", viewport: { width: 1280, height: 900 } });
  const page = await context.newPage();
  const save = async (state) => {
    // The whole page has to fit: a fullPage screenshot resizes the window while it is taken, and maps move.
    const { width } = page.viewportSize();
    await page.setViewportSize({ width, height: await page.evaluate(() => document.documentElement.scrollHeight) });
    await page.waitForTimeout(900);
    await fs.writeFile(path.join(output, `${name}-${state}.html`), await html(page));
    await page.screenshot({ path: path.join(output, `${name}-${state}.png`), animations: "disabled" });
    await page.setViewportSize({ width, height: 900 });
  };
  const errors = [];
  const scripts = new Set();
  page.on("pageerror", (error) => errors.push(error.message));
  page.on("request", (request) => { if (request.url().endsWith(".js")) scripts.add(request.url()); });
  await page.route((url) => url.origin !== new URL(baseUrl).origin, (request) => request.abort());
  await page.clock.setFixedTime(noon);
  await page.goto(baseUrl + route);
  await settled(page);
  const sizes = await Promise.all([...scripts].map(async (url) => (await (await context.request.get(url)).body()).length));
  facts.scriptKilobytes = Math.round(sizes.reduce((total, size) => total + size, 0) / 1000);

  // Charts far below are drawn only when they come near the screen. Show them all once before the first screenshot:
  // drawn while it is taken, they change the smoothing of a few pixels from run to run.
  await page.setViewportSize({ width: 1280, height: await page.evaluate(() => document.documentElement.scrollHeight) });
  await page.waitForFunction(() => [...document.querySelectorAll(".chart")].every((chart) => chart.querySelector("svg")));
  await page.waitForTimeout(900);
  await page.setViewportSize({ width: 1280, height: 900 });

  for (const language of ["ru", "el", "en"]) {
    await page.locator("#language").selectOption(language);
    await save(language);
  }
  await page.setViewportSize({ width: 390, height: 900 });
  await save("mobile");
  await page.setViewportSize({ width: 1280, height: 900 });

  // fill() would hide a field that loses focus after every letter; real key presses do not.
  const search = page.getByRole("searchbox").first();
  if (await search.count()) {
    await search.click();
    await page.keyboard.type("lar", { delay: 30 });
    facts.typed = await search.inputValue();
    await save("search");
    await search.fill("");
  }
  const row = page.locator(".result-row").first();
  if (await row.count()) {
    if (await page.locator(".leaflet-marker-pane").count()) await page.evaluate(() => {
      window.markersAdded = 0;
      new MutationObserver((changes) => changes.forEach((change) => { window.markersAdded += change.addedNodes.length; }))
        .observe(document.querySelector(".leaflet-marker-pane"), { childList: true });
    });
    await row.click();
    await page.waitForTimeout(1200);
    facts.markersAddedBySelecting = await page.evaluate(() => window.markersAdded);
    await save("selected");
  }
  const category = page.locator(".category-heading button").first();
  if (await category.count()) await category.click();
  facts.localStorage = await page.evaluate(() => ({ ...localStorage }));
  const mouflon = page.locator(".page-mouflon-wrap");
  if (await mouflon.count()) {
    await page.emulateMedia({ reducedMotion: "no-preference" });
    await mouflon.hover();
    facts.wiggleStarts = /wiggling/.test(await mouflon.getAttribute("class"));
    await page.waitForTimeout(1200);
    facts.wiggleEnds = !/wiggling/.test(await mouflon.getAttribute("class"));
  }
  facts.errors = errors;
  await fs.writeFile(path.join(output, `${name}-facts.json`), JSON.stringify(facts, null, 2) + "\n");
  await context.close();
}

(async () => {
  await fs.mkdir(output, { recursive: true });
  const browser = await chromium.launch();
  try {
    const queue = [...pages];
    await Promise.all(Array.from({ length: 4 }, async () => {
      for (let route = queue.shift(); route; route = queue.shift()) await record(browser, route);
    }));
  } finally {
    await browser.close();
  }
  console.log(`Recorded ${pages.length} pages in ${output}`);
})().catch((error) => {
  console.error(error);
  process.exit(1);
});
