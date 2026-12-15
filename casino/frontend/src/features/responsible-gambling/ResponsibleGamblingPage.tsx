import { Link } from "react-router-dom";
import { useAuth } from "../../auth/authContext";

const SUPPORT_LINKS = [
  { label: "GAMSTOP", href: "https://www.gamstop.co.uk/" },
  { label: "BeGambleAware", href: "https://www.begambleaware.org/" },
  { label: "GamCare", href: "https://www.gamcare.org.uk/" },
] as const;

export function ResponsibleGamblingPage() {
  const { session, excluded } = useAuth();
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
        {SUPPORT_LINKS.map((link, index) => (
          <span key={link.label}>
            {index > 0 && " · "}
            <a href={link.href} rel="noopener noreferrer">
              {link.label}
            </a>
          </span>
        ))}
      </p>
      {session && !excluded && (
        <p>
          Need a break? <Link to="/self-exclusion">Set up self-exclusion</Link>
        </p>
      )}
    </section>
  );
}
