// Only normalize transcripts. Typed questions go to the verifier unchanged.
const ones = "one two three four five six seven eight nine".split(" ");
const teens =
  "ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(
    " ",
  );
const tens = ["twenty", "thirty", "forty", "fifty"];
const unit = ones.join("|");
const hour = `(?:[01]?\\d|2[0-3]|${unit}|ten|eleven|twelve)`;
const minutes = `(?:${teens.join("|")}|(?:${tens.join("|")})(?:[ -](?:${unit}))?)`;

function number(value: string): number {
  if (/^\d+$/.test(value)) return Number(value);
  const [first, last] = value.toLowerCase().split(/[ -]/);
  if (ones.includes(first)) return ones.indexOf(first) + 1;
  if (teens.includes(first)) return teens.indexOf(first) + 10;
  if (first === "oh" || first === "zero") return number(last);
  return (tens.indexOf(first) + 2) * 10 + (last ? number(last) : 0);
}

export function spokenQuestion(text: string): string {
  return text
    .trim()
    .replace(/\b([ap])\.\s*m\.?/gi, "$1m")
    .replace(
      new RegExp(
        `\\b(${hour})[ -](${minutes}|[0-5]\\d|(?:oh|zero) (?:${unit}|[0-9]))\\b(?![ -]min)`,
        "gi",
      ),
      (_, h, m) => `${number(h)}:${String(number(m)).padStart(2, "0")}`,
    )
    .replace(
      /\b(by|at|the|for) ([01]?\d|2[0-3])([0-5]\d)\b(?![ -]min)/gi,
      "$1 $2:$3",
    )
    .replace(
      new RegExp(`\\b(${hour})[ -](?:o['’ ]?clock)\\b`, "gi"),
      (_, h) => `${number(h)}:00`,
    )
    .replace(
      new RegExp(
        `\\b(by|at|for|the) (${hour})\\b(?=\\s*(?:[ap]m\\b|[?.!]*$))`,
        "gi",
      ),
      (_, word, h) => `${word} ${number(h)}:00`,
    )
    .replace(
      new RegExp(`\\b(${minutes}|${unit}|\\d+)[ -](minutes?|mins?)\\b`, "gi"),
      (_, n, label) => `${number(n)} ${label}`,
    );
}
