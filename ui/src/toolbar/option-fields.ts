// The option widgets of the importer and the generator, and on a phone the popup that holds them.
import { TEXT_OPTIONS } from "../catalog/importers.js";
import type { Option, OptionValues, Step } from "../catalog/types.js";
import { scheduleGenerate } from "../generation.js";
import { $ } from "../lib/dom.js";
import { activeImporter, activeTarget, importerOptions, targetOptions } from "../state.js";

const $optionsRow = $("optionsRow");
const $settingsToggle = $<HTMLButtonElement>("settingsToggle");
const $settingsPanel = $("settingsPanel");

/** The widgets on screen, so [[updateOptionVisibility]] can reach them. */
let optionFields: { opt: Option; values: OptionValues; field: HTMLElement }[] = [];

/** Some options only mean anything alongside another - the tree root is dead weight unless the
 * pruning mode is tree-root. Hidden rather than rebuilt, so showing or hiding one never takes
 * focus away from the widget that is being used. */
function updateOptionVisibility(): void {
  for (const { opt, values, field } of optionFields) {
    field.hidden = opt.showIf !== undefined && !opt.showIf(values);
  }
}

export function renderOptions(): void {
  $optionsRow.innerHTML = "";
  optionFields = [];
  const importer = activeImporter();
  const target = activeTarget();
  const groups: { step: Step; key: string; options: Option[]; values: OptionValues }[] = [];
  if (importer) {
    // With a generator after the importer, the imported text isn't shown, so its options are hidden.
    const options = target ? importer.options.filter((o) => !TEXT_OPTIONS.includes(o.key)) : importer.options;
    groups.push({ step: importer, key: `importer-${importer.id}`, options, values: importerOptions(importer) });
  }
  if (target) {
    groups.push({ step: target, key: `generator-${target.id}`, options: target.options, values: targetOptions(target) });
  }

  for (const group of groups.filter((g) => g.options.length)) {
    if (optionFields.length) {
      const divider = document.createElement("span");
      divider.className = "opt-divider";
      divider.setAttribute("aria-hidden", "true");
      divider.textContent = "›";
      $optionsRow.appendChild(divider);
    }
    const head = document.createElement("div");
    head.className = "opt-group-head";
    head.textContent = group.step.label;
    $optionsRow.appendChild(head);
    for (const opt of group.options) {
      const field = optionField(opt, group.values, `opt-${group.key}-${opt.key}`);
      $optionsRow.appendChild(field);
      optionFields.push({ opt, values: group.values, field });
    }
  }

  updateOptionVisibility();
}

/** The widget of `opt`, which keeps `values` up to date. */
function optionField(opt: Option, values: OptionValues, id: string): HTMLElement {
  const field = document.createElement("div");
  field.className = "opt-field";

  if (opt.type === "checkbox") {
    field.innerHTML = `<input type="checkbox" id="${id}"><label for="${id}">${opt.label}</label>`;
    const input = field.querySelector("input")!;
    input.checked = !!values[opt.key];
    if (opt.title) field.title = opt.title;
    input.addEventListener("change", () => {
      values[opt.key] = input.checked;
      updateOptionVisibility();
      scheduleGenerate();
    });
  } else if (opt.type === "select") {
    const select = document.createElement("select");
    select.id = id;
    for (const choice of opt.choices ?? []) {
      const o = document.createElement("option");
      o.value = choice;
      o.textContent = opt.choiceLabel?.(choice) ?? choice;
      select.appendChild(o);
    }
    select.value = String(values[opt.key]);
    const label = document.createElement("label");
    label.htmlFor = id;
    label.textContent = opt.label;
    field.append(label, select);
    select.addEventListener("change", () => {
      values[opt.key] = select.value;
      updateOptionVisibility();
      scheduleGenerate();
    });
  } else {
    const input = document.createElement("input");
    input.type = opt.type;
    input.id = id;
    input.value = String(values[opt.key]);
    if (opt.placeholder) input.placeholder = opt.placeholder;
    const label = document.createElement("label");
    label.htmlFor = id;
    label.textContent = opt.label;
    field.append(label, input);
    input.addEventListener("input", () => {
      values[opt.key] = input.value;
      updateOptionVisibility();
      scheduleGenerate();
    });
  }
  return field;
}

// The popup that holds them on a phone

function settingsOpen(): boolean {
  return $settingsPanel.classList.contains("settings-panel--open");
}

function setSettingsOpen(open: boolean): void {
  $settingsPanel.classList.toggle("settings-panel--open", open);
  $settingsToggle.setAttribute("aria-expanded", String(open));
}

$settingsToggle.addEventListener("click", () => setSettingsOpen(!settingsOpen()));

// Close on a press anywhere outside the button and the popup.
document.addEventListener("pointerdown", (e) => {
  const target = e.target as Node;
  if (settingsOpen() && !$settingsPanel.contains(target) && !$settingsToggle.contains(target))
    setSettingsOpen(false);
});

$settingsPanel.addEventListener("keydown", (e) => {
  if (e.key !== "Escape") return;
  setSettingsOpen(false);
  $settingsToggle.focus();
});
