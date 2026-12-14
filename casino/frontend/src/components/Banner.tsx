import type { ReactNode } from "react";

type Props = {
  tone: "info" | "success" | "warning" | "danger";
  politeness?: "polite" | "assertive";
  children: ReactNode;
};

/** `assertive` renders role="alert"; `polite` renders role="status" (aria-live="polite"). */
export function Banner({ tone, politeness = "polite", children }: Props) {
  return (
    <div className={`banner banner-${tone}`} role={politeness === "assertive" ? "alert" : "status"}>
      {children}
    </div>
  );
}
