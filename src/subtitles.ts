export type Cue = {
  start: number;
  end: number;
  text: string;
};

function parseTimestamp(raw: string): number {
  const clean = raw.trim().replace(",", ".");
  const parts = clean.split(":").map(Number);
  if (parts.some((n) => !Number.isFinite(n))) return NaN;
  if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
  if (parts.length === 2) return parts[0] * 60 + parts[1];
  return NaN;
}

function cleanCueText(raw: string): string {
  return raw
    .replace(/<[^>]+>/g, "")
    .replace(/&nbsp;/gi, " ")
    .replace(/&amp;/gi, "&")
    .replace(/&lt;/gi, "<")
    .replace(/&gt;/gi, ">")
    .replace(/&quot;/gi, '"')
    .replace(/&#39;/gi, "'")
    .replace(/\s+\n/g, "\n")
    .replace(/\n{2,}/g, "\n")
    .trim();
}

export function parseSubtitles(raw: string): Cue[] {
  const text = raw.replace(/^\uFEFF/, "").replace(/\r\n?/g, "\n");
  const blocks = text.split(/\n{2,}/);
  const cues: Cue[] = [];
  for (const block of blocks) {
    const lines = block
      .split("\n")
      .map((l) => l.trim())
      .filter(Boolean);
    if (!lines.length) continue;
    const timingIdx = lines.findIndex((l) => l.includes("-->"));
    if (timingIdx < 0) continue;
    const [left, rightFull] = lines[timingIdx].split("-->");
    if (!left || !rightFull) continue;
    const right = rightFull.trim().split(/\s+/)[0];
    const start = parseTimestamp(left);
    const end = parseTimestamp(right);
    if (!Number.isFinite(start) || !Number.isFinite(end) || end <= start)
      continue;
    const body = cleanCueText(lines.slice(timingIdx + 1).join("\n"));
    if (!body) continue;
    cues.push({ start, end, text: body });
  }
  cues.sort((a, b) => a.start - b.start);
  return cues;
}

export async function fetchSubtitles(url: string): Promise<Cue[]> {
  try {
    const res = await fetch(url);
    if (!res.ok) return [];
    const text = await res.text();
    return parseSubtitles(text);
  } catch {
    return [];
  }
}

export function cueAt(cues: Cue[], time: number): string {
  if (!cues.length || !Number.isFinite(time)) return "";
  const active: string[] = [];
  for (let i = 0; i < cues.length; i++) {
    const c = cues[i];
    if (c.start > time) break;
    if (time >= c.start && time <= c.end) {
      if (!active.includes(c.text)) active.push(c.text);
    }
  }
  return active.join("\n").trim();
}
