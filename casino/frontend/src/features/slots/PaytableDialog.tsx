import { useRef, useState } from "react";
import type { SlotGameConfig } from "../../api/slots";
import { Button } from "../../components/Button";
import { Modal } from "../../components/Modal";
import { formatPlay } from "./formatPlay";

/** Row names of a three-row board; any other height is numbered from the top. */
const ROWS = ["top", "middle", "bottom"];

type Props = {
  config: SlotGameConfig;
  /** The selected coin value, in minor units. */
  coin: number;
};

/** The "Paytable & Rules" button and its dialog (ui-spec §3.5). Reads the served config only. */
export function PaytableDialog({ config, coin }: Props) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <p>
        <Button
          type="button"
          variant="secondary"
          aria-haspopup="dialog"
          aria-expanded={open}
          onClick={() => setOpen(true)}
        >
          Paytable &amp; Rules
        </Button>
      </p>
      <Modal open={open} onClose={() => setOpen(false)} title="Paytable & Rules">
        <PaytableContent config={config} coin={coin} onClose={() => setOpen(false)} />
      </Modal>
    </>
  );
}

function PaytableContent({ config, coin, onClose }: Props & { onClose: () => void }) {
  const closeRef = useRef<HTMLButtonElement>(null);
  const { costInCredits, paylines, paytable, symbols, gridDimensions, mechanicType } = config;
  const { reelCount, reelHeights } = gridDimensions;
  const rowCount = Math.max(...reelHeights);
  const totalMinor = coin * costInCredits;
  const coinText = formatPlay(coin / 100);
  const lineCount = paylines.length;
  const rowName = (row: number) => (rowCount === 3 ? ROWS[row] : `row ${row + 1}`);

  return (
    <>
      {/* First, so that opening the dialog does not scroll it to the end. */}
      <Button ref={closeRef} type="button" variant="secondary" onClick={onClose}>
        Close
      </Button>
      <p>
        Current bet: {formatPlay(totalMinor / 100)} ({coinText} coin × {costInCredits} fixed
        paylines)
      </p>

      <h3>Symbols &amp; Payouts</h3>
      <p>
        Payouts are shown for your selected coin value of {coinText}. All {lineCount} paylines are
        always active; line wins are multiplied by your coin value.
      </p>
      <ul>
        {symbols.map((symbol) => {
          const pays = paytable.filter(
            (entry) => entry.symbolId === symbol.id && entry.scope === "PAYLINE",
          );
          return (
            <li key={symbol.id}>
              {pays.length === 0 && `${symbol.label} — no payout`}
              {pays.map((entry) => (
                <div key={entry.matchCount}>
                  {entry.matchCount} × {symbol.label} —{" "}
                  {formatPlay((entry.payInCredits * coin) / 100)}
                </div>
              ))}
            </li>
          );
        })}
      </ul>

      <h3>Paylines ({lineCount} fixed)</h3>
      <p>All {lineCount} fixed paylines are active on every spin.</p>
      <p>
        A line wins when matching symbols run from left to right, starting on the first reel, with
        no gap. Each line pays only its highest matching payout; wins on different lines are added
        together.
      </p>
      <ol className="slot-paylines">
        {paylines.map((line, index) => (
          <li key={line.paylineId}>
            <p>
              Line {index + 1}: {line.rows.map(rowName).join(", ")}
            </p>
            {/* A picture of the text above, so hidden from screen readers. */}
            <table className="slot-diagram" aria-hidden="true">
              <tbody>
                {Array.from({ length: rowCount }, (_, row) => (
                  <tr key={row}>
                    {line.rows.map((onRow, reel) => (
                      <td key={reel} className={onRow === row ? "slot-diagram-on" : undefined}>
                        {onRow === row && index + 1}
                      </td>
                    ))}
                  </tr>
                ))}
              </tbody>
            </table>
          </li>
        ))}
      </ol>

      <h3>Game information</h3>
      <p>
        Maximum win: {config.maxWinMultiplier}× your total bet (
        {formatPlay((totalMinor * config.maxWinMultiplier) / 100)}) per spin.
      </p>
      <p>Theoretical RTP: {(config.targetRtpBps / 100).toFixed(2)}%</p>
      <p>Math version: {config.mathVersion}</p>
      <p>
        Mechanic: {mechanicType === "FIXED_PAYLINES" ? "Fixed paylines" : mechanicType} ({reelCount}
        ×{rowCount} grid, {lineCount} fixed paylines)
      </p>

      <p>
        <strong>For-Fun Play-Money (PLAY Credits) Only — No Real Money</strong>
      </p>
      <p>PLAY credits have no cash value.</p>
    </>
  );
}
