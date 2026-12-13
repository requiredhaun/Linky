import { db, key, lookup, type Video } from "./state.svelte";

function shuffled<T>(items: T[]) {
  const copy = [...items];
  for (let i = copy.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    [copy[i], copy[j]] = [copy[j], copy[i]];
  }
  return copy;
}
function unique(items: Video[]) {
  const seen = new Set<string>();
  return items.filter((v) => {
    const title = v.title.toLocaleLowerCase().replace(/[^\p{L}\p{N}]+/gu, "");
    if (seen.has(key(v)) || (title.length > 14 && seen.has(title)))
      return false;
    seen.add(key(v));
    if (title.length > 14) seen.add(title);
    return true;
  });
}
const ideas = [
  "путешествия Япония",
  "история анимации",
  "как устроен океан",
  "инженерные чудеса",
  "живая планета",
  "наука эксперименты",
  "астрономия",
  "архитектура мира",
  "дизайн автомобилей",
  "фотография природы",
];
export function familiar() {
  const videos = [
    ...db.likes,
    ...db.history.map((e) => e.video),
    ...db.lists.flatMap((l) => l.items),
  ];
  return unique(videos.filter((v) => db.prefs.enabled.includes(v.platform)));
}
export async function makeMix(fresh: boolean, feed: Video[]) {
  const known = familiar();
  if (!fresh && known.length) return shuffled(known).slice(0, 12);
  const skip = new Set(known.map(key));
  const titles = new Set(known.map((v) => v.title.trim().toLowerCase()));
  const unseen = (v: Video) =>
    !skip.has(key(v)) &&
    !titles.has(v.title.trim().toLowerCase()) &&
    db.prefs.enabled.includes(v.platform);
  const local = feed.filter(unseen);
  const source = db.prefs.enabled.includes("Rutube")
    ? "Rutube"
    : db.prefs.enabled[0];
  if (!source) return [];
  const queries = shuffled(ideas).slice(0, source === "Rutube" ? 2 : 1);
  const requests = queries.map((q) => lookup(source, q, 12).catch(() => []));
  const fetched = await Promise.all(
    requests.map(async (request) => {
      if (local.length < 4) return request;
      return Promise.race([
        request,
        new Promise<Video[]>((resolve) => setTimeout(() => resolve([]), 1900)),
      ]);
    }),
  );
  const selections = fetched.flat().filter(unseen);
  return unique([...shuffled(selections), ...shuffled(local)]).slice(0, 12);
}
