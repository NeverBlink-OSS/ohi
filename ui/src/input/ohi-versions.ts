// How the load dialog groups ohi.dev search hits into ontologies and their versions. Kept apart
// from ohi-search.ts, which wires up the page when imported, so the tests can run it.
import type { SearchHit } from "@neverblink/ohi";

/** What separates a revision's original version from its id: `1.0-revision-2026-12-01`. */
const REVISION_SEPARATOR = "-revision-";

/** The releases of one ontology among the hits, latest first. */
export interface OhiGroup {
  key: string;
  /** One hit per version: its newest revision, or the version itself when it has none. */
  versions: SearchHit[];
}

/** The version a hit is or revises: `1.0` for both `1.0` and `1.0-revision-2026-12-01`. Older SDKs
 * don't type `original_version`, and older hubs don't send it, so the label is the fallback. */
export function revisedVersion(hit: SearchHit): string {
  const original: unknown = hit.original_version;
  if (typeof original === "string" && original.trim() !== "") return original;
  const at = hit.version.lastIndexOf(REVISION_SEPARATOR);
  return at > 0 ? hit.version.slice(0, at) : hit.version;
}

/** Highest version label first, digits compared as numbers, so a revision comes before the version it
 * revises, and a later revision before an earlier one. */
function byNewestVersion(a: SearchHit, b: SearchHit): number {
  return b.version.localeCompare(a.version, "en", { numeric: true });
}

/** One group per `namespace/name`, in the order the search ranked them. A revision is a fix of a
 * version, not a version of its own, so each version is listed once, at its newest revision. "Latest"
 * is the highest version label rather than the last one published: older releases can be indexed
 * later. */
export function groupHits(hits: SearchHit[]): OhiGroup[] {
  const groups = new Map<string, Map<string, SearchHit>>();
  for (const hit of hits) {
    const key = `${hit.namespace}/${hit.name}`;
    let versions = groups.get(key);
    if (!versions) groups.set(key, (versions = new Map()));
    const version = revisedVersion(hit);
    const kept = versions.get(version);
    if (!kept || byNewestVersion(hit, kept) < 0) versions.set(version, hit);
  }
  return [...groups].map(([key, versions]) => ({ key, versions: [...versions.values()].sort(byNewestVersion) }));
}
