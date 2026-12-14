import { Route, Routes } from "react-router-dom";
import { Shell } from "./components/Shell";
import { LoginPage } from "./features/auth/LoginPage";
import { RegisterPage } from "./features/auth/RegisterPage";

function Lobby() {
  return (
    <>
      <h1>Online Casino (Play Money)</h1>
      <p role="note">For entertainment only — no real money.</p>
      <section aria-label="Lobby">
        <p>Walking skeleton ready for Phase 1 implementation.</p>
      </section>
    </>
  );
}

export function App() {
  return (
    <Shell>
      <Routes>
        <Route path="/" element={<Lobby />} />
        <Route path="/login" element={<LoginPage />} />
        <Route path="/register" element={<RegisterPage />} />
      </Routes>
    </Shell>
  );
}
