import { createBrowserRouter, type RouteObject } from "react-router-dom";
import { App } from "./App";
import { NotFoundPage, RouteErrorPage } from "./components/RouteFallbacks";
import { LoginPage } from "./features/auth/LoginPage";
import { RegisterPage } from "./features/auth/RegisterPage";
import { FootballPage } from "./features/football/FootballPage";
import { LobbyPage } from "./features/lobby/LobbyPage";
import { ProfilePage } from "./features/profile/ProfilePage";
import { ResponsibleGamblingPage } from "./features/responsible-gambling/ResponsibleGamblingPage";
import { SelfExclusionPage } from "./features/self-exclusion/SelfExclusionPage";
import { WalletPage } from "./features/wallet/WalletPage";
import { ProtectedRoute, PublicRoute } from "./routes/guards";
import { SlotGameRoute } from "./routes/SlotGameRoute";

export const routes: RouteObject[] = [
  {
    element: <App />,
    errorElement: <RouteErrorPage />,
    children: [
      {
        element: <PublicRoute />,
        children: [
          { path: "/", element: <LobbyPage /> },
          { path: "/responsible-gambling", element: <ResponsibleGamblingPage /> },
        ],
      },
      {
        element: <PublicRoute redirectAuthenticated="returnTo" />,
        children: [{ path: "/login", element: <LoginPage /> }],
      },
      {
        element: <PublicRoute redirectAuthenticated="home" />,
        children: [{ path: "/register", element: <RegisterPage /> }],
      },
      {
        element: <ProtectedRoute />,
        children: [
          { path: "/football", element: <FootballPage /> },
          { path: "/virtual-sports/football", element: <FootballPage /> },
          { path: "/wallet", element: <WalletPage /> },
          { path: "/profile", element: <ProfilePage /> },
          { path: "/self-exclusion", element: <SelfExclusionPage /> },
          { path: "/games/slots/:gameId", element: <SlotGameRoute /> },
        ],
      },
      { path: "*", element: <NotFoundPage /> },
    ],
  },
];

export function createAppRouter() {
  return createBrowserRouter(routes);
}
