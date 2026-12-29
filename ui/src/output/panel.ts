// The output panel: which view is on screen, and the buttons in its bar: Copy, convert back,
// Intermediate LinkML and the generator's docs link. Also the importer's docs link in the input bar.
import { IMPORTERS } from "../catalog/importers.js";
import { targetById } from "../catalog/targets.js";
import type { Importer, Step, Target } from "../catalog/types.js";
import { $, flashDone } from "../lib/dom.js";
import { activeImporter, activeTarget, state } from "../state.js";
import { outputView } from "./output-editor.js";

const $outputPanel = $("outputPanel");
const $outputSub = $("outputSub");
const $outputHelp = $<HTMLAnchorElement>("outputHelp");
const $inputHelp = $<HTMLAnchorElement>("inputHelp");
const $intermediateToggle = $<HTMLButtonElement>("intermediateToggle");
const $copyOutput = $<HTMLButtonElement>("copyOutput");
const $reverseOutput = $<HTMLButtonElement>("reverseOutput");

/** One of the ways the output panel shows a result: as text, a report, a diagram and so on. */
export interface OutputView {
  /** Take the view off screen, and forget what it showed. */
  hide(): void;
  /** Returns the text to copy while the view is on screen, or null to copy the text of the output
   * editor. Returns a promise if the text is generated only when Copy is clicked. */
  copyText(): string | null | Promise<string | null>;
}

let current: OutputView | null = null;

/** Make `view` the one on screen, hiding the one that was. Each view calls this first when it shows
 * something. Showing the same view again keeps what it remembers, such as where it is scrolled to. */
export function activate(view: OutputView): void {
  if (current !== view) current?.hide();
  current = view;
  outputView.dom.classList.remove("cm-output--error");
  showsCode(true);
}

/** Whether the half of the view on screen is code, rather than a page, a diagram or tables. On a
 * phone, Copy is left out of the Output bar while it is not, as the bar has too much in it. */
export function showsCode(code: boolean): void {
  $outputPanel.classList.toggle("panel--visual", !code);
}

$copyOutput.addEventListener("click", async () => {
  const text = current?.copyText() ?? outputView.state.doc.toString();
  if (!text) return;
  try {
    if (typeof text === "string") await navigator.clipboard.writeText(text);
    else await copyLater(text);
    flashDone($copyOutput, "Copied!");
  } catch {
    /* clipboard permission denied, or nothing to copy – nothing sensible to do */
  }
});

/** Copy the text that `text` resolves to. Fails if it resolves to nothing.
 *
 * A `ClipboardItem` accepts a promise, so the browser still counts the copy as part of the click.
 * Safari rejects `writeText` after the click has ended. */
async function copyLater(text: Promise<string | null>): Promise<void> {
  const made = text.then((t) => {
    if (!t) throw new Error("Nothing to copy");
    return t;
  });
  if (typeof ClipboardItem === "undefined") {
    await navigator.clipboard.writeText(await made);
    return;
  }
  const blob = made.then((t) => new Blob([t], { type: "text/plain" }));
  await navigator.clipboard.write([new ClipboardItem({ "text/plain": blob })]);
}

/** Point `link` at the docs page of `step`, or hide it when there is no step. */
function helpLink(link: HTMLAnchorElement, step: Step | null): void {
  link.hidden = step === null;
  if (!step) return;
  link.href = `https://linkml.ohi.dev/docs/${step.docs}`;
  link.title = `${step.label} documentation`;
  link.setAttribute("aria-label", `${step.label} documentation (opens in a new tab)`);
}

/** Update the panel labels and buttons for the current importer and generator. */
export function renderPanelLabels(): void {
  helpLink($inputHelp, activeImporter());
  helpLink($outputHelp, activeTarget());
  $outputSub.textContent = state.targetId === null ? "LinkML" : "";
  const chain = state.importerId !== null && state.targetId !== null;
  $intermediateToggle.hidden = !chain;
  const open = state.intermediate !== "closed";
  $intermediateToggle.setAttribute("aria-pressed", String(open));
  const label = open ? "Close the intermediate LinkML" : "Show the intermediate LinkML";
  $intermediateToggle.title = label;
  $intermediateToggle.setAttribute("aria-label", label);
}

/** Called when the Intermediate LinkML button is clicked. */
let onIntermediate: () => void = () => {};

export function onIntermediateToggled(handler: () => void): void {
  onIntermediate = handler;
}

$intermediateToggle.addEventListener("click", () => onIntermediate());

// ── Converting the output back ───────────────────────────────────────────

/** The input and output after converting back: the importer that reads the current output, and
 * the generator that writes the current input's format. Null means LinkML. Undefined when there is
 * no such importer or generator. */
function reverseSteps(): { importer: Importer | null; target: Target | null } | undefined {
  const importer = state.targetId === null
    ? null
    : IMPORTERS.find((i) => i.reverses?.includes(state.targetId!));
  if (importer === undefined) return undefined;
  let target: Target | null = null;
  if (state.importerId !== null) {
    const reverses = activeImporter()!.reverses ?? [];
    // Prefer the last generator used, as the input may have come from it. In a chain the last
    // generator is the current output, so it doesn't count.
    const last = state.targetId === null ? state.lastTargetId : undefined;
    const id = last !== undefined && reverses.includes(last) ? last : reverses[0];
    if (id === undefined) return undefined;
    target = targetById(id)!;
  }
  return { importer, target };
}

/** The output as it would be handed over, while there is one to hand over. */
let reversibleOutput: string | null = null;

/** Called when the user converts the output back. */
let onReverse: (steps: { importer: Importer | null; target: Target | null }, text: string) => void = () => {};

export function onReversed(handler: typeof onReverse): void {
  onReverse = handler;
}

export function setReversibleOutput(text: string | null): void {
  reversibleOutput = text;
  updateReverseButton();
}

export function updateReverseButton(): void {
  const steps = reverseSteps();
  $reverseOutput.hidden = steps === undefined || reversibleOutput === null;
  if ($reverseOutput.hidden) return;
  const label = `Convert back to ${steps!.target?.label ?? "LinkML"}`;
  $reverseOutput.title = label;
  $reverseOutput.setAttribute("aria-label", label);
}

$reverseOutput.addEventListener("click", () => {
  const steps = reverseSteps();
  if (steps && reversibleOutput !== null) onReverse(steps, reversibleOutput);
});
