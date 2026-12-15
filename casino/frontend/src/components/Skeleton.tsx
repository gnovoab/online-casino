type SkeletonProps =
  | { variant?: "text" | "card"; decorative: true; label?: string }
  | { variant?: "text" | "card"; decorative?: false; label: string };

export function Skeleton({ label, variant = "text", decorative = false }: SkeletonProps) {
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
