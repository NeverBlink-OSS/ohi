// The FAQ page as schema.org FAQPage data, for search engines and AI tools. In faq.md, each `###`
// heading is a question, and the text below it, up to the next heading, is its answer. The same as
// ohi/docs/src/faq.ts.
const plainText = (markdown: string) =>
  markdown.replace(/\[([^\]]*)\]\([^)]*\)/g, '$1').replace(/[`*]/g, '').replace(/\s+/g, ' ').trim();

export const faqPage = (markdown: string) => ({
  '@context': 'https://schema.org',
  '@type': 'FAQPage',
  mainEntity: markdown
    .split(/^### /m)
    .slice(1)
    .map((section) => {
      const [question, ...answer] = section.split(/^## /m)[0].split('\n');
      return {
        '@type': 'Question',
        name: plainText(question),
        acceptedAnswer: { '@type': 'Answer', text: plainText(answer.join('\n')) },
      };
    }),
});
