import { StrictMode } from "react";
import { render } from "@testing-library/react";
import { RouterProvider, createMemoryRouter } from "react-router-dom";
import { AuthProvider } from "../auth/AuthProvider";
import { routes } from "../router";

export function renderRouter(initialPath = "/", strictMode = false) {
  const router = createMemoryRouter(routes, { initialEntries: [initialPath] });
  const tree = (
    <AuthProvider>
      <RouterProvider router={router} />
    </AuthProvider>
  );
  const result = render(strictMode ? <StrictMode>{tree}</StrictMode> : tree);
  return { router, ...result };
}
