// The ER diagram view: a drag pans it, unless it starts on a label, where it selects text.
import { expect, test, type Page } from "@playwright/test";

test.beforeEach(async ({ page }) => {
  // Fixed repo stats, so the test does not depend on GitHub.
  await page.route("https://api.github.com/**", (route) =>
    route.fulfill({ json: { stargazers_count: 1234, forks_count: 56 } }),
  );
  await page.goto("/");
  await page.locator("#targetButton").click();
  await page.getByRole("option", { name: "ER diagram", exact: true }).click();
  await expect(page.locator("#diagramView.diagram--interactive svg")).toBeVisible();
});

async function drag(page: Page, x: number, y: number, dx: number, dy: number): Promise<void> {
  await page.mouse.move(x, y);
  await page.mouse.down();
  await page.mouse.move(x + dx, y + dy, { steps: 10 });
  await page.mouse.up();
}

const transform = (page: Page) => page.locator(".diagram-canvas").evaluate((el) => el.style.transform);
const selection = (page: Page) => page.evaluate(() => window.getSelection()?.toString() ?? "");

test("a drag on empty space pans without selecting any text", async ({ page }) => {
  const before = await transform(page);
  // The top-left corner of the panel: the diagram is centred, so nothing is drawn there.
  const view = (await page.locator("#diagramView").boundingBox())!;
  await drag(page, view.x + 5, view.y + 5, 150, 80);
  expect(await transform(page)).not.toBe(before);
  expect(await selection(page)).toBe("");
});

test("a drag that starts on a label selects its text instead of panning", async ({ page }) => {
  const before = await transform(page);
  const label = page.locator("#diagramView foreignObject span p").first();
  const text = (await label.textContent())!;
  const box = (await label.boundingBox())!;
  await drag(page, box.x + 1, box.y + box.height / 2, box.width - 2, 0);
  expect(await transform(page)).toBe(before);
  expect(text).toContain((await selection(page)).trim());
  expect((await selection(page)).trim()).not.toBe("");
});
