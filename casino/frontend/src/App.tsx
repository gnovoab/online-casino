import { Outlet } from "react-router-dom";
import { Shell } from "./components/Shell";

export function App() {
  return (
    <Shell>
      <Outlet />
    </Shell>
  );
}
