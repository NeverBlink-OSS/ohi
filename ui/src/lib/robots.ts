import { CAMPAIGN_PARAMS } from "./analytics.js";

/**
 * Whether search engines should leave the playground at `href` out of their index: when its query
 * loads a schema or picks a step. Google indexes each such link as a page of its own, despite the
 * canonical link to the bare playground.
 */
export function noindex(href: string): boolean {
  return [...new URL(href).searchParams.keys()].some((key) => !CAMPAIGN_PARAMS.test(key));
}
