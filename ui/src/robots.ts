// Bundled into dist/robots.js, which the playground loads from its <head>.
import { noindex } from "./lib/robots.js";

if (noindex(location.href)) {
  const meta = document.createElement("meta");
  meta.name = "robots";
  meta.content = "noindex";
  document.head.append(meta);
}
