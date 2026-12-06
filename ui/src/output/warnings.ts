// A generator's output with what it could not express, behind a Code/warnings tab pair.
import type { GeneratorWarning } from "../linkml";
import type { OutputLang } from "../lib/editor.js";
import { $ } from "../lib/dom.js";
import { $outputEditorHost } from "./output-editor.js";
import { activate, type OutputView } from "./panel.js";
import { showText } from "./text-view.js";
import { TwinTabs } from "./view-tabs.js";

const $warningsView = $("warningsView");

const tabs = new TwinTabs("", $warningsView, () => tabs.showHalf(), true);

// The warnings as text, for Copy on their tab
let lines: string | null = null;

const warningsView: OutputView = {
  hide() {
    $warningsView.hidden = true;
    $warningsView.replaceChildren();
    lines = null;
    tabs.clear();
    $outputEditorHost.hidden = false;
  },
  copyText: () => (tabs.code ? null : lines),
};

/** Show `text`, with a second tab for `warnings` if there are any. */
export function showWithWarnings(text: string, lang: OutputLang, warnings: GeneratorWarning[]): void {
  if (warnings.length === 0) {
    showText(text, lang);
    return;
  }
  activate(warningsView);
  const count = warnings.reduce((n, w) => n + w.places.length, 0);
  tabs.setLabel(
    `${count} ${count === 1 ? "warning" : "warnings"} of ${warnings.length} ${warnings.length === 1 ? "kind" : "kinds"}`,
  );
  $warningsView.replaceChildren(
    ...warnings.map((w) => {
      const item = document.createElement("li");
      const kind = document.createElement("strong");
      kind.textContent = w.kind;
      item.append(kind, `: ${w.places.join(", ")}`);
      return item;
    }),
  );
  lines = warnings.map((w) => `${w.kind}: ${w.places.join(", ")}`).join("\n");
  tabs.setCode(text, lang);
  tabs.showTabs();
  tabs.showHalf();
}
