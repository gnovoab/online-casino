export function Skeleton({
  label,
  variant = "text",
}: {
  label: string;
  variant?: "text" | "card";
}) {
  return (
    <div
      className={`skeleton skeleton-${variant}`}
      role="status"
      aria-busy="true"
      aria-label={label}
    >
      <span className="skeleton-shape" aria-hidden="true" />
    </div>
  );
}
