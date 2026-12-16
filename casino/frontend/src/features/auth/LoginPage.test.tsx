import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AuthProvider } from "../../auth/AuthProvider";
import { setStoredSession } from "../../auth/sessionStore";
import { LoginPage } from "./LoginPage";
import { mockFetch } from "../../test/mockFetch";
import { renderAt } from "../../test/renderAt";

const problem = (status: number, errorCode: string) => ({
  type: "https://casino.gnovoab.com/errors/x",
  title: "t",
  status,
  detail: "internal detail must not leak",
  errorCode,
});

function submit(identifier = "lucky_player", password = "StrongPass123!") {
  fireEvent.change(screen.getByLabelText("Email or username"), { target: { value: identifier } });
  fireEvent.change(screen.getByLabelText("Password"), { target: { value: password } });
  fireEvent.click(screen.getByRole("button", { name: "Sign In" }));
}

describe("LoginPage", () => {
  beforeEach(() => vi.useFakeTimers({ shouldAdvanceTime: true }));
  afterEach(() => {
    cleanup();
    setStoredSession(null);
    vi.useRealTimers();
    vi.unstubAllGlobals();
    window.sessionStorage.clear();
    window.localStorage.clear();
  });

  it("shows no session banner on a plain login visit", async () => {
    renderAt("/login");
    expect(await screen.findByRole("heading", { name: "Sign In" })).toBeInTheDocument();
    expect(screen.queryByText(/session has expired/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/signed out in another tab/i)).not.toBeInTheDocument();
  });

  it("consumes the registered banner on first submit so it never resurrects (#83)", async () => {
    mockFetch(401, problem(401, "INVALID_CREDENTIALS"));
    render(
      <MemoryRouter initialEntries={[{ pathname: "/login", state: { registered: true } }]}>
        <AuthProvider>
          <Routes>
            <Route path="/login" element={<LoginPage />} />
          </Routes>
        </AuthProvider>
      </MemoryRouter>,
    );

    expect(
      await screen.findByText("Account created. Sign in to start playing with play-money."),
    ).toBeInTheDocument();

    submit();
    expect(await screen.findByRole("alert")).toHaveTextContent(
      "Invalid email/username or password.",
    );
    expect(screen.queryByText(/account created/i)).not.toBeInTheDocument();

    // Password was cleared by the failure; an empty resubmit is a validation
    // error and must not resurrect the consumed registered banner.
    fireEvent.click(screen.getByRole("button", { name: "Sign In" }));
    const password = screen.getByLabelText("Password");
    expect(password).toHaveAttribute("aria-invalid", "true");
    expect(screen.queryByText(/account created/i)).not.toBeInTheDocument();
  });

  it("shows field errors and focuses the first invalid input on a single error", () => {
    renderAt("/login");
    fireEvent.change(screen.getByLabelText("Email or username"), { target: { value: "lucky" } });
    fireEvent.click(screen.getByRole("button", { name: "Sign In" }));
    const password = screen.getByLabelText("Password");
    expect(password).toHaveAttribute("aria-invalid", "true");
    expect(password).toHaveAccessibleDescription(/8–128/);
    expect(password).toHaveFocus();
  });

  it("focuses the error summary when several fields are invalid", () => {
    renderAt("/login");
    fireEvent.click(screen.getByRole("button", { name: "Sign In" }));
    const summary = screen.getByRole("alert");
    expect(summary).toHaveFocus();
    expect(summary).toHaveTextContent(/Email or username/);
    expect(screen.getByLabelText("Email or username")).toHaveAttribute("aria-invalid", "true");
  });

  it("toggles password visibility", () => {
    renderAt("/login");
    const field = screen.getByLabelText("Password");
    expect(field).toHaveAttribute("type", "password");
    fireEvent.click(screen.getByRole("button", { name: "Show password" }));
    expect(field).toHaveAttribute("type", "text");
    expect(screen.getByRole("button", { name: "Hide password" })).toBeInTheDocument();
  });

  it("logs in, keeps the token in memory only, and redirects to a safe returnTo", async () => {
    const fetchMock = mockFetch(200, {
      accessToken: "jwt-1",
      tokenType: "Bearer",
      expiresInSeconds: 900,
      lastLoginAt: null,
    });
    renderAt("/login?returnTo=%2Fwallet");
    submit();
    expect(await screen.findByText(/landed \/wallet token=jwt-1/)).toBeInTheDocument();
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe("/v1/auth/login");
    expect(JSON.parse(init.body as string)).toEqual({
      identifier: "lucky_player",
      password: "StrongPass123!",
    });
    expect(window.localStorage.length).toBe(0);
    expect(window.sessionStorage.length).toBe(0);
  });

  it("ignores an unsafe returnTo", async () => {
    mockFetch(200, { accessToken: "jwt-2", tokenType: "Bearer", expiresInSeconds: 900 });
    renderAt("/login?returnTo=%2F%2Fevil.com");
    submit();
    expect(await screen.findByText(/landed \/ token=jwt-2/)).toBeInTheDocument();
  });

  it("disables submit and shows loading while in flight, preventing double submit", async () => {
    let resolve: (r: Response) => void = () => {};
    const loginCalls = vi.fn().mockReturnValue(new Promise<Response>((r) => (resolve = r)));
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) =>
      url === "/v1/auth/refresh"
        ? Promise.resolve(new Response(null, { status: 401 }))
        : loginCalls(url, init),
    );
    renderAt("/login");
    submit();
    const button = await screen.findByRole("button", { name: "Signing in..." });
    expect(button).toBeDisabled();
    expect(button).toHaveAttribute("aria-busy", "true");
    fireEvent.submit(button.closest("form")!);
    expect(loginCalls).toHaveBeenCalledTimes(1);
    resolve(new Response(JSON.stringify(problem(401, "INVALID_CREDENTIALS")), { status: 401 }));
    await screen.findByRole("alert");
  });

  it("shows generic non-enumerating copy on 401 and clears the password", async () => {
    mockFetch(401, problem(401, "INVALID_CREDENTIALS"));
    renderAt("/login");
    submit();
    expect(await screen.findByRole("alert")).toHaveTextContent(
      "Invalid email/username or password.",
    );
    expect(screen.queryByText(/internal detail/)).not.toBeInTheDocument();
    expect(screen.getByLabelText("Password")).toHaveValue("");
  });

  it("locks out with a live Retry-After countdown and re-enables submit", async () => {
    mockFetch(423, problem(423, "ACCOUNT_LOCKED"), { "Retry-After": "90" });
    renderAt("/login");
    submit();
    expect(await screen.findByRole("alert")).toHaveTextContent("Try again in 01:30.");
    expect(screen.getByRole("button", { name: "Sign In" })).toBeDisabled();
    // Flush the passive effect so the countdown timer is scheduled before the clock advances.
    await act(async () => {});
    act(() => vi.advanceTimersByTime(1000));
    expect(screen.getByRole("alert")).toHaveTextContent("Try again in 01:29.");
    for (let i = 0; i < 89; i++) act(() => vi.advanceTimersByTime(1000));
    await waitFor(() => expect(screen.getByRole("button", { name: "Sign In" })).toBeEnabled());
  });

  it("caps an oversized Retry-After at one hour and ignores non-integers", async () => {
    mockFetch(429, problem(429, "RATE_LIMIT_EXCEEDED"), { "Retry-After": "999999" });
    renderAt("/login");
    submit();
    expect(await screen.findByRole("alert")).toHaveTextContent("wait 3600 seconds");
  });

  it("ignores a fractional Retry-After", async () => {
    mockFetch(429, problem(429, "RATE_LIMIT_EXCEEDED"), { "Retry-After": "1.5" });
    renderAt("/login");
    submit();
    expect(await screen.findByRole("alert")).toHaveTextContent("wait a moment");
  });

  it("falls back to the 15 minute copy when Retry-After is absent", async () => {
    mockFetch(423, problem(423, "ACCOUNT_LOCKED"));
    renderAt("/login");
    submit();
    expect(await screen.findByRole("alert")).toHaveTextContent("up to 15 minutes");
  });

  it("honours 429 Retry-After", async () => {
    mockFetch(429, problem(429, "RATE_LIMIT_EXCEEDED"), { "Retry-After": "30" });
    renderAt("/login");
    submit();
    expect(await screen.findByRole("alert")).toHaveTextContent("wait 30 seconds");
    expect(screen.getByRole("button", { name: "Sign In" })).toBeDisabled();
  });

  it("shows a non-promotional responsible-gambling block on self-exclusion", async () => {
    mockFetch(403, problem(403, "SELF_EXCLUDED"));
    renderAt("/login");
    submit();
    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent(/self-exclusion or GAMSTOP exclusion/);
    expect(screen.getByRole("link", { name: /responsible gambling support/i })).toHaveAttribute(
      "href",
      "/responsible-gambling",
    );
    expect(screen.getByRole("button", { name: "Sign In" })).toBeEnabled();
  });

  it("fails closed with a degraded banner on GAMSTOP outage", async () => {
    mockFetch(503, problem(503, "COMPLIANCE_CHECK_UNAVAILABLE"));
    renderAt("/login");
    submit();
    expect(await screen.findByRole("alert")).toHaveTextContent(
      /GAMSTOP\) is temporarily unavailable/,
    );
    expect(screen.getByLabelText("Email or username")).toHaveValue("lucky_player");
  });

  it("handles network failures and non-JSON errors", async () => {
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new TypeError("offline")));
    renderAt("/login");
    submit();
    expect(await screen.findByRole("alert")).toHaveTextContent(/couldn't sign you in/);
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response("<html>", { status: 418 })));
    submit();
    await waitFor(() =>
      expect(screen.getByRole("alert")).toHaveTextContent("Something went wrong"),
    );
  });
});
