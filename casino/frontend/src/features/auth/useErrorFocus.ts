import { useEffect, useRef, useState } from "react";

/** After a failed submit: focus the summary (multi-field) or the first invalid input (single). */
export function useErrorFocus() {
  const summaryRef = useRef<HTMLDivElement>(null);
  const [request, setRequest] = useState<{ n: number; fields: string[] }>({ n: 0, fields: [] });
  useEffect(() => {
    if (request.fields.length > 1) summaryRef.current?.focus();
    else if (request.fields.length === 1) document.getElementById(request.fields[0])?.focus();
  }, [request]);
  return {
    summaryRef,
    focusErrors: (fields: string[]) => setRequest((r) => ({ n: r.n + 1, fields })),
  };
}
