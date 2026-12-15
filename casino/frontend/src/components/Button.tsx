import type { ButtonHTMLAttributes, Ref } from "react";

type Props = ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: "primary" | "secondary" | "danger" | "ghost";
  loading?: boolean;
  ref?: Ref<HTMLButtonElement>;
};

export function Button({ variant = "primary", loading, disabled, ref, ...rest }: Props) {
  return (
    <button
      ref={ref}
      className={`btn btn-${variant}`}
      disabled={disabled || loading}
      aria-busy={loading || undefined}
      {...rest}
    />
  );
}
