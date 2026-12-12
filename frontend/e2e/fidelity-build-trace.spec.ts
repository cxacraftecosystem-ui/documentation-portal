import { mkdirSync } from "node:fs";
import { join } from "node:path";
import { deflateSync } from "node:zlib";

import { expect, test, type Browser, type Locator, type Page } from "@playwright/test";

import { DesignFidelityWebFake } from "./support/designFidelityWebFake";

const OUT = process.env.DESIGN_OUT ?? join("test-results", "design-fidelity");
const BOARD = "TraceScale";
const WIDTHS = [360, 768, 1280] as const;
const TRACE_MS = 180_000;

test.describe.configure({ mode: "parallel" });

const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n += 1) {
    let c = n;
    for (let k = 0; k < 8; k += 1) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    table[n] = c >>> 0;
  }
  return table;
})();

function crc32(bytes: Buffer): number {
  let c = 0xffffffff;
  for (const byte of bytes) c = CRC_TABLE[(c ^ byte) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

function chunk(type: string, data: Buffer): Buffer {
  const length = Buffer.alloc(4);
  length.writeUInt32BE(data.length);
  const body = Buffer.concat([Buffer.from(type, "ascii"), data]);
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(body));
  return Buffer.concat([length, body, crc]);
}

function motifPng(width: number, height: number): Buffer {
  const rows: Buffer[] = [];
  const cx = width * 0.5;
  const cy = height * 0.5;
  for (let y = 0; y < height; y += 1) {
    const row = Buffer.alloc(width + 1, 255);
    row[0] = 0;
    for (let x = 0; x < width; x += 1) {
      const border = x > 80 && x < width - 80 && y > 80 && y < height - 80 && (x < 96 || x > width - 96 || y < 96 || y > height - 96);
      const ring = Math.abs(Math.hypot(x - cx, y - cy) - height * 0.28) < 10;
      const petal = Math.abs(Math.hypot(x - cx, (y - cy) * 2.2) - height * 0.12) < 7;
      if (border || ring || petal) row[x + 1] = 20;
    }
    rows.push(row);
  }
  const header = Buffer.alloc(13);
  header.writeUInt32BE(width, 0);
  header.writeUInt32BE(height, 4);
  header[8] = 8;
  header[9] = 0;
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk("IHDR", header),
    chunk("IDAT", deflateSync(Buffer.concat(rows))),
    chunk("IEND", Buffer.alloc(0))
  ]);
}

async function open(browser: Browser, width: number): Promise<{ page: Page; close: () => Promise<void> }> {
  const mobile = width < 900;
  const context = await browser.newContext({
    viewport: { width, height: mobile ? 900 : 1000 },
    deviceScaleFactor: width <= 600 ? 2 : 1,
    isMobile: mobile,
    hasTouch: mobile,
    colorScheme: "light",
    serviceWorkers: "block",
    reducedMotion: "reduce"
  });
  const fake = new DesignFidelityWebFake();
  await fake.install(context, "light");
  const page = await context.newPage();
  return { page, close: () => context.close() };
}

async function settle(page: Page) {
  await page.evaluate(() => document.fonts.ready.then(() => undefined));
  await page.addStyleTag({ content: "*,*::before,*::after{transition:none!important;animation:none!important;caret-color:transparent!important}" });
  await page.waitForTimeout(300);
}

async function shootAround(page: Page, variant: string, target: Locator) {
  await target.scrollIntoViewIfNeeded();
  await settle(page);
  await page.evaluate(() => {
    for (const node of Array.from(document.querySelectorAll<HTMLElement>("body *"))) {
      if (getComputedStyle(node).position === "fixed") node.style.visibility = "hidden";
    }
  });
  const box = await target.evaluate((node) => {
    const rect = node.getBoundingClientRect();
    return { x: rect.left + window.scrollX, y: rect.top + window.scrollY, width: rect.width, height: rect.height };
  });
  const width = await page.evaluate(() => document.documentElement.clientWidth);
  const pad = width < 600 ? 12 : 32;
  const x = Math.max(0, box.x - pad);
  const y = Math.max(0, box.y - pad);
  const dir = join(OUT, BOARD);
  mkdirSync(dir, { recursive: true });
  await page.screenshot({
    path: join(dir, `impl-${variant}.png`),
    clip: { x, y, width: Math.min(width - x, box.width + pad * 2), height: box.height + pad * 2 },
    fullPage: true
  });
}

async function traceThePhoto(page: Page) {
  await page.goto("/media");
  const capture = page
    .locator("section")
    .filter({ has: page.getByRole("heading", { name: "Capture media", exact: true }) })
    .last();
  await expect(capture).toBeVisible();
  await capture.locator('input[type="file"]').first().setInputFiles({
    name: "Block-print-motif.png",
    mimeType: "image/png",
    buffer: motifPng(1600, 1200)
  });
  const trigger = page.getByRole("button", { name: /Trace this image into line art/ });
  await trigger.scrollIntoViewIfNeeded();
  await trigger.click();
  await expect(page.getByTestId("trace-export-size")).toBeVisible({ timeout: TRACE_MS });
}

async function widestChain(card: Locator): Promise<string> {
  return card.evaluate((cardNode) => {
    const describe = (node: Element) => {
      const style = getComputedStyle(node);
      return `${node.tagName.toLowerCase()}.${String(node.getAttribute("class") ?? "").slice(0, 70)} [${style.display} ${style.whiteSpace} min-w:${style.minWidth} w:${style.width}] "${(node.textContent ?? "").trim().slice(0, 24)}"`;
    };
    const minContent = (node: HTMLElement) => {
      const before = node.style.width;
      node.style.width = "min-content";
      const width = node.getBoundingClientRect().width;
      node.style.width = before;
      return width;
    };
    let node = cardNode.closest("form") as HTMLElement | null;
    const chain: string[] = [];
    for (let depth = 0; node !== null && depth < 40; depth += 1) {
      const kids = Array.from(node.children).filter(
        (child): child is HTMLElement => child instanceof HTMLElement && child.getBoundingClientRect().width > 0
      );
      if (kids.length === 0) break;
      const top = kids.map((child) => ({ child, width: minContent(child) })).sort((a, b) => b.width - a.width)[0];
      chain.push(`${describe(top.child)} min=${Math.round(top.width)}`);
      node = top.child;
    }
    return chain.join(" >> ");
  });
}

async function sideways(page: Page, card: Locator): Promise<string> {
  const cardRight = await card.evaluate((node) => node.getBoundingClientRect().right);
  const chain = await widestChain(card);
  return page.evaluate(({ right, chain: widest }) => {
    const limit = document.documentElement.clientWidth;
    const over = document.documentElement.scrollWidth - limit;
    const gutter = limit - right;
    if (over <= 0 && gutter >= 16) return "";
    const describe = (node: Element) => {
      const rect = node.getBoundingClientRect();
      const name = `${node.tagName.toLowerCase()}${node.id ? `#${node.id}` : ""}.${String(node.getAttribute("class") ?? "").slice(0, 90)}`;
      return `${name} left=${Math.round(rect.left)} right=${Math.round(rect.right)} width=${Math.round(rect.width)} "${(node.textContent ?? "").trim().slice(0, 30)}"`;
    };
    const past = Array.from(document.querySelectorAll("body *")).filter(
      (node) => node.getBoundingClientRect().right > limit - 16 && node.getBoundingClientRect().width > 0
    );
    const leaves = past
      .filter((node) => !Array.from(node.children).some((child) => past.includes(child)))
      .sort((a, b) => b.getBoundingClientRect().width - a.getBoundingClientRect().width)
      .slice(0, 10)
      .map(describe);
    return `At ${limit}px the page scrolls ${over}px sideways and the size card leaves a ${Math.round(gutter)}px gutter. Widest elements past the gutter: ${leaves.join(" || ")}. Widest min-content from the form down: ${widest}`;
  }, { right: cardRight, chain });
}

for (const width of WIDTHS) {
  test(`impl ${BOARD} ${width}`, async ({ browser }) => {
    test.setTimeout(TRACE_MS * 2);
    const { page, close } = await open(browser, width);
    try {
      await traceThePhoto(page);
      const card = page.getByTestId("trace-export-size-card");
      await expect(page.getByTestId("trace-export-size")).toHaveText("Not to scale");
      await shootAround(page, `${width}-not-to-scale`, card);
      expect.soft(await sideways(page, card)).toBe("");

      await card.getByRole("button", { name: "Set scale" }).click();
      const measure = page.getByTestId("photo-scale-reference");
      await expect(measure).toBeVisible();
      const known = measure.getByRole("button", { name: "Something of a known size" });
      await known.click();
      await expect(known).toHaveAttribute("aria-pressed", "true");
      await measure.getByRole("button", { name: "Scale card, 100 mm" }).click();
      await expect(measure.getByRole("spinbutton", { name: "Reference length" })).toHaveValue("100");
      const photo = measure.getByRole("img", { name: "Place marks on this photograph to measure a dimension" });
      await expect(photo).toBeVisible();
      const viewport = photo.locator("xpath=..");
      const area = await viewport.boundingBox();
      if (area === null) throw new Error("The measuring photograph has no box.");
      await viewport.click({ position: { x: area.width * 0.25, y: area.height * 0.5 } });
      await expect(measure.getByRole("button", { name: "R1 · placed" })).toBeVisible();
      await viewport.click({ position: { x: area.width * 0.75, y: area.height * 0.5 } });
      await expect(measure.getByRole("button", { name: "R2 · placed" })).toBeVisible();
      const reads = await measure.innerText().catch(() => "nothing: the panel is gone");
      await expect(measure.getByRole("button", { name: "Use this scale" }), `The panel reads: ${reads}`).toBeVisible();
      await shootAround(page, `${width}-set-scale`, measure);

      await measure.getByRole("button", { name: "Use this scale" }).click();
      await expect(measure).toBeHidden();
      await expect(page.getByTestId("trace-export-size")).toHaveText(/^\d+(\.\d)? × \d+(\.\d)? mm$/);
      await expect(card.getByRole("button", { name: "Change scale" })).toBeVisible();
      await shootAround(page, `${width}-scaled`, card);
      expect.soft(await sideways(page, card)).toBe("");
    } finally {
      await close();
    }
  });
}
