import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { PAGES, inline, markdown, page, slug } from "../src/pages.js";

const read = (path) => readFileSync(new URL(path, import.meta.url), "utf8");

test("the published pages match docs/ (run node tools/build-pages.js)", () => {
  for (const entry of PAGES) {
    assert.equal(read(`../public/${entry.page}`), page(read(`../../docs/${entry.source}`), entry), entry.page);
  }
});

test("anchors the stores and the apps link to stay as they were", () => {
  assert.match(read("../public/privacy.html"), /<h2 id="deleting-your-account-and-your-data">/);
  assert.equal(slug("Who else sees it"), "who-else-sees-it");
  assert.equal(slug("Du behältst die Kontrolle"), "du-behältst-die-kontrolle");
});

test("comments in the source stay out of the page", () => {
  const { title, body } = markdown("---\ntitle: T\n---\n\n# T\n\n<!--\nnote\n-->\n\nText.\n");
  assert.equal(title, "T");
  assert.equal(body, "<h1>T</h1>\n<p>Text.</p>");
});

test("lists, continued lines and inline marks", () => {
  const { body } = markdown("- **Bold** item\n  goes on\n- [x](https://example.com) and `a<b`\n");
  assert.equal(body,
    '<ul>\n<li><strong>Bold</strong> item goes on</li>\n<li><a href="https://example.com">x</a> and <code>a&lt;b</code></li>\n</ul>');
});

test("only https links become links, and HTML is escaped", () => {
  assert.equal(inline("[x](javascript:alert(1))"), "[x](javascript:alert(1))");
  assert.equal(inline("<script>"), "&lt;script&gt;");
});
