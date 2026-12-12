import { readFileSync } from "node:fs";
import { join } from "node:path";

import { expect, test, type Locator, type Page } from "@playwright/test";
import * as ts from "typescript";

const ROOT = join(__dirname, "..");
const NODE_MODULES = join(ROOT, "node_modules");

const VENDOR: readonly (readonly [string, string])[] = [
  ["react", join(NODE_MODULES, "react", "cjs", "react.production.js")],
  ["react/jsx-runtime", join(NODE_MODULES, "react", "cjs", "react-jsx-runtime.production.js")],
  ["scheduler", join(NODE_MODULES, "scheduler", "cjs", "scheduler.production.js")],
  ["react-dom", join(NODE_MODULES, "react-dom", "cjs", "react-dom.production.js")],
  ["react-dom/client", join(NODE_MODULES, "react-dom", "cjs", "react-dom-client.production.js")],
  ["lucide-react", join(NODE_MODULES, "lucide-react", "dist", "cjs", "lucide-react.js")]
];

const MODULES: readonly (readonly [string, string])[] = [
  ["@/lib/trace/engine/trueScale", join(ROOT, "lib", "trace", "engine", "trueScale.ts")],
  ["@/lib/photoMeasure", join(ROOT, "lib", "photoMeasure.ts")],
  ["@/lib/photoScale", join(ROOT, "lib", "photoScale.ts")],
  ["@/lib/photoScaleMemory", join(ROOT, "lib", "photoScaleMemory.ts")],
  ["@/components/media/recordMeasure", join(ROOT, "components", "media", "recordMeasure.ts")],
  ["@/components/ui/ButtonRow", join(ROOT, "components", "ui", "ButtonRow.tsx")],
  ["@/components/media/RecordPhotoMeasure", join(ROOT, "components", "media", "RecordPhotoMeasure.tsx")]
];

const LOADER = `
window.process = window.process || { env: { NODE_ENV: "production" } };
window.__mods = {};
window.__define = function (id, factory) { window.__mods[id] = { factory: factory, mod: null }; };
window.__require = function (id) {
  var entry = window.__mods[id];
  if (!entry) throw new Error("The harness has no module named " + id);
  if (entry.mod === null) {
    entry.mod = { exports: {} };
    entry.factory(entry.mod, entry.mod.exports, window.__require);
  }
  return entry.mod.exports;
};
`;

const DROPDOWN = `
var React = require("react");
exports.Dropdown = function (props) {
  return React.createElement(
    "select",
    {
      "aria-label": props.ariaLabel,
      value: props.value,
      disabled: props.disabled,
      onChange: function (event) { props.onChange(event.target.value); }
    },
    props.options.map(function (option) {
      return React.createElement("option", { key: option.value, value: option.value }, option.label);
    })
  );
};
`;

const LAYOUT = `
.relative{position:relative}.absolute{position:absolute}.inset-0{inset:0}.left-0{left:0}.top-0{top:0}
.bottom-2{bottom:.5rem}.right-2{right:.5rem}.h-72{height:18rem}.w-full{width:100%}.h-full{height:100%}
.overflow-hidden{overflow:hidden}.pointer-events-none{pointer-events:none}.pointer-events-auto{pointer-events:auto}
.h-8{height:2rem}.w-8{width:2rem}.h-9{height:2.25rem}.w-9{width:2.25rem}.max-w-none{max-width:none}
.grid{display:grid}.flex{display:flex}.-translate-x-1\\/2{transform:translate(-50%,-50%)}
`;

const MOUNT = `
(function () {
  var React = window.__require("react");
  var client = window.__require("react-dom/client");
  var measure = window.__require("@/components/media/RecordPhotoMeasure");
  var canvas = document.createElement("canvas");
  canvas.width = 1600;
  canvas.height = 1200;
  var context = canvas.getContext("2d");
  context.fillStyle = "#ffffff";
  context.fillRect(0, 0, 1600, 1200);
  context.strokeStyle = "#141414";
  context.lineWidth = 12;
  context.strokeRect(120, 120, 1360, 960);
  canvas.toBlob(function (blob) {
    client.createRoot(document.getElementById("root")).render(
      React.createElement(measure.RecordPhotoMeasure, {
        referenceOnly: true,
        photo: blob,
        onScale: function (scale) { window.__scale = scale; },
        onClose: function () {}
      })
    );
  }, "image/png");
})();
`;

function compile(file: string): string {
  return ts.transpileModule(readFileSync(file, "utf8"), {
    fileName: file,
    compilerOptions: { target: ts.ScriptTarget.ES2020, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX }
  }).outputText;
}

function define(id: string, code: string): string {
  return `window.__define(${JSON.stringify(id)}, function (module, exports, require) {\n${code}\n});`;
}

type Scale = { mmPerPx: number; plane: string };

async function mount(page: Page, width: number, errors: string[]) {
  page.on("pageerror", (error) => errors.push(error.message));
  await page.setViewportSize({ width, height: 900 });
  await page.setContent(
    `<!doctype html><html lang="en"><head><meta charset="utf-8"><style>${LAYOUT}</style></head><body><div id="root" style="width:${Math.min(width - 32, 720)}px;margin:16px"></div></body></html>`
  );
  await page.addScriptTag({ content: LOADER });
  for (const [id, file] of VENDOR) await page.addScriptTag({ content: define(id, readFileSync(file, "utf8")) });
  await page.addScriptTag({ content: define("@/components/ui/Dropdown", DROPDOWN) });
  for (const [id, file] of MODULES) await page.addScriptTag({ content: define(id, compile(file)) });
  await page.addScriptTag({ content: MOUNT });
  const panel = page.getByTestId("photo-scale-reference");
  await expect(panel).toBeVisible();
  await expect(panel.getByText(/Mark precision/)).toBeVisible();
  const known = panel.getByRole("button", { name: "Something of a known size" });
  await known.click();
  await expect(known).toHaveAttribute("aria-pressed", "true");
  await panel.getByRole("button", { name: "Scale card, 100 mm" }).click();
  await expect(panel.getByRole("spinbutton", { name: "Reference length" })).toHaveValue("100");
  return panel;
}

async function useScale(page: Page, panel: Locator): Promise<Scale> {
  await expect(panel.getByRole("button", { name: "Something of a known size" })).toHaveAttribute("aria-pressed", "true");
  await expect(panel.getByText(/^\d+(\.\d)? × \d+(\.\d)? mm$/)).toBeVisible();
  await panel.getByRole("button", { name: "Use this scale" }).click();
  const scale = await page.evaluate(() => (window as unknown as { __scale?: Scale }).__scale);
  if (scale === undefined) throw new Error("Use this scale handed nothing back.");
  return scale;
}

for (const width of [360, 1280] as const) {
  test(`two taps on the photograph place R1 and R2 and set the scale at ${width}px`, async ({ page }) => {
    const errors: string[] = [];
    const panel = await mount(page, width, errors);
    const viewport = panel.getByRole("img", { name: "Place marks on this photograph to measure a dimension" }).locator("xpath=..");
    const area = await viewport.boundingBox();
    if (area === null) throw new Error("The measuring photograph has no box.");
    await viewport.click({ position: { x: area.width * 0.25, y: area.height * 0.5 } });
    await expect(panel.getByRole("button", { name: "R1 · placed" })).toBeVisible();
    await viewport.click({ position: { x: area.width * 0.75, y: area.height * 0.5 } });
    await expect(panel.getByRole("button", { name: "R2 · placed" })).toBeVisible();
    const scale = await useScale(page, panel);
    expect(scale.plane).toBe("PHOTO");
    expect(scale.mmPerPx).toBeGreaterThan(0);
    expect(errors).toEqual([]);
  });
}

test("an arrow key on each seeded handle places both marks, and the scale is 100 mm over their distance", async ({ page }) => {
  const errors: string[] = [];
  const panel = await mount(page, 768, errors);
  await panel.getByRole("button", { name: /^Reference, first end/ }).press("ArrowLeft");
  await expect(panel.getByRole("button", { name: "R1 · placed" })).toBeVisible();
  await panel.getByRole("button", { name: /^Reference, second end/ }).press("ArrowRight");
  await expect(panel.getByRole("button", { name: "R2 · placed" })).toBeVisible();
  const scale = await useScale(page, panel);
  expect(scale.mmPerPx).toBeCloseTo(100 / ((0.52 - 0.14) * 1600 + 2), 9);
  expect(errors).toEqual([]);
});
