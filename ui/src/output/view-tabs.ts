// The tab bar above the output: a generator's files, or the two halves of a view that has a Code
// twin, such as Diagram/Code. Plus the Intermediate LinkML tab, while it is open.
import type { OutputLang } from "../lib/editor.js";
import { setOutput } from "../lib/editor.js";
import { $ } from "../lib/dom.js";
import { activeTarget, state } from "../state.js";
import { $outputEditorHost, outputView, whenOutputInView } from "./output-editor.js";
import { showsCode } from "./panel.js";

const $fileTabs = $("fileTabs");

// On a phone, the two halves of a view move out of the tab bar into the Output bar, as a two-way
// switch, which saves the row the tab bar would take. A generator's files stay in the tab bar, even
// when there are two of them. Matches the narrow layout in styles.css.
const narrowLayout = matchMedia("(max-width: 640px)");
const $outputHead = $("outputPanel").querySelector<HTMLElement>(".panel-head")!;
/** Whether the tab bar holds the two halves of a view, rather than a generator's files. */
let tabsAreViews = false;
/** Buttons that the tab bar holds instead of tabs, such as the page view's Home, Back and Forward. */
let buttons: HTMLElement | null = null;

/** Whether the Intermediate LinkML tab is in the tab bar. */
function intermediateOpen(): boolean {
  return state.intermediate !== "closed";
}

/** Called when a tab is picked while the Intermediate LinkML tab is open: `own` for the
 * generator's tab, `intermediate` for the Intermediate LinkML tab, `close` for its × button. */
let onIntermediatePick: (pick: "own" | "intermediate" | "close") => void = () => {};

export function onIntermediateTab(handler: typeof onIntermediatePick): void {
  onIntermediatePick = handler;
}

function placeTabs(): void {
  // With the Intermediate LinkML tab, the tabs don't fit in a switch.
  const inHead = tabsAreViews && narrowLayout.matches && !intermediateOpen();
  $fileTabs.classList.toggle("file-tabs--switch", inHead);
  const title = $outputHead.querySelector(".panel-title")!;
  const after = inHead ? title : $outputHead;
  if ($fileTabs.previousElementSibling !== after) after.after($fileTabs);
  // The buttons go in the Output bar on any screen, and the empty tab bar is left out.
  if (buttons) {
    if (buttons.previousElementSibling !== title) title.after(buttons);
    $fileTabs.hidden = !intermediateOpen();
  }
}
narrowLayout.addEventListener("change", placeTabs);

/** Fill the tab bar with a button for each of `labels`, the one at `active` marked, and the
 * Intermediate LinkML tab if it is open. */
function fillTabs(labels: string[], active: string | null, pick: (label: string, btn: HTMLElement) => void): void {
  buttons?.remove();
  buttons = null;
  $fileTabs.innerHTML = "";
  const shown = state.intermediate === "shown";
  // With the Intermediate LinkML tab open, the generator gets a tab even if its view has none. While
  // the Intermediate LinkML shows, the generator's tabs collapse into one.
  const single = intermediateOpen() && (shown || labels.length === 0);
  for (const label of single ? [activeTarget()!.label] : labels) {
    const btn = document.createElement("button");
    const on = single ? !shown : label === active;
    btn.className = "file-tab" + (on ? " file-tab--active" : "");
    btn.textContent = label;
    btn.addEventListener("click", () => {
      if (shown) onIntermediatePick("own");
      else if (!single) pick(label, btn);
    });
    $fileTabs.appendChild(btn);
  }
  if (intermediateOpen()) {
    const tab = document.createElement("button");
    tab.className = "file-tab" + (shown ? " file-tab--active" : "");
    tab.textContent = "Intermediate LinkML";
    tab.addEventListener("click", () => {
      if (!shown) onIntermediatePick("intermediate");
    });
    const close = document.createElement("button");
    close.className = "file-tab-close";
    close.title = "Close the intermediate LinkML";
    close.setAttribute("aria-label", "Close the intermediate LinkML");
    close.textContent = "×";
    close.addEventListener("click", () => onIntermediatePick("close"));
    $fileTabs.append(tab, close);
  }
  placeTabs();
}

/** Take the tab bar off screen, for a view that has no tabs. */
export function hideTabs(): void {
  tabsAreViews = false;
  fillTabs([], null, () => {});
  $fileTabs.hidden = !intermediateOpen();
}

/** Put `bar`, a group of buttons, in the Output bar instead of tabs. */
export function showButtons(bar: HTMLElement): void {
  tabsAreViews = false;
  fillTabs([], null, () => {});
  buttons = bar;
  $fileTabs.hidden = false;
  placeTabs();
}

/** A tab for each of a generator's files, called `names`, with the one called `active` marked. The
 * bar is left out when there is only one file. */
export function showFileTabs(names: string[], active: string | null, pick: (name: string) => void): void {
  tabsAreViews = false;
  fillTabs(names, active, pick);
  $fileTabs.hidden = names.length <= 1 && !intermediateOpen();
}

/** The two halves of a view with a Code twin: its own element, and the output editor with the
 * code it was made from.
 *
 * Which half is showing is kept across results, so typing in the schema does not throw you back to
 * the other one. The output editor gets the code only when the Code half is opened: an update makes
 * the editor read the selection, and if the other half is showing, the browser then has to lay it
 * out first, which takes seconds for a large page. */
export class TwinTabs {
  /** Whether the Code half is showing. */
  code: boolean;
  private text: string | null = null;
  private lang: OutputLang = "text";
  /** Whether the output editor holds older code than [[text]]. */
  private behind = false;

  /**
   * @param label what the view's own half is called, such as "Diagram"
   * @param view the element of the view's own half
   * @param switched what to do once the user has switched halves
   * @param codeFirst whether the Code tab comes first and shows first
   */
  constructor(
    private label: string,
    private readonly view: HTMLElement,
    private readonly switched: () => void,
    private readonly codeFirst = false,
  ) {
    this.code = codeFirst;
  }

  /** Rename the view's own half, before [[showTabs]]. */
  setLabel(label: string): void {
    this.label = label;
  }

  /** Put the two tabs in the tab bar. */
  showTabs(): void {
    tabsAreViews = true;
    const labels = this.codeFirst ? ["Code", this.label] : [this.label, "Code"];
    fillTabs(labels, this.code ? "Code" : this.label, (label, btn) => {
      const code = label === "Code";
      if (code === this.code) return;
      this.code = code;
      for (const other of $fileTabs.querySelectorAll(".file-tab")) {
        other.classList.toggle("file-tab--active", other === btn);
      }
      this.switched();
    });
    $fileTabs.hidden = false;
  }

  /** The code that the Code half shows. */
  setCode(text: string, lang: OutputLang): void {
    this.text = text;
    this.lang = lang;
    this.behind = true;
  }

  /** Show the half that [[code]] says. Returns whether that is the view's own half. */
  showHalf(): boolean {
    showsCode(this.code);
    if (!this.code) {
      $outputEditorHost.hidden = true;
      this.view.hidden = false;
      return true;
    }
    this.view.hidden = true;
    $outputEditorHost.hidden = false;
    if (this.behind) {
      this.behind = false;
      setOutput(outputView, "", "text");
      whenOutputInView(() => {
        if (this.text !== null && this.code) setOutput(outputView, this.text, this.lang);
        else this.behind = this.text !== null;
      });
    }
    return false;
  }

  /** Forget the code, as the view is going off screen. */
  clear(): void {
    this.text = null;
    this.behind = false;
  }
}
