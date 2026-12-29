// Tests for the Docs target. The page view shows the HTML pages of the Docs generator, and Copy
// copies the Markdown of the page on screen.
import { expect, test } from "@playwright/test";

test.beforeEach(async ({ context, page }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  // Fixed repo stats, so the test does not depend on GitHub.
  await page.route("https://api.github.com/**", (route) =>
    route.fulfill({ json: { stargazers_count: 1234, forks_count: 56 } }),
  );
  // The Docs target is the default one, with the example schema.
  await page.goto("/");
  await expect(page.locator("#pageView h1")).toBeVisible();
});

test("the links of a page lead to the other HTML pages", async ({ page }) => {
  await page.locator('#pageView a[href^="classes/"][href$=".html"]').first().click();
  await expect(page.locator("#pageView h1")).toHaveText(/^Class: /);
});

test("Copy copies the Markdown of the page on screen", async ({ page }) => {
  await page.locator('#pageView a[href^="classes/"]').first().click();
  const title = page.locator("#pageView h1");
  await expect(title).toHaveText(/^Class: /);
  const heading = `# ${await title.innerText()}\n`;
  await page.locator("#copyOutput").click();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toContain(heading);
});
