import { lazy, Suspense } from "react";
import { Skeleton } from "../components/Skeleton";

/** Code-split so that other routes never download the slot chunk (AC-UI-4). */
const SlotGamePage = lazy(() =>
  import("../features/slots/SlotGamePage").then((module) => ({ default: module.SlotGamePage })),
);

export function SlotGameRoute() {
  return (
    <Suspense fallback={<Skeleton label="Loading Classic 3-Reel…" variant="card" />}>
      <SlotGamePage />
    </Suspense>
  );
}
