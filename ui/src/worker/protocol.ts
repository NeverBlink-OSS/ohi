// The messages between the page and the generation worker (see worker.ts).
import type { GeneratorWarning } from "../linkml";
import type { BuildInfo, OptionValues, TargetResult } from "../catalog/types.js";

/** A generator or importer, and the option values to run it with. */
export interface StepCall {
  id: string;
  options: OptionValues;
}

export interface ConvertRequest {
  id: number;
  /** The LinkML schema, or the document to import. */
  input: string;
  /** The importer that reads `input`, or null when it is a LinkML schema. */
  importer: StepCall | null;
  /** The generator to run on the schema, or null for the imported LinkML as text. */
  target: StepCall | null;
  /** For the Docs target, the page to write. This is an HTML page to show, such as
   * `classes/person.html`, or a Markdown page to copy, such as `classes/person.md`. */
  page?: string;
}

/** How the UI should render `result`: as editor text, as the Scala file tabs, as the report view, as
 * a Mermaid diagram, as a page of the Docs target, or as the statistics tables. */
export type ResultKind = "text" | "files" | "report" | "diagram" | "page" | "stats";

export type ConvertResponse =
  | {
      id: number;
      ok: true;
      /** Echoed back so the UI renders with what was asked for, not what is selected now. */
      targetId: string | null;
      kind: ResultKind;
      result: TargetResult;
      /** Time spent parsing or importing the schema: null when the cached one was reused. */
      loadMs: number | null;
      genMs: number;
      /** For a `page`, the page that `result` holds. */
      page?: {
        path: string;
        /** Whether the documentation has the page. If not, `result` is empty. */
        found: boolean;
        /** Whether the page came from the worker's cache. */
        cached: boolean;
      };
      /** Set when the schema failed to load at all, so the report is a failure rather than a result. */
      fatal?: true;
      /** What a generator with `warns` could not express. */
      warnings?: GeneratorWarning[];
    }
  | { id: number; ok: false; error: string };

/** Sent once, unprompted, when the bundle finishes loading. Every other message answers a request,
 * so the UI tells the two apart by looking for `build`. */
export interface BuildMessage {
  build: BuildInfo;
}

export type WorkerMessage = ConvertResponse | BuildMessage;
