import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { App } from "./App";

describe("App walking skeleton", () => {
  it("renders the play-money casino heading and notice", () => {
    render(<App />);
    expect(
      screen.getByRole("heading", { name: /online casino \(play money\)/i }),
    ).toBeInTheDocument();
    expect(screen.getByRole("note")).toHaveTextContent(/no real money/i);
  });
});
