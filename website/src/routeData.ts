import { defineRouteMiddleware, type StarlightRouteData } from '@astrojs/starlight/route-data';
import { faqPage } from './faq';

type Entry = StarlightRouteData['sidebar'][number];

const overview = '/docs/metamodel/';

/** Adds the FAQ page's questions as structured data. Outside the metamodel pages, the sidebar links
 * only to the metamodel overview, not to all 300+ element pages. */
export const onRequest = defineRouteMiddleware((context) => {
  const route = context.locals.starlightRoute;
  if (route.entry.id === 'faq' && route.entry.body) {
    // `<` is escaped so no answer can end the script early.
    const json = JSON.stringify(faqPage(route.entry.body)).replaceAll('<', '\\u003c');
    route.head.push({ tag: 'script', attrs: { type: 'application/ld+json' }, content: json });
  }
  if (route.id === 'metamodel' || route.id.startsWith('metamodel/')) return;

  const collapse = (entry: Entry): Entry => {
    if (entry.type !== 'group') return entry;
    if (entry.label === 'Metamodel reference') {
      return { type: 'link', label: entry.label, href: overview, isCurrent: false, badge: undefined, attrs: {} };
    }
    return { ...entry, entries: entry.entries.map(collapse) };
  };
  route.sidebar = route.sidebar.map(collapse);

  // Otherwise the page after the metamodel links back to the last element page
  const { prev } = route.pagination;
  if (prev?.href.startsWith(overview)) route.pagination.prev = { ...prev, label: 'Metamodel reference', href: overview };
});
