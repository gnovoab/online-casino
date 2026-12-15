import { useAuth } from "../../auth/authContext";

export function ResponsibleGamblingPage() {
  const { excluded } = useAuth();
  return (
    <section className="card card-narrow" aria-labelledby="responsible-gambling-title">
      <h1 id="responsible-gambling-title">Responsible Gambling &amp; Support</h1>
      {excluded && (
        <p role="alert" className="banner banner-danger">
          Your self-exclusion is now active. All sessions have been signed out. Access is blocked
          because an active self-exclusion or GAMSTOP exclusion applies to this account.
        </p>
      )}
      <p>
        Play-money only (no cash value, 18+). Support:{" "}
        <a href="https://www.gamstop.co.uk/" rel="noopener noreferrer">
          GAMSTOP
        </a>
      </p>
    </section>
  );
}
