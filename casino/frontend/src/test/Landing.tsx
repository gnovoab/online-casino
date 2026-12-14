import { useLocation } from "react-router-dom";
import { useAuth } from "../auth/authContext";

export function Landing() {
  const { session } = useAuth();
  const loc = useLocation();
  return (
    <p>
      landed {loc.pathname}
      {loc.search} token={session?.accessToken ?? "none"}
    </p>
  );
}
