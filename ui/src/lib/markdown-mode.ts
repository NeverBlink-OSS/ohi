// The highlighting of Markdown in the playground's editors. Apart from editor.ts, so that the
// tests can run it without a browser.
import type { StreamParser } from "@codemirror/language";
import { yaml as yamlMode } from "@codemirror/legacy-modes/mode/yaml";

// Minimal Markdown mode, with YAML front matter, for the docs and OKF generators
interface MarkdownState {
  // Front matter is a `---` block on the first line, highlighted as YAML
  frontMatter: "start" | "in" | "done";
  yaml: unknown;
  // The fence of the code block the line is in, like ``` or ~~~
  fence: string | null;
}

export const markdown: StreamParser<MarkdownState> = {
  startState: (indentUnit) => ({
    frontMatter: "start",
    yaml: yamlMode.startState!(indentUnit),
    fence: null,
  }),
  copyState: (s) => ({
    ...s,
    yaml: yamlMode.copyState ? yamlMode.copyState(s.yaml) : { ...(s.yaml as object) },
  }),
  token(stream, state) {
    if (stream.sol() && state.frontMatter !== "done") {
      if (stream.match(/^---\s*$/)) {
        state.frontMatter = state.frontMatter === "start" ? "in" : "done";
        return "meta";
      }
      if (state.frontMatter === "start") state.frontMatter = "done";
    }
    if (state.frontMatter === "in") return yamlMode.token(stream, state.yaml);

    if (state.fence !== null) {
      if (stream.sol() && stream.match(new RegExp(`^\\s*${state.fence}\\s*$`))) {
        state.fence = null;
        return "meta";
      }
      stream.skipToEnd();
      return "monospace";
    }
    if (stream.sol()) {
      const fence = stream.match(/^\s*(`{3,}|~{3,})/) as RegExpMatchArray | null;
      if (fence) {
        state.fence = fence[1] ?? null;
        stream.skipToEnd();
        return "meta";
      }
      if (stream.match(/^#{1,6}\s/)) {
        stream.skipToEnd();
        return "heading";
      }
      if (stream.match(/^\s*>/)) {
        stream.skipToEnd();
        return "quote";
      }
      if (stream.match(/^\s*(?:[-*+]|\d+\.)\s/)) return "list";
    }
    if (stream.match(/^<!--.*?-->/)) return "comment";
    if (stream.match(/^(`+).*?\1/)) return "monospace";
    if (stream.match(/^\*\*[^*]+\*\*/)) return "strong";
    if (stream.match(/^\*[^*\s][^*]*\*/)) return "emphasis";
    if (stream.match(/^\[[^\]]*\]/)) return "link";
    if (stream.string.charAt(stream.pos - 1) === "]" && stream.match(/^\([^)\s]*\)/)) return "url";
    if (stream.match(/^\|/)) return "punctuation";
    if (!stream.eatWhile(/[^`*[\]|<(]/)) stream.next();
    return null;
  },
};
