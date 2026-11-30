/** Docs pages under integrations/ get their own link preview card. Others use public/og.png. */
const PREFIX = 'integrations/';

/** The page's slug under integrations/, or null if the page is not an integration guide. */
export function integrationSlug(entryId: string): string | null {
  return entryId.startsWith(PREFIX) ? entryId.slice(PREFIX.length) : null;
}

/** Path of a page's link preview image, without the base path. */
export function ogImagePath(entryId: string): string {
  const slug = integrationSlug(entryId);
  return slug === null ? '/og.png' : `/${PREFIX}${slug}/og.png`;
}
