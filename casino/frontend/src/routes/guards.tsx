import { Navigate, Outlet, useLocation, useSearchParams } from "react-router-dom";
import { useAuth } from "../auth/authContext";
import { Skeleton } from "../components/Skeleton";
import { safeReturnTo } from "../features/auth/returnTo";

type PublicRouteProps = {
  redirectAuthenticated?: "home" | "returnTo";
};

export function PublicRoute({ redirectAuthenticated }: PublicRouteProps = {}) {
  const { session, loading } = useAuth();
  const [params] = useSearchParams();

  if (redirectAuthenticated) {
    if (loading) return <Skeleton decorative variant="card" />;
    if (session) {
      const target =
        redirectAuthenticated === "returnTo" ? safeReturnTo(params.get("returnTo")) : "/";
      return <Navigate to={target} replace />;
    }
  }
  return <Outlet />;
}

export function ProtectedRoute() {
  const { session, excluded, loading, logoutInProgress } = useAuth();
  const location = useLocation();

  // Explicit logout owns its landing on `/` with the signed-out banner; do not
  // race it with a session-expired redirect to /login while the logout settles.
  if (loading || logoutInProgress) return <Skeleton decorative variant="card" />;
  if (!session) {
    // A terminal exclusion has its own non-promotional landing (AC-WAL-8/AC-SITE-4);
    // ordinary unauthenticated visits go to login with a validated returnTo.
    if (excluded) return <Navigate to="/responsible-gambling" replace />;
    const returnTo = encodeURIComponent(
      safeReturnTo(location.pathname + location.search + location.hash),
    );
    return <Navigate to={`/login?returnTo=${returnTo}`} replace state={{ sessionExpired: true }} />;
  }
  return <Outlet />;
}
