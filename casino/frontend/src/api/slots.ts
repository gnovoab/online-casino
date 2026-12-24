import { apiRequest, apiRequestDetailed, type RequestOptions } from "./client";

import type { components } from "./slotsSchema";

type Schemas = components["schemas"];

/** The fields the route reads, taken from the generated slot-engine contract types. */
export type SlotGameConfig = Pick<
  Schemas["GameConfigResponse"],
  | "gameId"
  | "displayName"
  | "costInCredits"
  | "gridDimensions"
  | "paylines"
  | "coinValuesMinorUnits"
  | "defaultCoinValueMinorUnits"
  | "mathVersion"
  | "mechanicType"
  | "targetRtpBps"
  | "maxWinMultiplier"
  | "paytable"
> & { symbols: Pick<Schemas["SymbolDefinition"], "id" | "label">[] };

/** A `Record`, so a status added to or removed from the contract fails `tsc`. */
const STATUSES: Record<Schemas["RoundStatus"], true> = {
  INITIATED: true,
  WAGER_UNKNOWN: true,
  PAYOUT_PENDING: true,
  SETTLED: true,
  FAILED: true,
  RECONCILIATION_REQUIRED: true,
};

export type LineWin = Pick<
  Schemas["PaylineWinStep"],
  "paylineId" | "symbolId" | "matchCount" | "lineWinMinorUnits"
>;

export type SlotRound = Pick<
  Schemas["RoundResponse"],
  "roundId" | "status" | "totalWin" | "balanceAfterWager" | "balanceAfterPayout"
> & {
  /** `grid[reel][row]`; set only on `SETTLED` and `PAYOUT_PENDING`. */
  grid: Schemas["SpinLandStep"]["grid"] | null;
  lineWins: LineWin[];
  /** From the reply's `Retry-After` header; delays the next status read. */
  retryAfterSeconds?: number;
};

const headers = { "X-Casino-Client": "web" };
const base = (gameId: string) => `/v1/slots/${encodeURIComponent(gameId)}`;
const isMoney = (value: unknown) => value === null || Number.isFinite(value);

export async function getSlotConfig(gameId: string, signal?: AbortSignal): Promise<SlotGameConfig> {
  const config = await apiRequest<SlotGameConfig>("GET", `${base(gameId)}/config`, {
    headers,
    signal,
  });
  if (
    !config?.displayName ||
    !Number.isInteger(config.costInCredits) ||
    !Array.isArray(config.gridDimensions?.reelHeights) ||
    !Array.isArray(config.paylines) ||
    !config.symbols?.length ||
    !config.coinValuesMinorUnits?.includes(config.defaultCoinValueMinorUnits) ||
    // The Paytable & Rules view states these to the player, so none may be guessed.
    !config.mathVersion ||
    !config.mechanicType ||
    ![config.targetRtpBps, config.maxWinMultiplier].every(Number.isInteger) ||
    !config.paytable?.length ||
    !config.paytable.every((entry) => Number.isInteger(entry.payInCredits))
  )
    throw new Error("Malformed slot config response");
  return config;
}

/** Validates a `RoundResponse` before any of it reaches the balance or the screen. */
function toRound(raw: unknown, config: SlotGameConfig): SlotRound {
  const round = raw as SlotRound & { currency?: string; steps?: Schemas["Step"][] | null };
  const fail = () => new Error("Malformed round response");
  if (
    typeof round?.roundId !== "string" ||
    !Object.hasOwn(STATUSES, round.status) ||
    round.currency !== "PLAY" ||
    ![round.totalWin, round.balanceAfterWager, round.balanceAfterPayout].every(isMoney)
  )
    throw fail();
  if (round.status !== "SETTLED" && round.status !== "PAYOUT_PENDING")
    return { ...round, grid: null, lineWins: [] };

  const steps = Array.isArray(round.steps) ? round.steps : [];
  const grid =
    steps[0]?.type === "SPIN_LAND" ? (steps[0] as Schemas["SpinLandStep"]).grid : undefined;
  const { reelCount, reelHeights } = config.gridDimensions;
  const lineWins = steps.filter((step) => step.type === "PAYLINE_WIN") as LineWin[];
  if (
    grid?.length !== reelCount ||
    !grid.every((reel, i) => reel.length === reelHeights[i]) ||
    !steps.some((step) => step.type === "ROUND_COMPLETE") ||
    !lineWins.every((win) => Number.isInteger(win.lineWinMinorUnits)) ||
    round.totalWin === null ||
    (round.status === "SETTLED" && round.balanceAfterPayout === null)
  )
    throw fail();
  return { ...round, grid, lineWins };
}

/** `null` is `204`: this player has never played this game. */
export async function getLatestRound(
  gameId: string,
  config: SlotGameConfig,
  signal?: AbortSignal,
): Promise<SlotRound | null> {
  const path = `${base(gameId)}/rounds/latest`;
  const raw = await apiRequest<unknown>("GET", path, { headers, signal });
  return raw === undefined ? null : toRound(raw, config);
}

async function readRound(
  method: "GET" | "POST",
  path: string,
  options: RequestOptions,
  config: SlotGameConfig,
): Promise<SlotRound> {
  const { data, retryAfterSeconds } = await apiRequestDetailed<unknown>(method, path, options);
  return { ...toRound(data, config), retryAfterSeconds };
}

export function getRound(
  gameId: string,
  roundId: string,
  config: SlotGameConfig,
  signal?: AbortSignal,
): Promise<SlotRound> {
  const path = `${base(gameId)}/rounds/${encodeURIComponent(roundId)}`;
  return readRound("GET", path, { headers, signal }, config);
}

/** The server decides the outcome; the body carries the bet only. */
export function postSpin(
  gameId: string,
  coinValueMinorUnits: number,
  idempotencyKey: string,
  config: SlotGameConfig,
): Promise<SlotRound> {
  const body = { coinValueMinorUnits } satisfies Schemas["SpinRequest"];
  const options = { headers, idempotencyKey, body };
  return readRound("POST", `${base(gameId)}/rounds`, options, config);
}
