/**
 * Runtime environment marker (board #243). The built artefact ships with an empty
 * `<meta name="casino-environment" content="">`; the host sets it to `uat` at deploy
 * time, so the tested artefact is the promoted artefact (no build-time flag). Exact match only:
 * the container guard writes exactly `uat` or leaves it empty (ai-task-board#270).
 */
export function isUatEnvironment(doc: Document = document): boolean {
  const content = doc.querySelector('meta[name="casino-environment"]')?.getAttribute("content");
  return content === "uat";
}
