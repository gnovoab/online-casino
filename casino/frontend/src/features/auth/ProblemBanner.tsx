import { Link } from "react-router-dom";
import { Banner } from "../../components/Banner";
import type { ProblemView } from "./useAuthProblem";

export function ProblemBanner({ view }: { view: ProblemView }) {
  return (
    <Banner tone={view.tone} politeness="assertive">
      {view.text}
      {view.support && (
        <>
          {" "}
          <Link to="/responsible-gambling">Responsible gambling support</Link>
        </>
      )}
    </Banner>
  );
}
