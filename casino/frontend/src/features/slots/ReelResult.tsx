import type { SlotGameConfig, SlotRound } from "../../api/slots";
import { formatPlay } from "./formatPlay";
import { lineNumber, symbolLabel, winLines } from "./winLines";

/** Draws the server's grid; with no round it draws a fixed preview, never a random one. */
export function ReelResult({
  config,
  round,
  ready,
}: {
  config: SlotGameConfig;
  round: SlotRound | null;
  ready: boolean;
}) {
  const { reelHeights } = config.gridDimensions;
  const grid =
    round?.grid ?? reelHeights.map((rows) => Array<string>(rows).fill(config.symbols[0]!.id));
  /** Numbers of the winning paylines that cross a cell. */
  const winsAt = (reel: number, row: number) =>
    (round?.lineWins ?? [])
      .filter(
        (win) =>
          reel < win.matchCount &&
          config.paylines.find((line) => line.paylineId === win.paylineId)?.rows[reel] === row,
      )
      .map((win) => lineNumber(config, win.paylineId));

  return (
    <>
      <table className="slot-grid">
        <caption>{round ? "Reels" : "Idle reel preview — no round played yet"}</caption>
        <thead className="sr-only">
          <tr>
            {grid.map((_, reel) => (
              <th key={reel} scope="col">
                Reel {reel + 1}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {Array.from({ length: Math.max(...reelHeights) }, (_, row) => (
            <tr key={row}>
              {grid.map((symbols, reel) => {
                const wins = winsAt(reel, row);
                return (
                  <td key={reel} className={wins.length ? "slot-cell-win" : undefined}>
                    <span className="sr-only">Row {row + 1}: </span>
                    {symbols[row] && symbolLabel(config, symbols[row])}
                    {wins.length > 0 && <small> WIN {wins.join("·")}</small>}
                  </td>
                );
              })}
            </tr>
          ))}
        </tbody>
      </table>
      <h2>Spin result</h2>
      {!round && ready && <p>Ready to spin.</p>}
      {round && round.totalWin === 0 && <p>No win this spin.</p>}
      {round && Boolean(round.totalWin) && (
        <>
          <ul>
            {winLines(config, round).map((line) => (
              <li key={line}>{line}</li>
            ))}
          </ul>
          <p>Total win: {formatPlay(round.totalWin!)}</p>
        </>
      )}
    </>
  );
}
