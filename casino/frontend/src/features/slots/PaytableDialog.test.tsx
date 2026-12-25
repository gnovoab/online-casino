import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { wipeSession } from "../../auth/sessionStore";
import { renderRouter } from "../../test/renderRouter";
import { slotConfig } from "../../test/slotTestData";

const CONFIG = "/v1/slots/classic-3reel/config";
const pay = (symbolId: string, matchCount: number, payInCredits: number) => ({
  symbolId,
  matchCount,
  scope: "PAYLINE",
  payInCredits,
});

/** The symbols, paylines and paytable of math pack `classic-3reel` 1.0.0. */
const served = {
  ...slotConfig,
  symbols: ["Seven", "Bell", "Bar", "Melon", "Lemon", "Orange", "Cherry"].map((label) => ({
    id: label.toUpperCase(),
    label,
  })),
  paylines: [
    [1, 1, 1],
    [0, 0, 0],
    [2, 2, 2],
    [0, 1, 2],
    [2, 1, 0],
  ].map((rows, index) => ({ paylineId: `LINE_${index + 1}`, rows })),
  paytable: [
    pay("SEVEN", 3, 400),
    pay("BELL", 3, 250),
    pay("BAR", 3, 50),
    pay("MELON", 3, 30),
    pay("LEMON", 3, 20),
    pay("CHERRY", 3, 10),
    pay("CHERRY", 2, 5),
    pay("ORANGE", 3, 5),
  ],
};

function serve(config: object) {
  const fn = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>((url) => {
    if (url.endsWith("/rounds/latest")) return Promise.resolve(new Response(null, { status: 204 }));
    let body: object = { balance: 100, currency: "PLAY" };
    if (url === "/v1/auth/refresh") body = { accessToken: "a", expiresInSeconds: 900 };
    if (url === CONFIG) body = config;
    return Promise.resolve(new Response(JSON.stringify(body)));
  });
  vi.stubGlobal("fetch", fn);
  return fn;
}

const trigger = () => screen.findByRole("button", { name: "Paytable & Rules" });

async function openWithKeyboard(key = "{Enter}") {
  const button = await trigger();
  button.focus();
  await userEvent.keyboard(key);
  return within(screen.getByRole("dialog", { name: "Paytable & Rules" }));
}

beforeEach(() => wipeSession(false));
afterEach(() => vi.unstubAllGlobals());

describe("Paytable & Rules (AC-UI-5)", () => {
  it("states every payout, line and rule for the default stake before any wager", async () => {
    const fetchFn = serve(served);
    renderRouter("/games/slots/classic-3reel");
    const dialog = await openWithKeyboard();

    const text = screen.getByRole("dialog").textContent;
    expect(text).toContain("Current bet: 1.00 PLAY (0.20 PLAY coin × 5 fixed paylines)");
    for (const payout of [
      "3 × Seven — 80.00 PLAY",
      "3 × Bell — 50.00 PLAY",
      "3 × Bar — 10.00 PLAY",
      "3 × Melon — 6.00 PLAY",
      "3 × Lemon — 4.00 PLAY",
      "3 × Orange — 1.00 PLAY",
      "3 × Cherry — 2.00 PLAY",
      "2 × Cherry — 1.00 PLAY",
    ])
      expect(text).toContain(payout);
    for (const line of [
      "Line 1: middle, middle, middle",
      "Line 2: top, top, top",
      "Line 3: bottom, bottom, bottom",
      "Line 4: top, middle, bottom",
      "Line 5: bottom, middle, top",
    ])
      expect(dialog.getByText(line)).toBeInTheDocument();
    expect(text).toContain("from left to right, starting on the first reel");
    expect(text).toContain("Maximum win: 100× your total bet (100.00 PLAY) per spin.");
    expect(text).toContain("Theoretical RTP: 96.00%");
    expect(text).toContain("Math version: 1.0.0");
    expect(text).toContain("For-Fun Play-Money (PLAY Credits) Only — No Real Money");
    // Only the session refresh is a POST: no wager was placed.
    expect(fetchFn.mock.calls.filter(([, init]) => init?.method === "POST")).toHaveLength(1);
  });

  it("scales payouts and maximum win to the selected stake", async () => {
    serve(served);
    renderRouter("/games/slots/classic-3reel");
    const increase = await screen.findByRole("button", { name: "Increase bet" });
    await waitFor(() => expect(increase).toBeEnabled());
    await userEvent.click(increase);
    await openWithKeyboard();

    const text = screen.getByRole("dialog").textContent;
    expect(text).toContain("Current bet: 2.50 PLAY");
    expect(text).toContain("3 × Seven — 200.00 PLAY");
    expect(text).toContain("Maximum win: 100× your total bet (250.00 PLAY)");
  });

  it("takes RTP, version and maximum win from the served config", async () => {
    serve({ ...served, targetRtpBps: 9450, mathVersion: "2.3.4", maxWinMultiplier: 50 });
    renderRouter("/games/slots/classic-3reel");
    await openWithKeyboard();

    const text = screen.getByRole("dialog").textContent;
    expect(text).toContain("Theoretical RTP: 94.50%");
    expect(text).toContain("Math version: 2.3.4");
    expect(text).toContain("Maximum win: 50× your total bet (50.00 PLAY)");
  });

  it.each(["{Enter}", " "])(
    "opens with %j, closes on Escape and returns focus to its button",
    async (key) => {
      serve(served);
      renderRouter("/games/slots/classic-3reel");
      const dialog = await openWithKeyboard(key);
      expect(dialog.getByRole("button", { name: "Close" })).toHaveFocus();

      await userEvent.keyboard("{Escape}");
      expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
      expect(await trigger()).toHaveFocus();

      await openWithKeyboard(key);
      await userEvent.keyboard("{Enter}"); // on Close
      expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
      expect(await trigger()).toHaveFocus();
    },
  );

  it.each(["paytable", "mathVersion", "targetRtpBps", "maxWinMultiplier"])(
    "refuses a config without %s rather than guessing it",
    async (field) => {
      serve({ ...served, [field]: undefined });
      renderRouter("/games/slots/classic-3reel");

      expect(
        await screen.findByRole("heading", { name: "Couldn’t load this game" }),
      ).toBeInTheDocument();
    },
  );
});
