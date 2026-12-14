import { forwardRef } from "react";

type Props = { errors: Record<string, string>; labels: Record<string, string> };

export const ErrorSummary = forwardRef<HTMLDivElement, Props>(function ErrorSummary(
  { errors, labels },
  ref,
) {
  return (
    <div ref={ref} className="banner banner-danger" role="alert" tabIndex={-1}>
      <p>Please fix the following:</p>
      <ul>
        {Object.entries(errors).map(([field, message]) => (
          <li key={field}>
            <a href={`#${field}`}>{labels[field] ?? field}</a>: {message}
          </li>
        ))}
      </ul>
    </div>
  );
});
