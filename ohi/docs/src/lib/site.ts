// The header links of ohi.dev, on the same host as the docs.
export const SITE_LINKS = [
  { label: 'Browse all', href: '/browse' },
  { label: 'Install ohi', href: '/docs/getting-started/install/' },
  { label: 'Docs', href: '/docs/' },
] as const;

/** Where ohi.dev keeps the theme a visitor picked: `light` or `dark`. */
export const THEME_KEY = 'ohi-theme';
