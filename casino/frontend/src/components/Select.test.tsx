import { useState } from "react";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Select } from "./Select";

const OPTIONS = [
  { value: "SIX_MONTHS", label: "6 Months" },
  { value: "PERMANENT", label: "Permanent" },
];

describe("Select", () => {
  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  it("associates the label, renders options, and reports changes", () => {
    function Harness() {
      const [value, setValue] = useState("SIX_MONTHS");
      return (
        <>
          <Select
            id="duration"
            label="Duration"
            options={OPTIONS}
            value={value}
            onChange={(e) => setValue(e.target.value)}
          />
          <p>Selected: {value}</p>
        </>
      );
    }
    render(<Harness />);

    const select = screen.getByLabelText("Duration");
    expect(screen.getByRole("option", { name: "6 Months" })).toBeInTheDocument();
    fireEvent.change(select, { target: { value: "PERMANENT" } });
    expect(screen.getByText("Selected: PERMANENT")).toBeInTheDocument();
    expect(select).not.toHaveAttribute("aria-invalid");
  });

  it("wires hint and error via aria-describedby and marks invalid state", () => {
    render(
      <Select
        id="duration"
        label="Duration"
        options={OPTIONS}
        hint="Cannot be lifted early"
        error="Choose a duration"
      />,
    );

    const select = screen.getByLabelText("Duration");
    expect(select).toHaveAttribute("aria-invalid", "true");
    expect(select).toHaveAccessibleDescription("Cannot be lifted early Choose a duration");
  });

  it("respects disabled", () => {
    render(<Select id="duration" label="Duration" options={OPTIONS} disabled />);
    expect(screen.getByLabelText("Duration")).toBeDisabled();
  });
});
