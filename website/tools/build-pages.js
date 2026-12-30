// Writes public/privacy.html and the community guidelines from docs/ (#99),
// and public/sitemap.xml.
// Run after editing docs/PRIVACY.md or docs/COMMUNITY-GUIDELINES*.md:
//   cd website && node tools/build-pages.js
import { readFileSync, writeFileSync } from "node:fs";
import { PAGES, page, sitemap } from "../src/pages.js";

const docs = new URL("../../docs/", import.meta.url);
const pub = new URL("../public/", import.meta.url);
for (const entry of PAGES) {
  writeFileSync(new URL(entry.page, pub), page(readFileSync(new URL(entry.source, docs), "utf8"), entry));
  console.log(`public/${entry.page}`);
}
writeFileSync(new URL("sitemap.xml", pub), sitemap());
console.log("public/sitemap.xml");
