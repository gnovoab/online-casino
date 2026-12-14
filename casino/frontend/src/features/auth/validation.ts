import type { LoginRequest, RegisterPlayerRequest } from "../../api/client";

export type Errors = Record<string, string>;

const between = (v: string, min: number, max: number, msg: string) =>
  v.length < min || v.length > max ? msg : undefined;

export function isAdult(dateOfBirth: string, today: Date = new Date()): boolean {
  const dob = new Date(`${dateOfBirth}T00:00:00Z`);
  if (Number.isNaN(dob.getTime())) return false;
  const cutoff = new Date(
    Date.UTC(today.getUTCFullYear() - 18, today.getUTCMonth(), today.getUTCDate()),
  );
  return dob <= cutoff;
}

function collect(entries: [string, string | undefined][]): Errors {
  return Object.fromEntries(entries.filter((e): e is [string, string] => e[1] !== undefined));
}

export function validateLogin(v: LoginRequest): Errors {
  return collect([
    [
      "identifier",
      between(v.identifier, 3, 254, "Enter your email or username (3–254 characters)."),
    ],
    ["password", between(v.password, 8, 128, "Password must be 8–128 characters.")],
  ]);
}

export function validateRegister(v: RegisterPlayerRequest): Errors {
  let dob: string | undefined;
  if (!v.dateOfBirth) dob = "Enter your date of birth.";
  else if (!isAdult(v.dateOfBirth)) dob = "You must be at least 18 years old to register.";
  return collect([
    ["firstName", between(v.firstName, 1, 64, "First name is required (max 64 characters).")],
    ["lastName", between(v.lastName, 1, 64, "Last name is required (max 64 characters).")],
    ["dateOfBirth", dob],
    ["addressLine1", between(v.addressLine1, 1, 128, "Address is required (max 128 characters).")],
    ["city", between(v.city, 1, 64, "City is required (max 64 characters).")],
    ["postcode", between(v.postcode, 2, 16, "Postcode must be 2–16 characters.")],
    ["country", /^[A-Z]{2}$/.test(v.country) ? undefined : "Use a 2-letter country code, e.g. GB."],
    [
      "email",
      v.email.length <= 254 && /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(v.email)
        ? undefined
        : "Enter a valid email address.",
    ],
    [
      "username",
      /^[a-zA-Z0-9_]{3,32}$/.test(v.username)
        ? undefined
        : "Use 3–32 letters, numbers or underscores.",
    ],
    ["password", between(v.password, 8, 128, "Password must be 8–128 characters.")],
  ]);
}
