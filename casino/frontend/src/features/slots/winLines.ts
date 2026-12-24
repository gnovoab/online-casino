import type { SlotGameConfig, SlotRound } from "../../api/slots";
import { formatPlay } from "./formatPlay";

export const lineNumber = (config: SlotGameConfig, paylineId: string) =>
  config.paylines.findIndex((line) => line.paylineId === paylineId) + 1;

export const symbolLabel = (config: SlotGameConfig, symbolId: string) =>
  config.symbols.find((symbol) => symbol.id === symbolId)?.label ?? symbolId;

export function winLines(config: SlotGameConfig, round: SlotRound): string[] {
  return round.lineWins.map(
    (win) =>
      `Line ${lineNumber(config, win.paylineId)}: ${symbolLabel(config, win.symbolId)} ×${win.matchCount} — ${formatPlay(win.lineWinMinorUnits / 100)}`,
  );
}
