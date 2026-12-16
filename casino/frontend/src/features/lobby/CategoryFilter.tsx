import { Button } from "../../components/Button";
import type { LobbyCategoryFilter } from "./useLobbyGames";

const OPTIONS: { value: LobbyCategoryFilter; label: string }[] = [
  { value: "ALL", label: "All" },
  { value: "CASINO_GAME", label: "Casino Games" },
  { value: "VIRTUAL_SPORT", label: "Virtual Sports" },
];

export function CategoryFilter({
  value,
  onChange,
}: {
  value: LobbyCategoryFilter;
  onChange: (next: LobbyCategoryFilter) => void;
}) {
  return (
    <div className="lobby-filter" role="group" aria-label="Filter games by category">
      {OPTIONS.map((option) => (
        <Button
          key={option.value}
          type="button"
          variant={value === option.value ? "primary" : "secondary"}
          aria-pressed={value === option.value}
          onClick={() => onChange(option.value)}
        >
          {option.label}
        </Button>
      ))}
    </div>
  );
}
