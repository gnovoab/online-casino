import { describe, expect, it } from "vitest";
import { createAppRouter, routes } from "./router";
import type { RouteObject } from "react-router-dom";

function collectPaths(routeObjects: RouteObject[]): string[] {
  return routeObjects.flatMap((route) => [
    ...(route.path ? [route.path] : []),
    ...(route.children ? collectPaths(route.children) : []),
  ]);
}

describe("app router", () => {
  it("creates a browser router from the shell route map", () => {
    const router = createAppRouter();
    try {
      expect(router.routes).toHaveLength(1);
      expect(collectPaths(routes)).toEqual(
        expect.arrayContaining([
          "/",
          "/login",
          "/register",
          "/football",
          "/virtual-sports/football",
          "/wallet",
          "/profile",
          "/self-exclusion",
          "/responsible-gambling",
          "/games/slots/:gameId",
        ]),
      );
    } finally {
      router.dispose();
    }
  });
});
