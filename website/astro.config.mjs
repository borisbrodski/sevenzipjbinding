import { defineConfig } from 'astro/config';

export default defineConfig({
  site: 'https://sevenzipjbinding.openbrod.org',
  // Astro's HTML compression drops the line break between a word and a following inline tag
  // ("and\n<a>abort</a>" -> "and<a>abort</a>"), gluing words together. Keep the whitespace.
  compressHTML: false,
  redirects: { '/performance': '/masterclass' },
  markdown: { shikiConfig: { theme: 'one-dark-pro' } },
});
