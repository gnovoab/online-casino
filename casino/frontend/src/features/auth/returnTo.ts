/** Same-origin relative paths only; auth routes, `//host`, backslashes and schemes fall back to `/`. */
export function safeReturnTo(raw: string | null): string {
  if (!raw || !raw.startsWith("/") || raw.startsWith("//") || raw.includes("\\")) return "/";
  if (/^\/(login|register)(?:[/?#]|$)/.test(raw)) return "/";
  try {
    return new URL(raw, "http://local.invalid").origin === "http://local.invalid" ? raw : "/";
  } catch {
    return "/";
  }
}
