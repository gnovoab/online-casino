import { describe, expect, it } from "vitest";
import { safeReturnTo } from "./returnTo";
import { isAdult, validateLogin, validateRegister } from "./validation";

const valid = {
  firstName: "Jane",
  lastName: "Doe",
  dateOfBirth: "1990-01-01",
  addressLine1: "10 Downing Street",
  city: "London",
  postcode: "SW1A 2AA",
  country: "GB",
  email: "jane@example.com",
  username: "lucky_player",
  password: "StrongPass123!",
};

describe("validation", () => {
  it("accepts a valid registration and login", () => {
    expect(validateRegister(valid)).toEqual({});
    expect(validateLogin({ identifier: "lucky_player", password: "StrongPass123!" })).toEqual({});
  });

  it("mirrors OpenAPI bounds", () => {
    const errors = validateRegister({
      ...valid,
      firstName: "",
      postcode: "S",
      country: "gb",
      email: "nope",
      username: "a!",
      password: "short",
      dateOfBirth: "",
    });
    expect(Object.keys(errors).sort()).toEqual(
      ["country", "dateOfBirth", "email", "firstName", "password", "postcode", "username"].sort(),
    );
    expect(validateLogin({ identifier: "ab", password: "x" })).toHaveProperty("identifier");
  });

  it("enforces the 18+ boundary", () => {
    const today = new Date("2026-12-14T12:00:00Z");
    expect(isAdult("2008-12-14", today)).toBe(true);
    expect(isAdult("2008-12-15", today)).toBe(false);
    expect(isAdult("garbage", today)).toBe(false);
    expect(validateRegister({ ...valid, dateOfBirth: "2999-01-01" })).toHaveProperty("dateOfBirth");
  });
});

describe("safeReturnTo", () => {
  it.each([
    "/wallet",
    "/profile?x=1",
    "/",
    "/self-exclusion",
    "/responsible-gambling",
    "/wallet?tab=history#top",
  ])("keeps safe path %s", (p) => {
    expect(safeReturnTo(p)).toBe(p);
  });
  it.each(["/LOGIN", "/Register?x=1", "/login/", "/a/../login"])(
    "rejects auth route %s case-insensitively and after normalisation",
    (p) => {
      expect(safeReturnTo(p)).toBe("/");
    },
  );
  it("returns the normalised path, query and hash", () => {
    expect(safeReturnTo("/a/./b?x=1#h")).toBe("/a/b?x=1#h");
  });
  it.each([
    null,
    "",
    "wallet",
    // protocol-relative and absolute URLs (ui-spec returnTo rule)
    "//evil.com",
    "//evil.com/phish",
    "https://evil.com",
    "http://evil.com",
    "HTTPS://evil.com",
    // dangerous schemes, any casing
    "javascript:alert(1)",
    "JaVaScRiPt:alert(1)",
    "data:text/html,<script>1</script>",
    // backslashes anywhere
    "/\\evil.com",
    "\\\\evil.com",
    // encoded separators/controls must not survive a downstream decode
    "/%2f%2fevil.com",
    "/%2Fevil.com",
    "/wallet%2fprofile",
    "/%5cevil.com",
    "/%5Cevil.com",
    "/%09/evil.com",
    "/%0a/evil.com",
    "/%00evil.com",
    // auth routes never become a post-login target
    "/login",
    "/register?x=1",
    "/\t/evil.com",
  ])("rejects %s", (p) => {
    expect(safeReturnTo(p)).toBe("/");
  });
});
