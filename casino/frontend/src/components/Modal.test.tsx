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

  it("keeps focus and suppresses Escape after closeOnEscape toggles false while open (H1)", () => {
    function ToggleHarness({ allowEscape }: { allowEscape: boolean }) {
      const [open, setOpen] = useState(false);
      return (
        <>
          <button type="button" onClick={() => setOpen(true)}>
            Open dialog
          </button>
          <Modal
            open={open}
            onClose={() => setOpen(false)}
            title="ConfirmSelfExclusion"
            closeOnEscape={allowEscape}
          >
            <button type="button">Safe action</button>
            <button type="button" onClick={() => setOpen(false)}>
              Cancel
            </button>
          </Modal>
        </>
      );
    }
    const { rerender } = render(<ToggleHarness allowEscape />);
    fireEvent.click(screen.getByRole("button", { name: "Open dialog" }));
    const cancel = screen.getByRole("button", { name: "Cancel" });
    cancel.focus();
    expect(cancel).toHaveFocus();

    rerender(<ToggleHarness allowEscape={false} />);

    expect(cancel).toHaveFocus();
    fireEvent.keyDown(document, { key: "Escape" });
    expect(screen.getByRole("dialog")).toBeInTheDocument();
    expect(cancel).toHaveFocus();
  });

  it("does not park focus on the opener when closeOnEscape toggles with the preferred target disabled (H1)", () => {
    function DisabledPreferredHarness({
      allowEscape,
      safeDisabled,
    }: {
      allowEscape: boolean;
      safeDisabled: boolean;
    }) {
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
            closeOnEscape={allowEscape}
            initialFocusRef={safeRef}
          >
            <button type="button" ref={safeRef} disabled={safeDisabled}>
              Safe action
            </button>
            <button type="button" onClick={() => setOpen(false)}>
              Cancel
            </button>
          </Modal>
        </>
      );
    }
    const openerName = "Open dialog";
    const { rerender } = render(<DisabledPreferredHarness allowEscape safeDisabled={false} />);
    fireEvent.click(screen.getByRole("button", { name: openerName }));
    expect(screen.getByRole("button", { name: "Safe action" })).toHaveFocus();

    rerender(<DisabledPreferredHarness allowEscape={false} safeDisabled />);

    expect(screen.getByRole("dialog")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: openerName })).not.toHaveFocus();
    fireEvent.keyDown(document, { key: "Tab" });
    expect(screen.getByRole("dialog")).toContainElement(
      screen.getByRole("button", { name: "Cancel" }),
    );
    expect(screen.getByRole("button", { name: "Cancel" })).toHaveFocus();
  });

  it("scroll-locks the body and inerts the background while open, restoring both on close", () => {
    document.body.style.overflow = "auto";
    render(<Harness />);
    fireEvent.click(screen.getByRole("button", { name: "Open dialog" }));

    expect(document.body.style.overflow).toBe("hidden");
    expect(screen.getByRole("button", { name: "Open dialog" })).toHaveAttribute("inert");

    fireEvent.keyDown(document, { key: "Escape" });

    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(document.body.style.overflow).toBe("auto");
    expect(screen.getByRole("button", { name: "Open dialog" })).not.toHaveAttribute("inert");
    document.body.style.overflow = "";
  });

  it("preserves pre-existing inert on background siblings after close", () => {
    function InertHarness() {
      const [open, setOpen] = useState(false);
      return (
        <>
          <div inert data-testid="pre-inerted">
            <span>Already inert</span>
          </div>
          <div data-testid="plain-background">
            <button type="button" onClick={() => setOpen(true)}>
              Open dialog
            </button>
          </div>
          <Modal open={open} onClose={() => setOpen(false)} title="ConfirmSelfExclusion">
            <button type="button">Inside action</button>
          </Modal>
        </>
      );
    }
    render(<InertHarness />);
    fireEvent.click(screen.getByRole("button", { name: "Open dialog" }));

    expect(screen.getByTestId("plain-background")).toHaveAttribute("inert");

    fireEvent.keyDown(document, { key: "Escape" });

    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(screen.getByTestId("pre-inerted")).toHaveAttribute("inert");
    expect(screen.getByTestId("plain-background")).not.toHaveAttribute("inert");
  });

  it("skips hidden and fieldset-disabled elements when trapping", () => {
    function HiddenHarness() {
      const [open, setOpen] = useState(false);
      return (
        <>
          <button type="button" onClick={() => setOpen(true)}>
            Open dialog
          </button>
          <Modal open={open} onClose={() => setOpen(false)} title="ConfirmSelfExclusion">
            <button type="button" style={{ display: "none" }}>
              Display none
            </button>
            <button type="button" style={{ visibility: "hidden" }}>
              Invisible
            </button>
            <input type="hidden" />
            <fieldset disabled>
              <button type="button">Fieldset disabled</button>
            </fieldset>
            <span style={{ display: "none" }}>
              <button type="button">Wrapped hidden</button>
            </span>
            <button type="button">Visible first</button>
            <button type="button" onClick={() => setOpen(false)}>
              Visible last
            </button>
          </Modal>
        </>
      );
    }
    render(<HiddenHarness />);
    fireEvent.click(screen.getByRole("button", { name: "Open dialog" }));
    expect(screen.getByRole("button", { name: "Visible first" })).toHaveFocus();

    screen.getByRole("button", { name: "Visible last" }).focus();
    fireEvent.keyDown(document, { key: "Tab" });
    expect(screen.getByRole("button", { name: "Visible first" })).toHaveFocus();
  });

  it("focuses the dialog container when every control is disabled", () => {
    function AllDisabledHarness() {
      const [open, setOpen] = useState(false);
      return (
        <>
          <button type="button" onClick={() => setOpen(true)}>
            Open dialog
          </button>
          <Modal open={open} onClose={() => setOpen(false)} title="ConfirmSelfExclusion">
            <button type="button" disabled>
              Disabled one
            </button>
            <button type="button" disabled onClick={() => setOpen(false)}>
              Disabled two
            </button>
          </Modal>
        </>
      );
    }
    render(<AllDisabledHarness />);
    fireEvent.click(screen.getByRole("button", { name: "Open dialog" }));
    expect(screen.getByRole("dialog")).toHaveFocus();

    const notPrevented = fireEvent.keyDown(document, { key: "Tab" });
    expect(notPrevented).toBe(false);
    expect(screen.getByRole("dialog")).toHaveFocus();
  });

  it("does not close on Escape when closeOnEscape is false", () => {
    render(<Harness closeOnEscape={false} />);
    fireEvent.click(screen.getByRole("button", { name: "Open dialog" }));

    fireEvent.keyDown(screen.getByRole("dialog"), { key: "Escape" });

    expect(screen.getByRole("dialog")).toBeInTheDocument();
  });
});
