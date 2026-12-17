import { apiRequest, apiRequestDetailed } from "./client";
import type { components } from "./footballSchema";

/** Generated Sportsbook Player API types (`virtual-sports/football/openapi-sportsbook-player.yaml`). */
export type AvailabilityStatus = components["schemas"]["PlayerMarketAvailabilityStatus"];
export type SelectionView = components["schemas"]["SelectionView"];
export type MarketView = components["schemas"]["MarketView"];
export type MatchView = components["schemas"]["MatchView"];
export type MatchListResponse = components["schemas"]["MatchListResponse"];
export type PlaceBetRequest = components["schemas"]["PlaceBetRequest"];
export type BetStatus = components["schemas"]["BetStatus"];
export type BetResponse = components["schemas"]["BetResponse"];
export type BetPageResponse = components["schemas"]["BetPageResponse"];

const PAGE_SIZE = 20;

export function listMatches(): Promise<MatchListResponse> {
  return apiRequest("GET", `/v1/matches?page=0&pageSize=${PAGE_SIZE}`);
}

export function listMyBets(page = 0): Promise<BetPageResponse> {
  return apiRequest("GET", `/v1/bets?page=${page}&pageSize=${PAGE_SIZE}`);
}

export function getMyBet(betId: string): Promise<BetResponse> {
  return apiRequest("GET", `/v1/bets/${encodeURIComponent(betId)}`);
}

export interface PlacementResult {
  /** HTTP status (200/201/202) — callers must still branch on `bet.status`, never assume 2xx is accepted. */
  httpStatus: number;
  bet: BetResponse;
}

export async function placeSingleBet(
  body: PlaceBetRequest,
  idempotencyKey: string,
): Promise<PlacementResult> {
  const res = await apiRequestDetailed<BetResponse>("POST", "/v1/bets", {
    body,
    idempotencyKey,
  });
  return { httpStatus: res.status, bet: res.data };
}
