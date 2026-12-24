// The playground on a phone. 360px is the width of a Galaxy S10, about the narrowest phone in
// common use.
import { expect, test, type Page } from "@playwright/test";

test.use({ viewport: { width: 360, height: 760 } });

test.beforeEach(async ({ page }) => {
  // Fixed repo stats, so the test does not depend on GitHub.
  await page.route("https://api.github.com/**", (route) =>
    route.fulfill({ json: { stargazers_count: 1234, forks_count: 56 } }),
  );
  await page.goto("/");
});

/** Picks an input format. */
async function pickInput(page: Page, label: string): Promise<void> {
  await page.locator("#inputButton").click();
  await page.getByRole("option", { name: label, exact: true }).click();
}

/** Picks an output format. */
async function pickTarget(page: Page, label: string): Promise<void> {
  await page.locator("#targetButton").click();
  await page.getByRole("option", { name: label, exact: true }).click();
}

/** Fails unless every visible element that `controls` picks sits in one row, inside `bar`. */
async function expectInOneRow(page: Page, bar: string, controls: string): Promise<void> {
  const toolbar = await page.locator(bar).boundingBox();
  const boxes = [];
  for (const control of await page.locator(controls).all()) {
    const box = await control.boundingBox();
    if (box) boxes.push(box);
  }
  expect(boxes.length).toBeGreaterThan(0);
  for (const box of boxes) {
    // Each control spans the middle of the first one, so none of them has wrapped to a new row.
    const middle = boxes[0]!.y + boxes[0]!.height / 2;
    expect(box.y).toBeLessThan(middle);
    expect(box.y + box.height).toBeGreaterThan(middle);
    expect(box.x).toBeGreaterThanOrEqual(toolbar!.x);
    expect(box.x + box.width).toBeLessThanOrEqual(toolbar!.x + toolbar!.width);
  }
  // Nothing sticks out of the page sideways.
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(360);
}

function expectToolbarInOneRow(page: Page): Promise<void> {
  return expectInOneRow(page, ".toolbar", ".toolbar > :visible, .toolbar-right > :visible");
}

test("the toolbar fits in one row with an importer, a generator or both, with Auto on and off", async ({ page }) => {
  for (const [input, output] of [["LinkML", "Documentation"], ["OWL 2 / RDFS", "LinkML"], ["OWL 2 / RDFS", "JSON-LD context"]]) {
    await pickInput(page, input!);
    await pickTarget(page, output!);
    await expectToolbarInOneRow(page);

    await page.locator("#settingsToggle").click();
    await page.getByLabel("Auto").uncheck();
    await page.locator("#settingsToggle").click();
    await expect(page.locator("#generateBtn")).toBeVisible();
    await expectToolbarInOneRow(page);

    await page.locator("#settingsToggle").click();
    await page.getByLabel("Auto").check();
    await page.locator("#settingsToggle").click();
    await expect(page.locator("#generateBtn")).toBeHidden();
  }
});

test("picking an importer sets the output to LinkML, picking LinkML restores the last generator", async ({ page }) => {
  const input = page.locator("#inputButton");
  const output = page.locator("#targetButton");
  await expect(input).toHaveText("LinkML");
  await expect(output).toHaveText("Documentation");
  await pickTarget(page, "SHACL");
  await pickInput(page, "OWL 2 / RDFS");
  await expect(output).toHaveText("LinkML");
  await expect(page.locator("#loadFrom")).toHaveText("Load ontology…");

  // With the keyboard, the arrow keys wrap from the last importer to LinkML.
  await input.focus();
  await page.keyboard.press("ArrowDown");
  await page.keyboard.press("ArrowDown");
  await page.keyboard.press("ArrowDown");
  await page.keyboard.press("Enter");
  await expect(input).toHaveText("LinkML");
  await expect(input).toBeFocused();
  await expect(output).toHaveText("SHACL");

  // Typing in the search box narrows the list.
  await input.click();
  await page.keyboard.type("shac");
  await page.keyboard.press("Enter");
  await expect(input).toHaveText("SHACL");
});

test("an importer followed by a generator has an Intermediate LinkML tab, closed by default", async ({ page }) => {
  await pickInput(page, "OWL 2 / RDFS");
  await pickTarget(page, "JSON Schema");
  const toggle = page.locator("#intermediateToggle");
  const tabs = page.locator("#fileTabs");
  const editor = page.locator("#outputEditor");
  await expect(editor).toContainText("$schema");
  await expect(tabs).toBeHidden();

  await toggle.click();
  await expect(toggle).toHaveAttribute("aria-pressed", "true");
  await expect(tabs.getByRole("button", { name: "Intermediate LinkML", exact: true })).toHaveClass(/file-tab--active/);
  await expect(editor).toContainText("classes:");
  await expect(editor).not.toContainText("$schema");

  await tabs.getByRole("button", { name: "JSON Schema" }).click();
  await expect(editor).toContainText("$schema");
  await expect(tabs.getByRole("button", { name: "Intermediate LinkML", exact: true })).toBeVisible();

  await tabs.getByRole("button", { name: "Close the intermediate LinkML" }).click();
  await expect(tabs).toBeHidden();
  await expect(toggle).toHaveAttribute("aria-pressed", "false");

  // The button is only there when a generator follows an importer.
  await pickTarget(page, "LinkML");
  await expect(toggle).toBeHidden();
});

test("the address sets the importer and the generator, and accepts snake case importer ids", async ({ page }) => {
  // Any file works. The test only checks the pickers.
  const url = "url=http://localhost:4174/favicon.svg";
  for (const [query, input, output] of [
    ["target=owl", "LinkML", "OWL 2"],
    ["input=owl", "OWL 2 / RDFS", "LinkML"],
    ["input=neo4j_ontology", "Neo4j ontology", "LinkML"],
    ["input=owl&target=shacl", "OWL 2 / RDFS", "SHACL"],
  ]) {
    await page.goto(`/?${url}&${query}`);
    await expect(page.locator("#inputButton")).toHaveText(input!);
    await expect(page.locator("#targetButton")).toHaveText(output!);
  }
});

test("a share link restores the importer, the generator and their options", async ({ page }) => {
  await pickInput(page, "SHACL");
  await pickTarget(page, "OWL 2");
  await page.locator("#settingsToggle").click();
  await page.getByLabel("Schema id").fill("https://example.org/shapes");
  await page.locator("#settingsToggle").click();
  await page.locator("#share").click();
  await expect(page.locator("#shareLink")).toHaveValue(/#s=/);
  const link = await page.locator("#shareLink").inputValue();

  // A fragment change alone doesn't reload the page, so leave it first.
  await page.goto("about:blank");
  await page.goto(link);
  await expect(page.locator("#inputButton")).toHaveText("SHACL");
  await expect(page.locator("#targetButton")).toHaveText("OWL 2");
  await page.locator("#settingsToggle").click();
  await expect(page.getByLabel("Schema id")).toHaveValue("https://example.org/shapes");
});

test("a pair of views is a switch in the Output bar", async ({ page }) => {
  const head = page.locator("#outputPanel .panel-head");
  for (const [target, view] of [["ER diagram", "Diagram"], ["Statistics", "Stats"]]) {
    await pickTarget(page, target!);
    const tab = head.getByRole("button", { name: view, exact: true });
    await expect(tab).toBeVisible();
    await head.getByRole("button", { name: "Code", exact: true }).click();
    await expect(page.locator("#outputEditor")).toBeVisible();
    await tab.click();
    await expect(page.locator("#outputEditor")).toBeHidden();
    // With the help button and the timing beside it, the bar still takes one row.
    await expect(page.locator("#statusPill")).toHaveText(/ms$/);
    await expectInOneRow(page, "#outputPanel .panel-head", "#outputPanel .panel-head > :visible, #outputPanel .panel-actions > :visible");
  }
});

test("the Home, Back and Forward buttons of the docs pages are in the Output bar", async ({ page }) => {
  const head = page.locator("#outputPanel .panel-head");
  await pickTarget(page, "Documentation");
  const home = head.getByRole("button", { name: "Back to the index" });
  const back = head.getByRole("button", { name: "Back", exact: true });
  const forward = head.getByRole("button", { name: "Forward" });
  await expect(home).toBeDisabled();
  await expect(back).toBeDisabled();
  await expect(forward).toBeDisabled();
  await expect(page.locator("#fileTabs")).toBeHidden();
  await expect(page.locator("#statusPill")).toHaveText(/ms$/);
  await expectInOneRow(page, "#outputPanel .panel-head", "#outputPanel .panel-head > :visible, #outputPanel .panel-actions > :visible");

  const index = await page.locator("#pageView").innerText();
  await page.locator('#pageView a[href$=".html"]').first().click();
  await expect(home).toBeEnabled();
  await expect(back).toBeEnabled();
  await expect(forward).toBeDisabled();
  const other = await page.locator("#pageView").innerText();
  expect(other).not.toBe(index);

  await back.click();
  await expect(home).toBeDisabled();
  await expect(back).toBeDisabled();
  await expect(forward).toBeEnabled();
  await expect(page.locator("#pageView")).toHaveText(index);

  await forward.click();
  await expect(forward).toBeDisabled();
  await expect(page.locator("#pageView")).toHaveText(other);
});

test("Copy is left out while a page, a diagram or tables are showing, and back for their code", async ({ page }) => {
  const head = page.locator("#outputPanel .panel-head");
  const copy = page.locator("#copyOutput");
  await pickTarget(page, "Documentation");
  await expect(copy).toBeHidden();
  for (const [target, view] of [["ER diagram", "Diagram"], ["Statistics", "Stats"]]) {
    await pickTarget(page, target!);
    await head.getByRole("button", { name: view, exact: true }).click();
    await expect(copy).toBeHidden();
    await head.getByRole("button", { name: "Code", exact: true }).click();
    await expect(copy).toBeVisible();
    await head.getByRole("button", { name: view, exact: true }).click();
  }
  await pickTarget(page, "JSON Schema");
  await expect(copy).toBeVisible();
});

test("the help buttons link to the docs pages of the importer and the generator", async ({ page }) => {
  const inputHelp = page.locator("#inputHelp");
  const help = page.locator("#outputHelp");
  await expect(inputHelp).toBeHidden();
  await expect(help).toHaveAttribute("href", "https://linkml.ohi.dev/docs/generators/docs/");
  await pickTarget(page, "ER diagram");
  await expect(help).toHaveAttribute("href", "https://linkml.ohi.dev/docs/generators/er-diagram/");
  await expect(help).toHaveAccessibleName("ER diagram documentation (opens in a new tab)");

  await pickInput(page, "OWL 2 / RDFS");
  await expect(inputHelp).toHaveAttribute("href", "https://linkml.ohi.dev/docs/importers/owl/");
  await expect(inputHelp).toHaveAccessibleName("OWL 2 / RDFS documentation (opens in a new tab)");
  await expect(help).toBeHidden();
  await pickTarget(page, "SHACL");
  await expect(help).toHaveAttribute("href", "https://linkml.ohi.dev/docs/generators/shacl/");
  await expect(inputHelp).toBeVisible();
});

test("the help dialog opens with a link to the docs", async ({ page }) => {
  await page.locator("#helpToggle").click();
  const first = page.locator("#faqDialog .faq-body > :first-child");
  await expect(first).toHaveAttribute("href", "https://linkml.ohi.dev/docs/");
  await expect(first).toBeInViewport();
});

test("a generator's files stay in the tab bar", async ({ page }) => {
  await pickTarget(page, "Scala code");
  const tabs = page.locator("#fileTabs");
  await expect(tabs).toBeVisible();
  await expect(page.locator("#outputPanel .panel-head #fileTabs")).toHaveCount(0);
  await expect(tabs).not.toHaveClass(/file-tabs--switch/);
});

test("the generator settings are in a popup under the settings button", async ({ page }) => {
  const toggle = page.locator("#settingsToggle");
  const auto = page.getByLabel("Auto");
  await expect(auto).toBeHidden();

  await toggle.click();
  await expect(toggle).toHaveAttribute("aria-expanded", "true");
  await expect(auto).toBeVisible();
  // A press outside closes it.
  await page.locator("#inputEditor").click();
  await expect(auto).toBeHidden();
  await expect(toggle).toHaveAttribute("aria-expanded", "false");

  // So does Escape, which hands focus back to the button.
  await toggle.click();
  await auto.focus();
  await page.keyboard.press("Escape");
  await expect(auto).toBeHidden();
  await expect(toggle).toBeFocused();
});

test("the fork count and the footer are left out", async ({ page }) => {
  await expect(page.locator("#repoStars")).toHaveText("1.2k");
  await expect(page.locator("#repoForks")).toBeHidden();
  await expect(page.locator(".app-footer")).toBeHidden();
});

test.describe("on a wide screen", () => {
  test.use({ viewport: { width: 1280, height: 800 } });

  test("the options and Auto stay in the toolbar", async ({ page }) => {
    await expect(page.locator("#settingsToggle")).toBeHidden();
    await expect(page.getByLabel("Auto")).toBeVisible();
    await expect(page.locator("#repoForks")).toBeVisible();
    await expect(page.locator(".app-footer")).toBeVisible();
  });

  test("the importer's options come first, then the generator's", async ({ page }) => {
    await pickInput(page, "SHACL");
    await expect(page.locator("#opt-importer-shacl-format")).toBeVisible();
    await expect(page.locator(".opt-divider")).toHaveCount(0);
    await pickTarget(page, "OWL 2");
    await expect(page.locator("#opt-importer-shacl-schema_id")).toBeVisible();
    await expect(page.locator(".opt-divider")).toBeVisible();
    // The imported text isn't shown, so its options are hidden.
    await expect(page.locator("#opt-importer-shacl-format")).toHaveCount(0);
  });

  test("a pair of views stays in the tab bar", async ({ page }) => {
    await pickTarget(page, "ER diagram");
    await expect(page.locator("#fileTabs")).toBeVisible();
    await expect(page.locator("#outputPanel .panel-head #fileTabs")).toHaveCount(0);
  });

  test("the Home, Back and Forward buttons of the docs pages are in the Output bar too", async ({ page }) => {
    await pickTarget(page, "Documentation");
    await expect(page.locator("#outputPanel .panel-head > .page-nav .page-nav-btn")).toHaveCount(3);
    await expect(page.locator("#fileTabs")).toBeHidden();
  });
});
