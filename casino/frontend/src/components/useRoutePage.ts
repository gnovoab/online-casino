import { useLayoutEffect, useRef, type RefObject } from "react";

const APP_TITLE = "Online Casino";
/** Used while a route has no heading yet (loading); matches `index.html`. */
const DEFAULT_TITLE = `${APP_TITLE} — Play Money`;

/**
 * Keeps `document.title` in step with the page `<h1>` (WCAG 2.4.2) and, after a
 * route change, moves focus to that heading. Headings can arrive late (session
 * bootstrap, data loading, lazy chunks), so `main` is observed for them.
 *
 * Focus is never moved on the first page shown, including any redirect made
 * before it rendered, nor away from a control the user (or the new page) has
 * focused since the navigation.
 */
export function useRoutePage(mainRef: RefObject<HTMLElement | null>, pathname: string) {
  // null until a first page has shown; then the pathname whose heading was handled.
  const shownPath = useRef<string | null>(null);

  // Layout effect: the old observer must disconnect in the same commit as the route
  // swap, or it reports the new page's heading under the old pathname.
  useLayoutEffect(() => {
    const main = mainRef.current;
    if (!main) return;
    if (shownPath.current !== null && shownPath.current !== pathname) shownPath.current = "";
    const focusedAtNavigation = document.activeElement;

    function sync() {
      const heading = main!.querySelector("h1");
      document.title = heading ? `${heading.textContent} — ${APP_TITLE}` : DEFAULT_TITLE;
      if (!heading || shownPath.current === pathname) return;
      const firstPage = shownPath.current === null;
      shownPath.current = pathname;
      if (firstPage) return;

      const active = document.activeElement;
      const nothingFocused = !active || active === document.body || active === main;
      // e.g. the header link that was just activated.
      const leftBehind = active === focusedAtNavigation && !main!.contains(active);
      if (!nothingFocused && !leftBehind) return;
      heading.tabIndex = -1;
      heading.focus();
    }

    sync();
    const observer = new MutationObserver(sync);
    observer.observe(main, { childList: true, subtree: true, characterData: true });
    return () => observer.disconnect();
  }, [mainRef, pathname]);
}
