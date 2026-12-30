// Writes the pages of public/ that have their text elsewhere: privacy.html and
// the community guidelines from docs/ (#99), the landing pages from content/
// (#431), and sitemap.xml. Run after editing any of those, and after setting a
// store link in wrangler.toml, which the landing pages' buttons follow:
//   cd website && node tools/build-pages.js
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { LANDING, content, landing } from "../src/landing.js";
import { PAGES, front, page, sitemap } from "../src/pages.js";

const read = (path) => readFileSync(new URL(`../${path}`, import.meta.url), "utf8");

/** Every generated file under public/, and what it should hold. */
export function build() {
  const config = read("wrangler.toml");
  const env = Object.fromEntries(["PLAY_URL", "APP_STORE_URL"]
    .map((name) => [name, new RegExp(`^${name} = "(.*)"$`, "m").exec(config)[1]]));
  const texts = LANDING.map((entry) => [entry, read(`content/${content(entry)}`)]);
  const languages = Object.fromEntries(texts.map(([entry, text]) => [entry.page, front(text).lang]));
  return new Map([
    ...PAGES.map((entry) => [entry.page, page(read(`../docs/${entry.source}`), entry)]),
    ...texts.map(([entry, text]) => [entry.page, landing(text, entry, languages, env)]),
    ["sitemap.xml", sitemap(LANDING)],
  ]);
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  for (const [file, text] of build()) {
    const target = new URL(`../public/${file}`, import.meta.url);
    mkdirSync(new URL(".", target), { recursive: true });
    writeFileSync(target, text);
    console.log(`public/${file}`);
  }
}
