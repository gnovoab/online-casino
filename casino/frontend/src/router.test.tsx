import { describe, expect, it } from "vitest";
import { createAppRouter, routes } from "./router";

describe("app router", () => {
  it("creates a browser router from the shell route map", () => {
    const router = createAppRouter();
    try {
      expect(router.routes).toHaveLength(1);
      expect(routes[0].children).toHaveLength(4);
    } finally {
      router.dispose();
    }
  });
});
