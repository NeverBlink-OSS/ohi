// Ordering the files that a generator writes.

/** Compare two file paths that use `/`: the files of a folder come before those of its subfolders,
 * and each folder's files are in the order of their names. So `index.md` comes before
 * `classes/a.md`. */
export function byPath(a: string, b: string): number {
  const dirA = a.slice(0, a.lastIndexOf("/") + 1);
  const dirB = b.slice(0, b.lastIndexOf("/") + 1);
  if (dirA !== dirB) return dirA < dirB ? -1 : 1;
  return a < b ? -1 : a > b ? 1 : 0;
}
