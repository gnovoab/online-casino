import { useMemo, useState, type ReactNode } from "react";
import { AuthContext, type Session } from "./authContext";

export function AuthProvider({ children }: { children: ReactNode }) {
  const [session, setSession] = useState<Session | null>(null);
  const value = useMemo(
    () => ({ session, setSession, clearSession: () => setSession(null) }),
    [session],
  );
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}
