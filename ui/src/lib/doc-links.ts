// The links between the pages of the Docs target, which the page view follows itself (see
// page-view.ts). The pages are the HTML that the Docs generator writes.

/** Whether `href` links to another page of the documentation: a relative path, such as
 * `classes/person.html` or `../slots/name.html`. Relative links in descriptions, such as `spec.md`,
 * are taken for one too, and the page view says that there is no such page. */
export function isPageLink(href: string): boolean {
  return !/^[#/\\]/.test(href) && !/^[a-z][a-z0-9+.-]*:/i.test(href);
}

/** The path of the page that the link `href` on the page `from` leads to. Both paths are relative
 * to the folder of `index.html`, as the Docs generator names its files. */
export function resolvePageLink(from: string, href: string): string {
  return decodeURIComponent(new URL(href, `https://docs.invalid/${from}`).pathname.slice(1));
}

/** The Markdown file of the HTML page `path`, such as `classes/person.md` for `classes/person.html`. */
export function markdownPage(path: string): string {
  return path.replace(/\.html$/, ".md");
}
