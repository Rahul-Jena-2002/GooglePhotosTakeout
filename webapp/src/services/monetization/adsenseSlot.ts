/** Read a slot identifier from saved AdSense markup without rendering the markup. */
export function getAdSenseSlot(markup?: string): string | undefined {
  const tag = markup?.match(/<ins\b([^<>]*)>/i)?.[1];
  if (!tag) return;

  const attributes = new Map<string, string>();
  for (const match of tag.matchAll(/([^\s=]+)\s*=\s*(?:"([^"]*)"|'([^']*)')/g)) {
    attributes.set(match[1].toLowerCase(), match[2] ?? match[3]);
  }
  if (!attributes.get("class")?.split(/\s+/).includes("adsbygoogle")) return;
  if (attributes.get("data-ad-client") !== "ca-pub-7628736172233995") return;

  const slot = attributes.get("data-ad-slot");
  return slot && /^(?:\d+|auto)$/.test(slot) ? slot : undefined;
}
