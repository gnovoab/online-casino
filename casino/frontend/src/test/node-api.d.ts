/**
 * Minimal Node typings for source-reading tests. The repo intentionally has no
 * @types/node dependency; this declares only the functions those tests use.
 */
declare module "node:fs" {
  export function readFileSync(path: string, encoding: "utf8"): string;
}

declare module "node:path" {
  export function join(...paths: string[]): string;
}

declare const process: { cwd(): string };
