import { useRef, useState } from "react";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Modal } from "./Modal";

function Harness({ closeOnEscape = true }: { closeOnEscape?: boolean }) {
  const [open, setOpen] = useState(false);
  const safeRef = useRef<HTMLButtonElement>(null);
  return (
    <>
      <button type="button" onClick={() => setOpen(true)}>
        Open dialog
      </button>
      <Modal
        open={open}
        onClose={() => setOpen(false)}
        title="ConfirmSelfExclusion"
        closeOnEscape={closeOnEscape}
        initialFocusRef={safeRef}
      >
        <button type="button" ref={safeRef}>
          Safe action
        </button>
        <button type="button" onClick={() => setOpen(false)}>
          Cancel
        </button>
      </Modal>
    </>
  );
}

describe("Modal", () => {
  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  it("renders nothing when closed and labelled dialog attributes when open", () => {
    render(<Harness />);
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Open dialog" }));

    const dialog = screen.getByRole("dialog");
    expect(dialog).toHaveAttribute("aria-modal", "true");
    expect(screen.getByRole("heading", { name: "ConfirmSelfExclusion" })).toHaveAttribute(
      "id",
      dialog.getAttribute("aria-labelledby"),
    );
  });

  it("moves focus to the initial focus target and traps Tab at both ends", () => {
    render(<Harness />);
    fireEvent.click(screen.getByRole("button", { name: "Open dialog" }));
    expect(screen.getByRole("button", { name: "Safe action" })).toHaveFocus();

    const cancel = screen.getByRole("button", { name: "Cancel" });
    cancel.focus();
    fireEvent.keyDown(document, { key: "Tab" });
    expect(screen.getByRole("button", { name: "Safe action" })).toHaveFocus();

    fireEvent.keyDown(document, { key: "Tab", shiftKey: true });
    expect(cancel).toHaveFocus();
  });

  it("wraps Tab from body focus (outside the dialog) to the first focusable", () => {
    render(<Harness />);
    fireEvent.click(screen.getByRole("button", { name: "Open dialog" }));
    (document.activeElement as HTMLElement).blur();
    expect(document.body).toHaveFocus();

    const notPrevented = fireEvent.keyDown(document, { key: "Tab" });

    expect(notPrevented).toBe(false);
    expect(screen.getByRole("button", { name: "Safe action" })).toHaveFocus();
  });

  it("wraps Shift+Tab from the dialog container to the last focusable", () => {
    render(<Harness />);
    fireEvent.click(screen.getByRole("button", { name: "Open dialog" }));
    screen.getByRole("dialog").focus();
    expect(screen.getByRole("dialog")).toHaveFocus();

    const notPrevented = fireEvent.keyDown(document, { key: "Tab", shiftKey: true });

    expect(notPrevented).toBe(false);
    expect(screen.getByRole("button", { name: "Cancel" })).toHaveFocus();
  });

  it("closes on Escape by default and restores focus to the opener", () => {
    render(<Harness />);
    const opener = screen.getByRole("button", { name: "Open dialog" });
    opener.focus();
    fireEvent.click(opener);
    expect(screen.getByRole("dialog")).toBeInTheDocument();

    fireEvent.keyDown(screen.getByRole("dialog"), { key: "Escape" });

    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(opener).toHaveFocus();
  });

  it("ignores an initialFocusRef outside the dialog and focuses the first focusable", () => {
    function OutsideRefHarness() {
      const [open, setOpen] = useState(false);
      const outsideRef = useRef<HTMLButtonElement>(null);
      return (
        <>
          <button type="button" ref={outsideRef} onClick={() => setOpen(true)}>
            Open dialog
          </button>
          <Modal
            open={open}
            onClose={() => setOpen(false)}
            title="ConfirmSelfExclusion"
            initialFocusRef={outsideRef}
          >
            <button type="button">Inside action</button>
          </Modal>
        </>
      );
    }
    render(<OutsideRefHarness />);

    fireEvent.click(screen.getByRole("button", { name: "Open dialog" }));

    expect(screen.getByRole("button", { name: "Inside action" })).toHaveFocus();
  });

  it("does not close on Escape when closeOnEscape is false", () => {
    render(<Harness closeOnEscape={false} />);
    fireEvent.click(screen.getByRole("button", { name: "Open dialog" }));

    fireEvent.keyDown(screen.getByRole("dialog"), { key: "Escape" });

    expect(screen.getByRole("dialog")).toBeInTheDocument();
  });
});
