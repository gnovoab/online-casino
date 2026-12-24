import { act, cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import {
  getExcluded,
  getStoredSession,
  replaceStoredSession,
  setStoredSession,
  wipeSession,
} from "../../auth/sessionStore";
import { FakeBroadcastChannel, stubBroadcastChannel } from "../../test/fakeBroadcastChannel";
import { renderRouter } from "../../test/renderRouter";

const json = (body: unknown, status = 200, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", ...headers },
  });

const tokenResponse = () =>
  json({
    accessToken: "jwt-session",
    tokenType: "Bearer",
    expiresInSeconds: 900,
    lastLoginAt: null,
  });

function stubFetch(post: () => Promise<Response>) {
  const fetchMock = vi.fn((path: string) => {
    if (path === "/v1/auth/refresh") return Promise.resolve(tokenResponse());
    if (path === "/v1/players/me/self-exclusions") return post();
    return Promise.resolve(json({}, 404));
  });
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

function fillJourney({
  duration = "PERMANENT",
  password = "StrongPass123!",
}: { duration?: string; password?: string } = {}) {
  fireEvent.change(screen.getByLabelText("Duration"), { target: { value: duration } });
  fireEvent.change(screen.getByLabelText("Confirm Current Password"), {
    target: { value: password },
  });
  fireEvent.click(screen.getByLabelText(/I understand that self-exclusion/));
}

const postCount = (fetchMock: ReturnType<typeof vi.fn>) =>
  fetchMock.mock.calls.filter(([path]) => path === "/v1/players/me/self-exclusions").length;

describe("SelfExclusionPage", () => {
  afterEach(() => {
    cleanup();
    setStoredSession(null);
    FakeBroadcastChannel.reset();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("keeps Review disabled until acknowledged and validates before opening the modal", async () => {
    const fetchMock = stubFetch(() => Promise.resolve(json({}, 201)));

    renderRouter("/self-exclusion");
    expect(await screen.findByRole("heading", { name: "Self-Exclusion" })).toBeInTheDocument();
    const review = screen.getByRole("button", { name: /review & confirm self-exclusion/i });
    expect(review).toBeDisabled();

    fireEvent.click(screen.getByLabelText(/I understand that self-exclusion/));
    expect(review).not.toBeDisabled();
    fireEvent.click(review);

    expect(screen.getByText("Choose a duration.")).toBeInTheDocument();
    expect(screen.getByText("Password must be 8–128 characters.")).toBeInTheDocument();
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(postCount(fetchMock)).toBe(0);
  });

  it("runs the confirm modal in-flight without losing focus, then wipes and redirects on 201", async () => {
    stubBroadcastChannel();
    const sibling = new FakeBroadcastChannel("casino-auth");
    const received: unknown[] = [];
    sibling.addEventListener("message", (event) => received.push(event.data));

    let resolvePost: (res: Response) => void = () => undefined;
    const postResponse = new Promise<Response>((resolve) => {
      resolvePost = resolve;
    });
    stubFetch(() => postResponse);

    const { router } = renderRouter("/self-exclusion");
    await screen.findByRole("heading", { name: "Self-Exclusion" });
    fillJourney();
    fireEvent.click(screen.getByRole("button", { name: /review & confirm self-exclusion/i }));

    const dialog = screen.getByRole("dialog");
    expect(dialog).toHaveAttribute("aria-modal", "true");
    expect(
      within(dialog).getByText(/permanent\. your account can never be reactivated/i),
    ).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Cancel" })).toHaveFocus();

    fireEvent.click(screen.getByRole("button", { name: "Confirm Self-Exclusion" }));

    const confirm = screen.getByRole("button", { name: /activating self-exclusion/i });
    expect(confirm).toBeDisabled();
    expect(screen.getByRole("button", { name: "Cancel" })).toBeDisabled();
    expect(dialog.contains(document.activeElement)).toBe(true);
    fireEvent.keyDown(document, { key: "Escape" });
    expect(screen.getByRole("dialog")).toBeInTheDocument();

    resolvePost(
      json(
        {
          selfExclusionId: "8f9c2a1b-4c5d-4e6f-9a0b-1c2d3e4f5a6b",
          duration: "PERMANENT",
          startsAt: "2026-12-15T10:00:00Z",
          expiresAt: null,
        },
        201,
      ),
    );

    await waitFor(() => expect(router.state.location.pathname).toBe("/responsible-gambling"));
    expect(await screen.findByRole("alert")).toHaveTextContent(/self-exclusion is now active/i);
    expect(getStoredSession()).toBeNull();
    expect(getExcluded()).toBe(true);
    expect(window.localStorage.length).toBe(0);
    expect(window.sessionStorage.length).toBe(0);
    expect(received).toEqual([{ type: "self-excluded" }]);
  });

  it("closes the modal, keeps the form, and focuses the password field on wrong password", async () => {
    stubFetch(() => Promise.resolve(json({ errorCode: "INVALID_CREDENTIALS" }, 401)));

    const { router } = renderRouter("/self-exclusion");
    await screen.findByRole("heading", { name: "Self-Exclusion" });
    fillJourney({ password: "WrongPass123!" });
    fireEvent.click(screen.getByRole("button", { name: /review & confirm self-exclusion/i }));
    fireEvent.click(screen.getByRole("button", { name: "Confirm Self-Exclusion" }));

    expect(
      await screen.findByText("Current password is incorrect. Your account remains active."),
    ).toBeInTheDocument();
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(screen.getByLabelText("Confirm Current Password")).toHaveValue("WrongPass123!");
    await waitFor(() => expect(screen.getByLabelText("Confirm Current Password")).toHaveFocus());
    expect(getStoredSession()?.accessToken).toBe("jwt-session");
    expect(router.state.location.pathname).toBe("/self-exclusion");
  });

  it("does not blame the password on TOKEN_EXPIRED when refresh fails; guard expired redirect wins", async () => {
    let refreshCalls = 0;
    vi.stubGlobal(
      "fetch",
      vi.fn((path: string) => {
        if (path === "/v1/auth/refresh") {
          refreshCalls += 1;
          return Promise.resolve(
            refreshCalls === 1
              ? tokenResponse()
              : json({ errorCode: "INVALID_REFRESH_TOKEN" }, 401),
          );
        }
        if (path === "/v1/wallets/me") {
          return Promise.resolve(
            json({
              walletId: "w-1",
              playerId: "p-1",
              balance: 10,
              currency: "PLAY",
              updatedAt: "2026-12-11T10:20:00Z",
            }),
          );
        }
        return Promise.resolve(json({ errorCode: "TOKEN_EXPIRED" }, 401));
      }),
    );

    const { router } = renderRouter("/self-exclusion");
    await screen.findByRole("heading", { name: "Self-Exclusion" });
    fillJourney();
    fireEvent.click(screen.getByRole("button", { name: /review & confirm self-exclusion/i }));
    fireEvent.click(screen.getByRole("button", { name: "Confirm Self-Exclusion" }));

    await waitFor(() => expect(router.state.location.pathname).toBe("/login"));
    expect(
      await screen.findByText("Your session has expired. Please sign in again."),
    ).toBeInTheDocument();
    expect(screen.queryByText(/current password is incorrect/i)).not.toBeInTheDocument();
  });

  it("shows the unavailable banner (not wrong-password) for a non-credential 401 with session intact", async () => {
    let resolvePost: (res: Response) => void = () => undefined;
    const postResponse = new Promise<Response>((resolve) => {
      resolvePost = resolve;
    });
    stubFetch(() => postResponse);

    renderRouter("/self-exclusion");
    await screen.findByRole("heading", { name: "Self-Exclusion" });
    fillJourney();
    fireEvent.click(screen.getByRole("button", { name: /review & confirm self-exclusion/i }));
    fireEvent.click(screen.getByRole("button", { name: "Confirm Self-Exclusion" }));

    // Logout+login during the flight advances the generation: the refresh
    // write is dropped, the original TOKEN_EXPIRED surfaces, session untouched.
    act(() => {
      wipeSession(false);
      replaceStoredSession({
        accessToken: "jwt-new-login",
        expiresAt: Date.now() + 900_000,
        lastLoginAt: null,
      });
    });
    resolvePost(json({ errorCode: "TOKEN_EXPIRED" }, 401));

    expect(
      await screen.findByText(
        "We couldn’t activate self-exclusion right now. Please try again shortly.",
      ),
    ).toBeInTheDocument();
    expect(screen.queryByText(/current password is incorrect/i)).not.toBeInTheDocument();
    expect(screen.getByLabelText("Confirm Current Password")).toHaveValue("StrongPass123!");
    expect(getStoredSession()?.accessToken).toBe("jwt-new-login");
  });

  it("shows the unavailable banner on a 400 with no field errors", async () => {
    stubFetch(() => Promise.resolve(json({ errorCode: "VALIDATION_ERROR", fieldErrors: [] }, 400)));

    renderRouter("/self-exclusion");
    await screen.findByRole("heading", { name: "Self-Exclusion" });
    fillJourney();
    fireEvent.click(screen.getByRole("button", { name: /review & confirm self-exclusion/i }));
    fireEvent.click(screen.getByRole("button", { name: "Confirm Self-Exclusion" }));

    expect(
      await screen.findByText(
        "We couldn’t activate self-exclusion right now. Please try again shortly.",
      ),
    ).toBeInTheDocument();
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  it("redirects to responsible gambling on 403 already excluded", async () => {
    stubFetch(() => Promise.resolve(json({ errorCode: "SELF_EXCLUDED" }, 403)));

    const { router } = renderRouter("/self-exclusion");
    await screen.findByRole("heading", { name: "Self-Exclusion" });
    fillJourney({ duration: "SIX_MONTHS" });
    fireEvent.click(screen.getByRole("button", { name: /review & confirm self-exclusion/i }));
    fireEvent.click(screen.getByRole("button", { name: "Confirm Self-Exclusion" }));

    await waitFor(() => expect(router.state.location.pathname).toBe("/responsible-gambling"));
    expect(await screen.findByRole("alert")).toBeInTheDocument();
    expect(getStoredSession()).toBeNull();
    expect(getExcluded()).toBe(true);
  });

  it("maps 400 field errors onto the form", async () => {
    stubFetch(() =>
      Promise.resolve(
        json(
          {
            errorCode: "VALIDATION_ERROR",
            fieldErrors: [{ field: "currentPassword", message: "Password format rejected." }],
          },
          400,
        ),
      ),
    );

    renderRouter("/self-exclusion");
    await screen.findByRole("heading", { name: "Self-Exclusion" });
    fillJourney();
    fireEvent.click(screen.getByRole("button", { name: /review & confirm self-exclusion/i }));
    fireEvent.click(screen.getByRole("button", { name: "Confirm Self-Exclusion" }));

    expect(await screen.findByText("Password format rejected.")).toBeInTheDocument();
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  it("shows the Retry-After cooldown and disables submit on 429", async () => {
    stubFetch(() =>
      Promise.resolve(json({ errorCode: "RATE_LIMIT_EXCEEDED" }, 429, { "Retry-After": "60" })),
    );

    renderRouter("/self-exclusion");
    await screen.findByRole("heading", { name: "Self-Exclusion" });
    fillJourney();
    fireEvent.click(screen.getByRole("button", { name: /review & confirm self-exclusion/i }));
    fireEvent.click(screen.getByRole("button", { name: "Confirm Self-Exclusion" }));

    expect(
      await screen.findByText("Too many requests. Please wait 60 seconds before trying again."),
    ).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /review & confirm self-exclusion/i })).toBeDisabled();
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  it("shows a retryable warning and preserves the form on 503", async () => {
    stubFetch(() => Promise.resolve(json({ errorCode: "INTERNAL_ERROR" }, 503)));

    renderRouter("/self-exclusion");
    await screen.findByRole("heading", { name: "Self-Exclusion" });
    fillJourney();
    fireEvent.click(screen.getByRole("button", { name: /review & confirm self-exclusion/i }));
    fireEvent.click(screen.getByRole("button", { name: "Confirm Self-Exclusion" }));

    expect(
      await screen.findByText(
        "We couldn’t activate self-exclusion right now. Please try again shortly.",
      ),
    ).toBeInTheDocument();
    expect(screen.getByLabelText("Confirm Current Password")).toHaveValue("StrongPass123!");
    expect(getStoredSession()).not.toBeNull();
  });

  it("sends the activation POST exactly once under double-submit", async () => {
    let resolvePost: (res: Response) => void = () => undefined;
    const postResponse = new Promise<Response>((resolve) => {
      resolvePost = resolve;
    });
    const fetchMock = stubFetch(() => postResponse);

    renderRouter("/self-exclusion");
    await screen.findByRole("heading", { name: "Self-Exclusion" });
    fillJourney();
    fireEvent.click(screen.getByRole("button", { name: /review & confirm self-exclusion/i }));
    const confirm = screen.getByRole("button", { name: "Confirm Self-Exclusion" });
    fireEvent.click(confirm);
    fireEvent.click(confirm);

    expect(postCount(fetchMock)).toBe(1);

    resolvePost(
      json(
        {
          selfExclusionId: "8f9c2a1b-4c5d-4e6f-9a0b-1c2d3e4f5a6b",
          duration: "PERMANENT",
          startsAt: "2026-12-15T10:00:00Z",
          expiresAt: null,
        },
        201,
      ),
    );
    expect(await screen.findByRole("alert")).toBeInTheDocument();
  });
});
