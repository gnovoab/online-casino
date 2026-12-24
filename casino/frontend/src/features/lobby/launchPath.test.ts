import { describe, expect, it } from "vitest";
import { safeLaunchPath } from "./launchPath";

describe("safeLaunchPath", () => {
  it.each(["/games/slots/classic-3reel", "/games/slots/a-1", "/games/slots/0", "/football"])(
    "accepts allowed launch path %s",
    (path) => {
      expect(safeLaunchPath(path)).toBe(path);
    },
  );

  it.each([
    null,
    undefined,
    "",
    "/",
    "/wallet",
    // `/football` is exact-match only
    "/football/",
    "/football/bets",
    "/footballx",
    "/Football",
    "/football?x=1",
    "/football#x",
    "/football/../wallet",
    "/./football",
    "//football",
    "https://evil.example/football",
    "/football\\",
    "%2Ffootball",
    "/football%2f",
    "/football%00",
    " /football",
    "/football ",
    "/football\n",
    "/virtual-sports/football",
    "/games/slots/",
    "/games/slots/classic-3reel/extra",
    "/games/slots/Classic-3Reel",
    "/games/slots/classic-3reel?x=1",
    "/games/slots/classic-3reel#win",
    "/games/slots/./classic-3reel",
    "/games/slots/../wallet",
    // protocol-relative and absolute URLs
    "//host",
    "//evil.example/games/slots/classic-3reel",
    "https://evil.example/games/slots/classic-3reel",
    "http://evil.example/games/slots/classic-3reel",
    "javascript:alert(1)",
    // backslashes anywhere
    "/games/slots\\classic-3reel",
    "/games/slots/classic-3reel\\..\\wallet",
    "/\\evil.example/games/slots/classic-3reel",
    // encoded separators and control characters
    "/games/slots/%2fclassic-3reel",
    "/games/slots/%2Fclassic-3reel",
    "/games/slots/classic-3reel%2fwallet",
    "/games/slots/%5cclassic-3reel",
    "/games/slots/classic-3reel\u0000",
    "/games/slots/%00classic-3reel",
    "/games/slots/%0aclassic-3reel",
    "/games/slots/classic\t-3reel",
  ])("rejects disallowed launch path %s", (path) => {
    expect(safeLaunchPath(path)).toBeNull();
  });
});
