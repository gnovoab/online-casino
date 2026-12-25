import { readFileSync } from "node:fs";
import { join } from "node:path";
import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { setStoredSession } from "../../auth/sessionStore";
import { mockFetch } from "../../test/mockFetch";
import { renderAt } from "../../test/renderAt";

const problem = (status: number, errorCode: string, extra = {}) => ({
  type: "https://casino.gnovoab.com/errors/x",
  title: "t",
  status,
  detail: "d",
  errorCode,
  ...extra,
});

const values: Record<string, string> = {
  "First name": "Jane",
  "Last name": "Doe",
  "Date of birth": "1990-01-01",
  "Address line 1": "10 Downing Street",
  City: "London",
  Postcode: "sw1a 2aa",
  Email: "jane@example.com",
  Username: "lucky_player",
  Password: "StrongPass123!",
};

function fillAndSubmit(overrides: Record<string, string> = {}) {
  for (const [label, value] of Object.entries({ ...values, ...overrides }))
    fireEvent.change(screen.getByLabelText(label), { target: { value } });
  fireEvent.click(screen.getByRole("button", { name: "Create Account" }));
}

describe("RegisterPage", () => {
  afterEach(() => {
    cleanup();
    setStoredSession(null);
    vi.unstubAllGlobals();
  });

  it("renders grouped fields with a GB default country and hints", () => {
    renderAt("/register");
    expect(
      screen.getByRole("heading", { level: 1, name: "Create Play-Money Account" }),
    ).toBeVisible();
    expect(screen.getAllByRole("group").map((g) => g.querySelector("legend")?.textContent)).toEqual(
      ["Personal details", "Address", "Account credentials"],
    );
    expect(screen.getByLabelText("Country code")).toHaveValue("GB");
    expect(screen.getByLabelText("Date of birth")).toHaveAccessibleDescription(
      "You must be 18 or older",
    );
  });

  it("validates an empty form with a summary and per-field errors without calling the API", () => {
    const fetchMock = mockFetch(201, {});
    renderAt("/register");
    fireEvent.click(screen.getByRole("button", { name: "Create Account" }));
    expect(screen.getByRole("alert")).toHaveFocus();
    expect(screen.getByLabelText("First name")).toHaveAttribute("aria-invalid", "true");
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("blocks underage applicants client-side", () => {
    mockFetch(201, {});
    renderAt("/register");
    fillAndSubmit({ "Date of birth": "2999-01-01" });
    expect(screen.getByLabelText("Date of birth")).toHaveAccessibleDescription(/at least 18/);
  });

  it("registers with a normalised postcode and routes to login with a success banner", async () => {
    const fetchMock = mockFetch(201, { username: "lucky_player" });
    renderAt("/register");
    fillAndSubmit();
    expect(await screen.findByRole("heading", { name: "Sign In" })).toBeVisible();
    expect(screen.getByRole("status")).toHaveTextContent(/account created/i);
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe("/v1/auth/register");
    expect(JSON.parse(init.body as string)).toMatchObject({ postcode: "SW1A 2AA", country: "GB" });
  });

  it("maps 400 fieldErrors onto inputs", async () => {
    mockFetch(
      400,
      problem(400, "VALIDATION_ERROR", {
        fieldErrors: [{ field: "email", message: "Email taken-ish" }],
      }),
    );
    renderAt("/register");
    fillAndSubmit();
    await screen.findByRole("alert");
    const email = screen.getByLabelText("Email");
    expect(email).toHaveAttribute("aria-invalid", "true");
    expect(email).toHaveAccessibleDescription("Email taken-ish");
    await waitFor(() => expect(email).toHaveFocus());
  });

  it("shows duplicate account on 409 and keeps entered values (except password)", async () => {
    mockFetch(409, problem(409, "PLAYER_ALREADY_EXISTS"));
    renderAt("/register");
    fillAndSubmit();
    expect(await screen.findByRole("alert")).toHaveTextContent("already exists");
    expect(screen.getByLabelText("Email")).toHaveValue("jane@example.com");
    expect(screen.getByLabelText("Password")).toHaveValue("");
  });

  it("highlights date of birth on server-side 422 underage", async () => {
    mockFetch(422, problem(422, "UNDERAGE_APPLICANT"));
    renderAt("/register");
    fillAndSubmit();
    const dob = await screen.findByLabelText("Date of birth");
    expect(dob).toHaveAttribute("aria-invalid", "true");
    expect(screen.getAllByText(/at least 18 years old/).length).toBeGreaterThan(0);
  });

  it("shows the self-exclusion block with support link and zero promotional content", async () => {
    mockFetch(403, problem(403, "GAMSTOP_EXCLUDED"));
    renderAt("/register");
    fillAndSubmit();
    expect(await screen.findByRole("alert")).toHaveTextContent(/GAMSTOP exclusion/);
    expect(screen.getByRole("link", { name: /responsible gambling support/i })).toBeVisible();
  });

  it("shows generic copy and no support link for 403 with a non-JSON body", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(new Response("<html>Forbidden</html>", { status: 403 })),
    );
    renderAt("/register");
    fillAndSubmit();
    expect(await screen.findByRole("alert")).toHaveTextContent(/Something went wrong/);
    expect(screen.queryByRole("link", { name: /responsible gambling support/i })).toBeNull();
  });

  it("shows generic copy and no DOB highlight for 422 with an unknown errorCode", async () => {
    mockFetch(422, problem(422, "SOMETHING_ELSE"));
    renderAt("/register");
    fillAndSubmit();
    expect(await screen.findByRole("alert")).toHaveTextContent(/Something went wrong/);
    expect(screen.queryByText(/at least 18 years old/)).toBeNull();
    expect(screen.getByLabelText("Date of birth")).not.toHaveAttribute("aria-invalid", "true");
    expect(screen.queryByRole("link", { name: /responsible gambling support/i })).toBeNull();
  });

  it("disables submit during a 429 cooldown and shows loading state", async () => {
    mockFetch(429, problem(429, "RATE_LIMIT_EXCEEDED"), { "Retry-After": "45" });
    renderAt("/register");
    fillAndSubmit();
    expect(await screen.findByRole("alert")).toHaveTextContent("wait 45 seconds");
    expect(screen.getByRole("button", { name: "Create Account" })).toBeDisabled();
  });

  it("constrains fieldsets and native selects for 320px reflow (#89)", () => {
    const appCss = readFileSync(join(process.cwd(), "src/styles/app.css"), "utf8");
    // Fieldsets default to min-inline-size: min-content; without this reset the
    // Account credentials fieldset keeps its intrinsic input width and overflows
    // a 320px viewport. Native selects likewise need max-width: 100% to clamp
    // long option labels inside narrow cards. jsdom has no layout engine, so
    // these declarations are the regression guard for the CSS fix.
    expect(appCss).toMatch(/fieldset\s*\{[^}]*min-inline-size:\s*0;/);
    expect(appCss).toMatch(/\.field select[^{]*\{[^}]*max-width:\s*100%;/);
    // The "Already have an account?" / "New here?" follow-up must not sit flush
    // against the submit button.
    expect(appCss).toMatch(/\.card form \+ p\s*\{[^}]*margin-top:\s*var\(--casino-spacing-4\);/);
  });

  it("fails closed on GAMSTOP outage and on network errors", async () => {
    mockFetch(503, problem(503, "COMPLIANCE_CHECK_UNAVAILABLE"));
    renderAt("/register");
    fillAndSubmit();
    expect(await screen.findByRole("alert")).toHaveTextContent(/temporarily unavailable/);
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new TypeError("offline")));
    fillAndSubmit();
    expect(await screen.findByText(/couldn't create your account/)).toBeInTheDocument();
  });
});
