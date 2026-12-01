// Adds the link preview image to every docs page. Starlight already writes the other Open Graph
// tags and `twitter:card`. Also adds the FAQ page's questions as structured data.
import { defineRouteMiddleware } from '@astrojs/starlight/route-data';
import { faqPage } from './faq';
import { integrationSlug, ogImagePath } from './og/integrations';

export const onRequest = defineRouteMiddleware((context) => {
  const { entry, head } = context.locals.starlightRoute;
  if (entry.id === 'faq' && entry.body) {
    // `<` is escaped so no answer can end the script early.
    const json = JSON.stringify(faqPage(entry.body)).replaceAll('<', '\\u003c');
    head.push({ tag: 'script', attrs: { type: 'application/ld+json' }, content: json });
  }
  // A page can set its own image in its frontmatter `head`.
  const hasImage = head.some(({ tag, attrs }) => tag === 'meta' && attrs?.property === 'og:image');
  if (hasImage || context.site === undefined) return;

  const base = import.meta.env.BASE_URL.replace(/\/$/, '');
  const image = new URL(base + ogImagePath(entry.id), context.site).href;
  const alt =
    integrationSlug(entry.id) === null
      ? 'ohi.dev: Find and reuse ontologies'
      : `${entry.data.title}, an integration guide on ohi.dev`;
  const meta = (property: string, content: string) =>
    head.push({ tag: 'meta', attrs: { property, content }, content: '' });
  meta('og:image', image);
  meta('og:image:type', 'image/png');
  meta('og:image:width', '1200');
  meta('og:image:height', '630');
  meta('og:image:alt', alt);
});
