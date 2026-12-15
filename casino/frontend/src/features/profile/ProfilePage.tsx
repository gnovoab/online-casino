import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { apiRequest, type PlayerProfileResponse } from "../../api/client";
import { useAuth } from "../../auth/authContext";
import { Banner } from "../../components/Banner";
import { Button } from "../../components/Button";
import { Skeleton } from "../../components/Skeleton";

function formatDate(iso: string): string {
  return new Intl.DateTimeFormat("en-GB", { dateStyle: "medium", timeZone: "UTC" }).format(
    new Date(iso),
  );
}

const STATUS_BADGE_CLASS: Record<PlayerProfileResponse["status"], string> = {
  ACTIVE: "badge badge-success",
  SELF_EXCLUDED: "badge badge-danger",
};

export function ProfilePage() {
  const { session } = useAuth();
  const [profile, setProfile] = useState<PlayerProfileResponse | null>(null);
  const [error, setError] = useState(false);
  const [loading, setLoading] = useState(true);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let cancelled = false;
    apiRequest<PlayerProfileResponse>("GET", "/v1/players/me")
      .then((res) => {
        if (cancelled) return;
        setProfile(res);
        setError(false);
        setLoading(false);
      })
      .catch(() => {
        if (cancelled) return;
        setError(true);
        setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [attempt]);

  // Session cleared mid-flight (401 refresh failure / 403 exclusion): the guard
  // redirects; render nothing rather than flashing an error state.
  if (!session) return null;

  // Initial load only: a refetch after failure keeps the error card mounted
  // (below) with Retry disabled, instead of swapping back to the skeleton (S-5).
  if (loading && !error) return <Skeleton label="Loading profile" variant="card" />;

  if (error || !profile) {
    return (
      <section
        className="card card-narrow"
        aria-labelledby="profile-title"
        aria-busy={loading || undefined}
      >
        <h1 id="profile-title">Player Profile</h1>
        <Banner tone="warning">We couldn’t load your profile right now.</Banner>
        <Button
          type="button"
          variant="secondary"
          loading={loading}
          onClick={() => {
            setLoading(true);
            setAttempt((n) => n + 1);
          }}
        >
          Retry
        </Button>
      </section>
    );
  }

  return (
    <div className="stack">
      <section className="card card-narrow" aria-labelledby="profile-title">
        <h1 id="profile-title">Player Profile</h1>
        <dl className="profile-details">
          <dt>Username</dt>
          <dd>{profile.username}</dd>
          <dt>Email</dt>
          <dd>{profile.email}</dd>
          <dt>Name</dt>
          <dd>
            {profile.firstName} {profile.lastName}
          </dd>
          <dt>Account Status</dt>
          <dd>
            <span className={STATUS_BADGE_CLASS[profile.status]}>{profile.status}</span>
          </dd>
          <dt>Member Since</dt>
          <dd>{formatDate(profile.createdAt)}</dd>
          <dt>Previous Sign-In</dt>
          <dd>{session.lastLoginAt ? formatDate(session.lastLoginAt) : "First sign-in"}</dd>
        </dl>
      </section>
      <section className="card card-narrow" aria-labelledby="profile-rg-title">
        <h2 id="profile-rg-title">Responsible Gambling</h2>
        <p>
          <Link to="/self-exclusion">Manage Self-Exclusion</Link>
        </p>
        <p>
          <Link to="/responsible-gambling">Responsible Gambling &amp; Support</Link>
        </p>
      </section>
    </div>
  );
}
