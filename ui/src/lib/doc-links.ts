// Handles the links between the HTML pages of the Docs target. The page view follows these links
// itself (see page-view.ts).

/** Checks whether `href` links to another page of the documentation. Such a link is a relative
 * path, such as `classes/person.html` or `../slots/name.html`. Relative links in descriptions, such
 * as `spec.md`, also count. For those, the page view shows an error that there is no such page. */
export function isPageLink(href: string): boolean {
  return !/^[#/\\]/.test(href) && !/^[a-z][a-z0-9+.-]*:/i.test(href);
}

/** Returns the path of the page that the link `href` on the page `from` leads to. Both paths are
 * relative to the folder of `index.html`, like the file paths from the Docs generator. */
export function resolvePageLink(from: string, href: string): string {
  return decodeURIComponent(new URL(href, `https://docs.invalid/${from}`).pathname.slice(1));
}

/** Returns the Markdown file of the HTML page `path`, such as `classes/person.md` for
 * `classes/person.html`. */
export function markdownPage(path: string): string {
  return path.replace(/\.html$/, ".md");
}
