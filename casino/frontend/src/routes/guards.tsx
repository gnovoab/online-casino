import { Navigate, Outlet, useLocation, useSearchParams } from "react-router-dom";
import { useAuth } from "../auth/authContext";
import { Skeleton } from "../components/Skeleton";
import { safeReturnTo } from "../features/auth/returnTo";

type PublicRouteProps = {
  /** When set, an authenticated session is redirected instead of rendering the route. */
  redirectAuthenticated?: "home" | "returnTo";
};

export function PublicRoute({ redirectAuthenticated }: PublicRouteProps = {}) {
  const { session, loading } = useAuth();
  const [params] = useSearchParams();

  if (redirectAuthenticated) {
    if (loading) return <Skeleton label="Loading account" variant="card" />;
    if (session) {
      const target =
        redirectAuthenticated === "returnTo" ? safeReturnTo(params.get("returnTo")) : "/";
      return <Navigate to={target} replace />;
    }
  }
  return <Outlet />;
}

export function ProtectedRoute() {
  const { session, loading } = useAuth();
  const location = useLocation();

  if (loading) return <Skeleton label="Loading page" variant="card" />;
  if (!session) {
    const returnTo = encodeURIComponent(
      safeReturnTo(location.pathname + location.search + location.hash),
    );
    return <Navigate to={`/login?returnTo=${returnTo}`} replace />;
  }
  return <Outlet />;
}
