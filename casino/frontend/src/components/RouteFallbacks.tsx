import { Link, useRouteError } from "react-router-dom";
import { Shell } from "./Shell";

export function NotFoundPage() {
  return (
    <section className="card" aria-labelledby="not-found-title">
      <h1 id="not-found-title">Page not found</h1>
      <p>That page doesn’t exist. Check the address or head back to the lobby.</p>
      <p>
        <Link to="/">Go to the lobby</Link>
      </p>
    </section>
  );
}

/** Root error boundary: renders inside Shell so landmarks/skip link survive a crash. */
export function RouteErrorPage() {
  useRouteError();
  return (
    <Shell>
      <section className="card" aria-labelledby="route-error-title" role="alert">
        <h1 id="route-error-title">Something went wrong</h1>
        <p>We couldn’t load that page. Please try again or return to the lobby.</p>
        <p>
          <Link to="/">Go to the lobby</Link>
        </p>
      </section>
    </Shell>
  );
}
