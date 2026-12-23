// What the playground is set to: the importer and the generator, their option values, and the
// page of the Docs target.
import { IMPORTERS, importerById } from "./catalog/importers.js";
import { optionDefault } from "./catalog/options.js";
import { DEFAULT_TARGET_ID, TARGETS, targetById } from "./catalog/targets.js";
import type { Importer, Kind, OptionValues, Step, Target } from "./catalog/types.js";
import type { OutputLang } from "./lib/editor.js";

/** The page of the Docs target that the page view starts at. */
export const INDEX_PAGE = "index.html";

export const state = {
  /** The importer that reads the input, or null when the input is a LinkML schema. */
  importerId: null as string | null,
  /** The generator, or null when the output is the imported LinkML. Never null without an importer. */
  targetId: DEFAULT_TARGET_ID as string | null,
  /** The last generator picked. The output goes back to it when the input is LinkML again. */
  lastTargetId: DEFAULT_TARGET_ID,
  /** The Intermediate LinkML tab, used when an importer and a generator are both picked: closed,
   * open, or open and showing. */
  intermediate: "closed" as "closed" | "open" | "shown",
  /** The page of the Docs target to show, such as `index.html` or `classes/person.html`. Kept while
   * the schema is edited, and back to the index when another schema is put in the input. */
  pagePath: INDEX_PAGE,
  /** The pages of the Docs target that Back goes to, the last one first. */
  pagesBack: [] as PageVisit[],
  /** The pages of the Docs target that Forward goes to, the last one first. */
  pagesForward: [] as PageVisit[],
};

/** A page of the Docs target that was left, and where it was scrolled to. */
export interface PageVisit {
  path: string;
  scrollTop: number;
}

/** Go back to the index of the Docs target, and forget the pages seen before, as when another
 * schema is put in the input. */
export function resetPages(): void {
  state.pagePath = INDEX_PAGE;
  state.pagesBack = [];
  state.pagesForward = [];
}

export function activeImporter(): Importer | null {
  return state.importerId === null ? null : importerById(state.importerId)!;
}

export function activeTarget(): Target | null {
  return state.targetId === null ? null : targetById(state.targetId)!;
}

/** Pick the importer, or null for LinkML. An importer's output is set to LinkML, and LinkML's to
 * the last generator picked. */
export function pickInput(importerId: string | null): void {
  state.importerId = importerId;
  state.targetId = importerId === null ? state.lastTargetId : null;
  state.intermediate = "closed";
}

/** Pick the generator, or null for the imported LinkML. */
export function pickOutput(targetId: string | null): void {
  state.targetId = targetId;
  if (targetId !== null) state.lastTargetId = targetId;
  else state.intermediate = "closed";
}

/** Generators and importers each have their own ids and the two sets overlap - "ossie" is both - so
 * anything stored per step is keyed by its kind as well. */
export function stepKey(kind: Kind, id: string): string {
  return `${kind}:${id}`;
}

function steps(kind: Kind): Step[] {
  return kind === "generator" ? TARGETS : IMPORTERS;
}

/** The option values of every generator and importer, by [[stepKey]]. */
export const optionValues: Record<string, OptionValues> = Object.fromEntries(
  (["importer", "generator"] as const).flatMap((kind) =>
    steps(kind).map((s) => [
      stepKey(kind, s.id),
      Object.fromEntries(s.options.map((o) => [o.key, optionDefault(o)])),
    ]),
  ),
);

export function importerOptions(importer: Importer): OptionValues {
  return optionValues[stepKey("importer", importer.id)]!;
}

export function targetOptions(target: Target): OptionValues {
  return optionValues[stepKey("generator", target.id)]!;
}

/** The language of what `step` writes, with its options as they are now. */
export function stepLang(step: Step, kind: Kind): OutputLang {
  return typeof step.lang === "function" ? step.lang(optionValues[stepKey(kind, step.id)]!) : step.lang;
}
