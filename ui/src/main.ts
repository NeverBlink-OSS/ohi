// The playground's page: wires its parts together, and puts on screen what the address asks for.
import { IMPORTERS, importerById } from "./catalog/importers.js";
import { DEFAULT_TARGET_ID, TARGETS, targetById } from "./catalog/targets.js";
import "./chrome/help.js";
import "./chrome/repo-stats.js";
import "./chrome/splitter.js";
import "./chrome/theme.js";
import { pageMarkdown, scheduleGenerate, startWorker } from "./generation.js";
import { inputDoc } from "./input/documents.js";
import { $ } from "./lib/dom.js";
import { incomingImporter, incomingLink, incomingOhi, incomingTarget, syncLinkParams } from "./input/links.js";
import { loadOhiOrPrompt, loadOrPrompt, renderLoadLabels } from "./input/load-dialog.js";
import { pickOhiFormat } from "./input/ohi-search.js";
import { markInputShown, renderInputLabels, setInput, swapInput } from "./input/pane.js";
import { knownOptions, openShareLink, shareFragment, type SharedState } from "./input/share.js";
import { ohiChoices } from "./input/documents.js";
import { onCopyPage, onPageChanged } from "./output/page-view.js";
import { onIntermediateToggled, onReversed, renderPanelLabels, updateReverseButton } from "./output/panel.js";
import { onIntermediateTab } from "./output/view-tabs.js";
import {
  activeImporter,
  activeTarget,
  importerOptions,
  pickInput,
  pickOutput,
  state,
  targetOptions,
} from "./state.js";
import { renderOptions } from "./toolbar/option-fields.js";
import { Picker, type PickerItem } from "./toolbar/picker.js";

const LINKML: PickerItem = { id: null, label: "LinkML" };

const inputPicker = new Picker(
  $("inputCombo"),
  () => [LINKML, ...IMPORTERS],
  () => state.importerId,
  (id) => {
    pickInput(id);
    selectStep();
  },
);

const outputPicker = new Picker(
  $("targetCombo"),
  // LinkML is an output only when the input is not LinkML.
  () => (state.importerId === null ? TARGETS : [LINKML, ...TARGETS]),
  () => state.targetId,
  (id) => {
    pickOutput(id);
    selectStep();
  },
);

/** Everything that follows from the importer and the generator. */
function renderStep(): void {
  renderInputLabels();
  inputPicker.render();
  outputPicker.render();
  renderOptions();
  renderPanelLabels();
  renderLoadLabels();
  updateReverseButton();
}

/** Take a new importer or generator, including the input document that goes with it. */
function selectStep(): void {
  renderStep();
  swapInput();
  // The address bar names the steps as well, and `swapInput` does nothing when the document stays.
  syncLinkParams();
  scheduleGenerate(0);
}

onReversed((steps, text) => {
  pickInput(steps.importer?.id ?? null);
  pickOutput(steps.target?.id ?? null);

  // The output replaces the input.
  const doc = inputDoc();
  doc.text = text;
  doc.link = null;
  doc.remote = null;
  doc.ohi = null;
  selectStep();
});

onIntermediateToggled(() => {
  state.intermediate = state.intermediate === "closed" ? "shown" : "closed";
  renderPanelLabels();
  scheduleGenerate(0);
});

onIntermediateTab((pick) => {
  state.intermediate = pick === "own" ? "open" : pick === "intermediate" ? "shown" : "closed";
  renderPanelLabels();
  scheduleGenerate(0);
});

onPageChanged(() => scheduleGenerate(0));
onCopyPage(pageMarkdown);

/** Put the state that a share link carries on screen. */
function applySharedState(shared: SharedState): void {
  // An id this build does not know, from a newer playground, falls back to the default, and its
  // options are dropped.
  const importer = shared.i === undefined ? undefined : importerById(shared.i);
  pickInput(importer?.id ?? null);
  const target = targetById(shared.t ?? "");
  if (target) pickOutput(target.id);
  else if (!importer) pickOutput(DEFAULT_TARGET_ID);
  // Older links with only an importer have its options in `o`.
  const legacy = importer && shared.t === undefined && shared.io === undefined;
  const imported = activeImporter();
  if (imported) Object.assign(importerOptions(imported), knownOptions(imported, legacy ? shared.o : shared.io));
  const generator = activeTarget();
  if (generator) Object.assign(targetOptions(generator), knownOptions(generator, shared.o));
  renderStep();

  // The importer decides which document the link's text goes into, so it is set before the editor
  // shows that document.
  markInputShown();
  if (shared.u !== undefined) {
    void loadOrPrompt(shared.u);
  } else {
    const doc = inputDoc();
    doc.link = null;
    doc.remote = null;
    doc.ohi = null;
    setInput(shared.s ?? "");
    scheduleGenerate(0);
  }
}

// ── Start ────────────────────────────────────────────────────────────────

// A link may name the generator it was made from; an importer's own link is read further down,
// together with the input pane it belongs to.
const initialTarget = incomingTarget();
if (initialTarget) pickOutput(initialTarget.id);

// The editor was built from this document, so record it rather than swapping it back in.
markInputShown();
renderStep();

const initialShare = shareFragment();
const initialLink = incomingLink();
const initialOhi = incomingOhi();
if (initialShare !== null) {
  // Read once, then dropped from the address bar: it keeps the URL legible, and stops an
  // edit-then-reload resurrecting the state the link came with. The schema itself survives a
  // reload either way, through localStorage.
  const clean = new URL(location.href);
  clean.hash = "";
  history.replaceState(null, "", clean);
  startWorker();
  void openShareLink(initialShare, applySharedState);
} else if (initialLink === null && initialOhi === null) {
  // Starts the worker, which begins loading the LinkML bundle immediately. The request waits on
  // that load inside the worker, so the page is interactive while the multi-MB bundle parses.
  scheduleGenerate(0);
} else {
  // Same warm-up, minus the request: the download generates once it lands, so asking for a
  // generation here as well would parse the previous session's schema for nothing.
  startWorker();
  // The link may belong to an importer's pane, which has to be on screen before it loads.
  const importer = incomingImporter();
  if (importer) {
    pickInput(importer.id);
    // Without `target`, the output is the imported LinkML.
    if (initialTarget) pickOutput(initialTarget.id);
    renderStep();
    swapInput();
  }
  if (initialOhi) {
    // A format this pane cannot read falls back to the one it reads by default. A pane that reads
    // nothing from ohi.dev ignores the link.
    const choice = ohiChoices().find((c) => c.format === initialOhi.format) ?? ohiChoices()[0];
    if (choice) {
      pickOhiFormat(choice.format);
      void loadOhiOrPrompt(initialOhi.value, choice.format);
    } else {
      scheduleGenerate(0);
    }
  } else {
    void loadOrPrompt(initialLink!);
  }
}
