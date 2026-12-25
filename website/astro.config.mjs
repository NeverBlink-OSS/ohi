// @ts-check
// The LinkML docs site, published under https://linkml.ohi.dev/docs/. Run it from the repository
// root with Mill, which installs the npm dependencies first:
//   ./mill website.serve      # dev server (`npm run dev`)
//   ./mill website.build      # build into dist/, as CI does (`npm run build`)
//   ./mill website.preview    # build, then serve dist/ with search (`npm run preview`)
// `./mill ui.site` and `./mill ui.serve` build it as part of the whole site.
import fs from 'node:fs';
import { defineConfig } from 'astro/config';
import sitemap from '@astrojs/sitemap';
import starlight from '@astrojs/starlight';
import starlightLinksValidator from 'starlight-links-validator';
import starlightLlmsTxt from 'starlight-llms-txt';

const repoUrl = 'https://github.com/NeverBlink-OSS/ohi';

const sidebar = [
  { label: 'Welcome', link: '/' },
  { label: 'Getting started', items: ['getting-started/install', 'getting-started/first-steps', 'getting-started/cli-reference', 'getting-started/verifying-downloads', 'faq'] },
  { label: 'Guides', items: ['guides/validation', 'guides/validating-data', 'guides/validating-in-ci', 'guides/import-maps', 'guides/using-ohi-dev-ontologies', 'guides/chaining', 'guides/property-graphs', 'guides/switching-from-linkml-python'] },
  { label: 'Schemas', items: ['curies', 'slot-usage-inheritance'] },
  {
    label: 'Generators',
    items: [
      'generators',
      { label: 'Schemas', items: ['generators/json-schema', 'generators/graphql', 'generators/frictionless', 'generators/shacl', 'generators/jsonld-context'] },
      { label: 'Ontologies', items: ['generators/owl', 'generators/rdfs', 'generators/ossie', 'generators/neo4j-ontology', 'generators/okf'] },
      { label: 'Code', items: ['generators/pydantic', 'generators/typescript', 'generators/java', 'generators/kotlin', 'generators/rust', 'generators/scala'] },
      { label: 'Docs', items: ['generators/docs', 'generators/er-diagram'] },
      { label: 'Schema tools', items: ['generators/linkml', 'generators/stats', 'generators/translation'] },
      'langstring',
      'tree-root-as',
    ],
  },
  { label: 'Importers', items: ['importers', 'importers/owl', 'importers/ossie', 'importers/neo4j-ontology', 'importers/shacl'] },
  {
    label: 'Reference',
    items: [
      'implementation-differences',
      'python-bindings',
      'rust-bindings',
      // Only shown in full on the metamodel pages, see src/routeData.ts
      {
        label: 'Metamodel reference',
        collapsed: true,
        items: [
          { label: 'Overview', slug: 'metamodel' },
          ...['classes', 'slots', 'enums', 'types', 'subsets'].map((kind) => ({
            label: kind[0].toUpperCase() + kind.slice(1),
            collapsed: true,
            items: [{ autogenerate: { directory: `metamodel/${kind}` } }],
          })),
        ],
      },
      'benchmarks',
    ],
  },
  { label: 'Playground', link: 'https://linkml.ohi.dev/playground/', attrs: { target: '_blank' } },
];

// Every page has to be in the sidebar, or it could only be found through search
const pagesDir = new URL('./src/content/docs/', import.meta.url);
const files = fs
  .readdirSync(pagesDir, { encoding: 'utf8', recursive: true })
  .filter((file) => /\.mdx?$/.test(file))
  .map((file) => file.replaceAll('\\', '/'));
const pages = files.map((file) => file.replace(/\.mdx?$/, '').replace(/\/index$/, ''));
/**
 * The sidebar entries under these items, with groups opened up.
 * @param {any[]} items
 * @returns {any[]}
 */
const entries = (items) => items.flatMap((item) => (item.items ? entries(item.items) : [item]));
const inSidebar = new Set(['index', ...entries(sidebar)]);
// The metamodel pages are generated, and the sidebar lists their folders
const missing = pages.filter((page) => !inSidebar.has(page) && !page.startsWith('metamodel'));
if (missing.length > 0) {
  throw new Error(`Add these pages to the sidebar in website/astro.config.mjs: ${missing.join(', ')}`);
}

// The heading of an importer or generator page ends in "importer" or "generator", and the sidebar
// shows it without that word
const misnamed = files
  .filter((file) => /^(importers|generators)\/[^/]+\.mdx?$/.test(file) && !/\/index\.mdx?$/.test(file))
  .filter((file) => {
    const kind = file.startsWith('importers/') ? 'importer' : 'generator';
    const frontmatter = fs.readFileSync(new URL(file, pagesDir), 'utf8').split('\n---')[0];
    const title = frontmatter.match(/^title: (.*)$/m)?.[1]?.trim();
    const label = frontmatter.match(/^sidebar:\n  label: (.*)$/m)?.[1]?.trim();
    return label === undefined || title !== `${label} ${kind}`;
  });
if (misnamed.length > 0) {
  throw new Error(
    'End the title of these pages in "importer" or "generator", and set sidebar.label to the ' +
      `title without it: ${misnamed.join(', ')}`,
  );
}

// Every generator and importer needs a page, which shows its examples and options
/** @type {{ functions: { page: string }[] }} */
const converters = JSON.parse(fs.readFileSync(new URL('./src/generated/converters.json', import.meta.url), 'utf8'));
const withoutPage = converters.functions.filter((f) => !pages.includes(f.page));
if (withoutPage.length > 0) {
  throw new Error(`Add a page for each of these: ${withoutPage.map((f) => `src/content/docs/${f.page}.mdx`).join(', ')}`);
}

/** Copies the playground's favicon and fonts into public/, so the docs look the same (see
 * src/styles/theme.css). */
const playgroundAssets = {
  name: 'playground-assets',
  hooks: {
    'astro:config:setup': () => {
      const ui = new URL('../ui/public/', import.meta.url);
      const pub = new URL('./public/', import.meta.url);
      fs.cpSync(new URL('favicon.svg', ui), new URL('favicon.svg', pub));
      fs.cpSync(new URL('fonts/', ui), new URL('fonts/', pub), { recursive: true });
    },
  },
};

export default defineConfig({
  site: 'https://linkml.ohi.dev',
  base: '/docs',
  trailingSlash: 'always',
  // Pages that moved
  redirects: {
    '/owl/': '/docs/generators/owl/',
    '/pydantic/': '/docs/generators/pydantic/',
    '/typescript/': '/docs/generators/typescript/',
    '/docs/': '/docs/generators/docs/',
    '/ossie-mapping/': '/docs/generators/ossie/',
    '/verifying-downloads/': '/docs/getting-started/verifying-downloads/',
    '/validation/': '/docs/guides/validation/',
    '/import-maps/': '/docs/guides/import-maps/',
    '/chaining/': '/docs/guides/chaining/',
    '/property-graphs/': '/docs/guides/property-graphs/',
  },
  integrations: [
    playgroundAssets,
    // Replaces Starlight's own sitemap, to leave out the noindex metamodel element pages
    sitemap({ filter: (page) => !/\/docs\/metamodel\/./.test(page) }),
    starlight({
      title: 'ohi LinkML',
      description: 'Documentation for ohi LinkML, a LinkML implementation for the JVM, browsers, Python and native code.',
      head: [
        { tag: 'meta', attrs: { property: 'og:image', content: 'https://linkml.ohi.dev/og.png' } },
        { tag: 'meta', attrs: { property: 'og:image:width', content: '1200' } },
        { tag: 'meta', attrs: { property: 'og:image:height', content: '630' } },
        { tag: 'meta', attrs: { property: 'og:site_name', content: 'ohi LinkML' } },
      ],
      favicon: '/favicon.svg',
      customCss: ['./src/styles/theme.css'],
      components: {
        Head: './src/components/Head.astro',
        SiteTitle: './src/components/SiteTitle.astro',
        SocialIcons: './src/components/SocialIcons.astro',
        ThemeProvider: './src/components/ThemeProvider.astro',
        ThemeSelect: './src/components/ThemeSelect.astro',
      },
      social: [
        { icon: 'github', label: 'GitHub', href: repoUrl },
        { icon: 'discord', label: 'Discord', href: 'https://discord.gg/HGksVAJ6ss' },
      ],
      editLink: { baseUrl: `${repoUrl}/edit/main/website/` },
      sidebar,
      routeMiddleware: './src/routeData.ts',
      plugins: [
        starlightLinksValidator({
          // The generated metamodel pages link to each other with relative links, which the
          // validator doesn't check. The docs generator's tests check them instead.
          exclude: ({ slug, link }) => /^docs\/metamodel(\/|$)/.test(slug) && !/^(\/|#|[a-z]+:)/.test(link),
        }),
        starlightLlmsTxt({
          // The metamodel pages are many and long, so they go last in llms-full.txt, and not in
          // llms-small.txt
          demote: ['metamodel/**'],
          exclude: ['metamodel/**'],
          // Written after the description at the top of llms.txt, so AI tools also know the old name
          details: `ohi LinkML was formerly called LinkML-Scala. It is an alternative to LinkML-Python that needs no Python to run: it works in browsers, Node.js, the JVM and as native binaries, and has Python bindings too. It is free and open source under the Apache 2.0 license.

## Start here

- [ohi LinkML](https://linkml.ohi.dev/): what it does and how to install it
- [Playground](https://linkml.ohi.dev/playground/): try LinkML in the browser, with nothing to install
- [Differences from LinkML-Python](https://linkml.ohi.dev/docs/implementation-differences/)
- [Benchmarks against LinkML-Python](https://linkml.ohi.dev/docs/benchmarks/)
- [Source code](${repoUrl})
- [Paper: LinkML-Scala: a Robust, Fast, and Portable Implementation of LinkML](https://arxiv.org/abs/2607.22335)`,
        }),
      ],
    }),
  ],
});
