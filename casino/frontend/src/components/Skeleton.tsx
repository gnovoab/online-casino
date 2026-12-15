export function Skeleton({
  label,
  variant = "text",
  decorative = false,
}: {
  label: string;
  variant?: "text" | "card";
  /** Visual-only placeholder: suppresses the live region (used when another skeleton announces). */
  decorative?: boolean;
}) {
  if (decorative) {
    return (
      <div className={`skeleton skeleton-${variant}`} aria-hidden="true">
        <span className="skeleton-shape" aria-hidden="true" />
      </div>
    );
  }
  return (
    <div className={`skeleton skeleton-${variant}`} role="status" aria-busy="true">
      <span className="sr-only">{label}</span>
      <span className="skeleton-shape" aria-hidden="true" />
    </div>
  );
}
