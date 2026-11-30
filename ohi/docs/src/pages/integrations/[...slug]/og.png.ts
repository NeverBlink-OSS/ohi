// The link preview image of each integration guide, drawn once at build time. The deploy
// workflow uploads these with a one-day cache, like the ontology images of ohi.dev.
import type { APIRoute, GetStaticPaths, InferGetStaticPropsType } from 'astro';
import { getCollection } from 'astro:content';
import { integrationSlug } from '../../../og/integrations';
import { renderOgImage } from '../../../og/render';

export const getStaticPaths = (async () => {
  const entries = await getCollection('docs', (entry) => integrationSlug(entry.id) !== null);
  return entries.map((entry) => ({
    params: { slug: integrationSlug(entry.id)! },
    props: { title: entry.data.title },
  }));
}) satisfies GetStaticPaths;

type Props = InferGetStaticPropsType<typeof getStaticPaths>;

export const GET: APIRoute<Props> = async ({ props }) => {
  const png = await renderOgImage({
    title: props.title,
    subtitle: 'Integration guide',
    command: ['ohi add', '<ontologies>'],
  });
  return new Response(png, { headers: { 'content-type': 'image/png' } });
};
