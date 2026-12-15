import "@testing-library/jest-dom/vitest";
import { cleanup } from "@testing-library/react";
import { afterEach } from "vitest";
import { setStoredSession } from "../auth/sessionStore";

afterEach(() => {
  cleanup();
  setStoredSession(null);
});
