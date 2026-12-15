/** Same-origin relative paths only; auth routes, `//host`, backslashes, schemes, encoded separators/controls fall back to `/`. */
export function safeReturnTo(raw: string | null): string {
  if (!raw || !raw.startsWith("/") || raw.startsWith("//") || raw.includes("\\")) return "/";
  // Encoded forms must not smuggle separators past the checks above after a
  // downstream decode: %2f/%5c (any case) or %00-%1f/%7f controls anywhere.
  if (/%(?:2f|5c|0[0-9a-f]|1[0-9a-f]|7f)/i.test(raw)) return "/";
  if ([...raw].some((ch) => ch.charCodeAt(0) <= 0x1f || ch.charCodeAt(0) === 0x7f)) return "/";
  try {
    const base = "http://local.invalid";
    const url = new URL(raw, base);
    if (url.origin !== base) return "/";
    if (/^\/(login|register)(?:\/|$)/i.test(url.pathname)) return "/";
    return url.pathname + url.search + url.hash;
  } catch {
    return "/";
  }
}
