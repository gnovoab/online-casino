import { useEffect, useId, useRef, type ReactNode, type RefObject } from "react";

type Props = {
  open: boolean;
  onClose: () => void;
  title: string;
  closeOnEscape?: boolean;
  initialFocusRef?: RefObject<HTMLElement | null>;
  children: ReactNode;
};

const FOCUSABLE =
  'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

/**
 * Visible + enabled check shared by initial-focus selection and the trap:
 * skips hidden inputs, visibility:hidden (inherited, so the element's own
 * computed style already reflects it), fieldset[disabled] descendants, and
 * any element with display:none on itself or an ancestor up to the dialog.
 */
function isVisibleFocusable(el: HTMLElement, container: HTMLElement): boolean {
  if (el instanceof HTMLInputElement && el.type === "hidden") return false;
  if (getComputedStyle(el).visibility === "hidden") return false;
  for (let node: HTMLElement | null = el; node && node !== container; node = node.parentElement) {
    if (getComputedStyle(node).display === "none") return false;
  }
  return !el.closest("fieldset[disabled]");
}

function focusableElements(container: HTMLElement): HTMLElement[] {
  return [...container.querySelectorAll<HTMLElement>(FOCUSABLE)].filter((el) =>
    isVisibleFocusable(el, container),
  );
}

/**
 * Accessible dialog (ui-spec §7/§8): focus trap, Escape handling, focus restore.
 * Single-modal assumption: no stacking support — render at most one open Modal
 * per page without a stack manager (scroll-lock/inert bookkeeping is per-instance).
 */
export function Modal({
  open,
  onClose,
  title,
  closeOnEscape = true,
  initialFocusRef,
  children,
}: Props) {
  const dialogRef = useRef<HTMLDivElement>(null);
  const titleId = useId();
  const onCloseRef = useRef(onClose);
  const closeOnEscapeRef = useRef(closeOnEscape);
  const initialFocusRefRef = useRef(initialFocusRef);
  useEffect(() => {
    onCloseRef.current = onClose;
    closeOnEscapeRef.current = closeOnEscape;
    initialFocusRefRef.current = initialFocusRef;
  });

  useEffect(() => {
    if (!open) return;
    const dialog = dialogRef.current;
    if (!dialog) return;
    const dialogEl: HTMLDivElement = dialog;
    const previouslyFocused = document.activeElement as HTMLElement | null;
    const focusable = focusableElements(dialogEl);
    const preferred = initialFocusRefRef.current?.current;
    const initial =
      (preferred && dialogEl.contains(preferred) && focusable.includes(preferred)
        ? preferred
        : null) ??
      focusable[0] ??
      dialogEl;
    initial.focus();

    // Scroll-lock + inert background (siblings of every ancestor up to body),
    // both removed before focus is restored in cleanup below.
    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    const inerted: HTMLElement[] = [];
    for (
      let node: HTMLElement | null = dialogEl.parentElement;
      node && node.parentElement;
      node = node.parentElement
    ) {
      for (const sibling of node.parentElement.children) {
        // Track only elements this modal inerted, so cleanup preserves any
        // pre-existing inert (mirrors the overflow save/restore discipline).
        if (sibling !== node && sibling instanceof HTMLElement && !sibling.hasAttribute("inert")) {
          sibling.setAttribute("inert", "");
          inerted.push(sibling);
        }
      }
      if (node.parentElement === document.body) break;
    }

    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") {
        if (closeOnEscapeRef.current) onCloseRef.current();
        return;
      }
      if (event.key !== "Tab") return;
      const focusable = focusableElements(dialogEl);
      if (focusable.length === 0) {
        event.preventDefault();
        dialogEl.focus();
        return;
      }
      const first = focusable[0];
      const last = focusable[focusable.length - 1];
      // Focus outside the focusable list (dialog container, body after an
      // overlay click) counts as the boundary in both directions.
      const index = focusable.indexOf(document.activeElement as HTMLElement);
      if (event.shiftKey && index <= 0) {
        event.preventDefault();
        last.focus();
      } else if (!event.shiftKey && (index === -1 || index === focusable.length - 1)) {
        event.preventDefault();
        first.focus();
      }
    }
    document.addEventListener("keydown", handleKeyDown);
    return () => {
      document.removeEventListener("keydown", handleKeyDown);
      inerted.forEach((el) => el.removeAttribute("inert"));
      document.body.style.overflow = previousOverflow;
      if (previouslyFocused && document.contains(previouslyFocused)) {
        previouslyFocused.focus();
      }
    };
  }, [open]);

  if (!open) return null;

  return (
    <div className="modal-overlay">
      <div
        ref={dialogRef}
        className="modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        tabIndex={-1}
      >
        <h2 id={titleId}>{title}</h2>
        {children}
      </div>
    </div>
  );
}
