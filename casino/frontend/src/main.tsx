import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { RouterProvider } from "react-router-dom";
import { AuthProvider } from "./auth/AuthProvider";
import { UatBanner } from "./components/UatBanner";
import { createAppRouter } from "./router";
import "@fontsource-variable/inter";
import "./styles/tokens.css";
import "./styles/app.css";

const router = createAppRouter();

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <UatBanner />
    <AuthProvider>
      <RouterProvider router={router} />
    </AuthProvider>
  </StrictMode>,
);
