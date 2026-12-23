import { apiRequest } from "./client";

/**
 * Hand-written subset of `GameConfigResponse` from
 * `casino-games/slot-engine/openapi.yaml`, limited to the fields the route reads.
 * Not generated: not covered by `npm run api:check`.
 */
export interface SlotGameConfig {
  gameId: string;
  displayName: string;
}

export async function getSlotConfig(gameId: string, signal?: AbortSignal): Promise<SlotGameConfig> {
  const config = await apiRequest<SlotGameConfig>(
    "GET",
    `/v1/slots/${encodeURIComponent(gameId)}/config`,
    { headers: { "X-Casino-Client": "web" }, signal },
  );
  if (typeof config?.displayName !== "string" || !config.displayName)
    throw new Error("Malformed slot config response");
  return config;
}
