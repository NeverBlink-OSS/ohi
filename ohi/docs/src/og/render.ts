// Draws link preview cards in the look of public/og.png. Same design as the ontology cards of
// ohi.dev, see site/src/lib/server/og/render.ts in the ohi-hub repository.
import fs from 'node:fs/promises';
import path from 'node:path';
import satori from 'satori';
import { Resvg } from '@resvg/resvg-js';
import logoSource from '../assets/ohi-logo-dark.svg?raw';

/** Colours of public/og.png, so every card looks like the default one. */
const COLORS = {
  background: '#0a0b0e',
  text: '#e5e4e4',
  muted: '#a6acb8',
  prompt: '#8e95a3',
  command: '#bfcdea',
  boxFill: '#151820',
  boxBorder: '#3a3f4b',
};

/** 233 × 52, like the 106.52 × 24 source. Its word is already drawn in the card's text colour. */
const LOGO = `data:image/svg+xml;base64,${Buffer.from(logoSource).toString('base64')}`;

/** Titles longer than this get the smaller font, so most fit in two lines. */
const LONG_TITLE = 40;

/** A satori element, written as a plain object because the docs use Astro, not JSX. */
interface El {
  type: string;
  props: { style?: Record<string, unknown>; children?: unknown; [attribute: string]: unknown };
}

function el(
  type: string,
  style: Record<string, unknown>,
  children?: unknown,
  attributes: Record<string, unknown> = {},
): El {
  return { type, props: { style, children, ...attributes } };
}

type Fonts = Parameters<typeof satori>[1]['fonts'];

/** Fonts are read once, on the first image. */
let fonts: Promise<Fonts> | undefined;

/** The ohi.dev fonts in ui/public/fonts/, as an absolute path set in astro.config.mjs. */
declare const __OG_FONTS_DIR__: string;

function loadFont(file: string, name: string, weight: 400 | 500 | 600) {
  return fs
    .readFile(path.join(__OG_FONTS_DIR__, file))
    .then((data) => ({ name, data, weight }));
}

function loadFonts(): Promise<Fonts> {
  fonts ??= Promise.all([
    loadFont('LTSuperior-Regular.woff2', 'LT Superior', 400),
    loadFont('LTSuperior-SemiBold.woff2', 'LT Superior', 600),
    loadFont('RedHatMono-500.woff2', 'Red Hat Mono', 500),
  ]);
  return fonts;
}

export interface OgCard {
  title: string;
  /** The grey line under the title. */
  subtitle: string;
  /** The command in the box, as [command, argument]. */
  command: [string, string];
}

/** A 1200 × 630 PNG for the link preview of one page, in the look of public/og.png. */
export async function renderOgImage(card: OgCard): Promise<Uint8Array<ArrayBuffer>> {
  // No padding on the root: satori adds it on top of a 100% width. maxWidth keeps the margins.
  const tree = el(
    'div',
    {
      width: '100%',
      height: '100%',
      display: 'flex',
      flexDirection: 'column',
      alignItems: 'center',
      justifyContent: 'center',
      background: COLORS.background,
      color: COLORS.text,
      fontFamily: 'LT Superior',
      textAlign: 'center',
    },
    [
      el('img', { width: 233, height: 52 }, undefined, { src: LOGO, width: 233, height: 52 }),
      el(
        'div',
        {
          marginTop: 52,
          maxWidth: 1000,
          fontSize: card.title.length > LONG_TITLE ? 52 : 64,
          fontWeight: 600,
          lineHeight: 1.15,
          letterSpacing: '-0.02em',
          lineClamp: 2,
        },
        card.title,
      ),
      el(
        'div',
        { marginTop: 22, maxWidth: 1000, fontSize: 32, color: COLORS.muted, lineClamp: 1 },
        card.subtitle,
      ),
      el(
        'div',
        {
          marginTop: 52,
          maxWidth: 1000,
          display: 'flex',
          alignItems: 'center',
          height: 84,
          padding: '0 44px',
          borderRadius: 999,
          background: COLORS.boxFill,
          border: `2px solid ${COLORS.boxBorder}`,
          fontFamily: 'Red Hat Mono',
          fontSize: 32,
          fontWeight: 500,
        },
        [
          el('span', { color: COLORS.prompt, marginRight: 18 }, '$'),
          el('span', { color: COLORS.command, marginRight: 16 }, card.command[0]),
          el('span', { color: COLORS.text }, card.command[1]),
        ],
      ),
    ],
  );
  const svg = await satori(tree as never, { width: 1200, height: 630, fonts: await loadFonts() });
  // satori already turned the text into shapes, so resvg needs no fonts. Loading the system
  // fonts, its default, scans every installed font on each image and takes most of a second.
  const png = new Resvg(svg, { font: { loadSystemFonts: false } }).render().asPng();
  // A copy on its own ArrayBuffer, which Response takes as a body.
  return new Uint8Array(png);
}
