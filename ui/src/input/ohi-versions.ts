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

/** The previous version of a hit, from its `previous`. Undefined for the first version of an ontology and
 * for versions published before the hub had `previous`. The SDK doesn't type it yet. */
function previousVersion(hit: SearchHit): string | undefined {
  const previous: unknown = (hit as { previous?: unknown }).previous;
  return typeof previous === "string" && previous.trim() !== "" ? previous : undefined;
}

/** Highest version label first, digits compared as numbers, so a revision comes before the version it
 * revises, and a later revision before an earlier one. */
function byNewestVersion(a: SearchHit, b: SearchHit): number {
  return b.version.localeCompare(a.version, "en", { numeric: true });
}

/** Orders one hit per version newest first, along the publisher's `previous` chain.
 *
 * A chain starts at a version that no other version follows and goes back along `previous`. Versions
 * outside the chain come after it, as chains of their own. Releases that name a previous version go
 * first, because only the ones published before the hub had `previous` lack it. Otherwise the
 * highest label goes first. So with a hub that doesn't send `previous`, the order is by label. */
function newestFirst(hits: SearchHit[]): SearchHit[] {
  const byVersion = new Map(hits.map((hit) => [revisedVersion(hit), hit]));
  const left = new Set(byVersion.keys());
  const order: SearchHit[] = [];
  while (left.size > 0) {
    const followed = new Set([...left].map((version) => previousVersion(byVersion.get(version)!)));
    const starts = [...left].map((version) => byVersion.get(version)!).filter((hit) => !followed.has(revisedVersion(hit)));
    // Versions that form a loop have no start, so the chain starts at any of them
    const candidates = starts.length > 0 ? starts : [...left].map((version) => byVersion.get(version)!);
    const lacksPrevious = (hit: SearchHit) => (previousVersion(hit) === undefined ? 1 : 0);
    const start = candidates.sort((a, b) => lacksPrevious(a) - lacksPrevious(b) || byNewestVersion(a, b))[0]!;
    let next: string | undefined = revisedVersion(start);
    while (next !== undefined && left.has(next)) {
      const hit = byVersion.get(next)!;
      left.delete(next);
      order.push(hit);
      next = previousVersion(hit);
    }
  }
  return order;
}

/** One group per `namespace/name`, in the order the search ranked them. A revision is a fix of a
 * version, not a version of its own, so each version is listed once, at its newest revision. The
 * versions are in the publisher's order, as `newestFirst` gives. */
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
  return [...groups].map(([key, versions]) => ({ key, versions: newestFirst([...versions.values()]) }));
}
