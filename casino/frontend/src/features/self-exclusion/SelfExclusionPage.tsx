import { Link } from "react-router-dom";

export function SelfExclusionPage() {
  return (
    <section className="card card-narrow" aria-labelledby="self-exclusion-title">
      <h1 id="self-exclusion-title">Self-Exclusion</h1>
      <p>Self-exclusion controls are coming soon.</p>
      <p>
        If you need support right now, visit{" "}
        <Link to="/responsible-gambling">Responsible Gambling &amp; Support</Link>.
      </p>
    </section>
  );
}
