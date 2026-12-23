const FORMATTER = new Intl.NumberFormat("en-GB", {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});

export const formatPlay = (amount: number) => `${FORMATTER.format(amount)} PLAY`;
