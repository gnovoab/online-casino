import { isUatEnvironment } from "../config/environment";
import { Banner } from "./Banner";

/** Persistent UAT notice (board #243); rendered only when the runtime marker is `uat`. */
export function UatBanner() {
  if (!isUatEnvironment()) return null;
  return <Banner tone="warning">UAT test environment - do not enter real personal data</Banner>;
}
