import { readFileSync } from "node:fs";
import { join } from "node:path";
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { UatBanner } from "./UatBanner";

function setEnvironment(content: string | null): void {
  document.head.querySelector('meta[name="casino-environment"]')?.remove();
  if (content === null) return;
  const meta = document.createElement("meta");
  meta.name = "casino-environment";
  meta.content = content;
  document.head.append(meta);
}

describe("UatBanner (#243)", () => {
  afterEach(() => {
    cleanup();
    setEnvironment(null);
  });

  it("shows the exact UAT notice with a warning tone when the marker is uat", () => {
    setEnvironment("uat");
    render(<UatBanner />);
    const banner = screen.getByRole("status");
    expect(banner).toHaveTextContent("UAT test environment - do not enter real personal data");
    expect(banner).toHaveClass("banner-warning");
  });

  it.each([null, "", "local", "production", "uat-not", "UAT", " uat "])(
    "renders nothing when the marker is %j",
    (content) => {
      setEnvironment(content);
      render(<UatBanner />);
      expect(screen.queryByText(/UAT test environment/)).not.toBeInTheDocument();
    },
  );

  it("ships index.html with an empty marker and noindex meta, and robots.txt disallowing all", () => {
    const root = join(process.cwd());
    const html = readFileSync(join(root, "index.html"), "utf8");
    // Literal, exactly once (the container guard and Dockerfile depend on this exact string).
    expect(html.split('<meta name="casino-environment" content="" />')).toHaveLength(2);
    expect(html.split('<meta name="casino-environment"')).toHaveLength(2);
    expect(html).toMatch(/<meta name="robots" content="noindex, nofollow, noarchive" \/>/);
    expect(readFileSync(join(root, "public/robots.txt"), "utf8")).toBe(
      "User-agent: *\nDisallow: /\n",
    );
  });
});
