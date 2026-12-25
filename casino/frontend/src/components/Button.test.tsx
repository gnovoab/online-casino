import { readFileSync } from "node:fs";
import { join } from "node:path";
import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { Button } from "./Button";

describe("Button", () => {
  it("renders a native button with its variant and loading state", () => {
    render(
      <Button variant="secondary" loading>
        Saving
      </Button>,
    );
    const button = screen.getByRole("button", { name: "Saving" });
    expect(button).toHaveClass("btn", "btn-secondary");
    expect(button).toBeDisabled();
    expect(button).toHaveAttribute("aria-busy", "true");
  });

  it("styles anchor buttons as flex controls with no underline and a 44px target", () => {
    const appCss = readFileSync(join(process.cwd(), "src/styles/app.css"), "utf8");
    // <Link className="btn ..."> is an anchor, not a native <button>: without
    // flex layout the min-height is ignored on the inline box (22px tall and
    // underlined), below both the 24px WCAG 2.2 AA target minimum and the
    // design-system 44px control height.
    expect(appCss).toMatch(/\.btn\s*\{[^}]*display:\s*inline-flex;/);
    expect(appCss).toMatch(/\.btn\s*\{[^}]*align-items:\s*center;/);
    expect(appCss).toMatch(/\.btn\s*\{[^}]*justify-content:\s*center;/);
    expect(appCss).toMatch(/\.btn\s*\{[^}]*text-decoration:\s*none;/);
    expect(appCss).toMatch(/\.btn\s*\{[^}]*min-height:\s*var\(--casino-spacing-11\);/);
  });
});
