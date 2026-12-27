import { invoke } from "@tauri-apps/api/core";
import { key, type Video } from "./state.svelte";

export const categories = [
  { id: "aniliberty", label: "AniLiberty" },
  { id: "top", label: "Топ рейтинга" },
  { id: "ongoing", label: "В эфире" },
  { id: "released", label: "Завершённые" },
] as const;

type Cached = { at: number; items: Video[] };
const pages = new Map<string, Cached>();
const pending = new Map<string, Promise<Video[]>>();
const ttl = 5 * 60_000;

// Save only public first pages. Never persist search terms or signed streams here.
function read(id: string, page: number): Cached | undefined {
  const cached = pages.get(id);
  if (cached || page !== 1) return cached;
  try {
    const saved: Cached = JSON.parse(localStorage.getItem(id) ?? "null");
    if (Array.isArray(saved?.items) && saved.items.length && saved.items.every(v =>
      v?.platform === "Аниме" && typeof v.id === "string" && typeof v.title === "string"
      && typeof v.channel === "string")) {
      pages.set(id, saved);
      return saved;
    }
  } catch { /* Storage may be disabled. */ }
}

export function catalog(sort: string, page = 1, refresh = false, preview?: (items: Video[]) => void) {
  const id = "linky:anime:v1:" + sort + ":" + page;
  const cached = read(id, page);
  if (cached && !refresh && Date.now() - cached.at < ttl)
    return Promise.resolve(cached.items);
  if (cached && page === 1) preview?.(cached.items);
  const running = pending.get(id);
  if (running) return running;
  const task = invoke<Video[]>("anime_catalog", {sort, page, count:24})
    .then(batch => {
      const items = [...new Map(batch.map(v => [key(v),v])).values()];
      if (items.length) {
        const entry = {at:Date.now(),items};
        if (pages.size >= 24) pages.delete(pages.keys().next().value!);
        pages.set(id, entry);
        if (page === 1) {
          try { localStorage.setItem(id, JSON.stringify(entry)); } catch { /* RAM cache still works. */ }
        }
      }
      return items;
    })
    .finally(() => pending.delete(id));
  pending.set(id, task);
  return task;
}

export function clearCatalog() {
  pages.clear();
  for (const {id} of categories) {
    try { localStorage.removeItem("linky:anime:v1:" + id + ":1"); } catch { /* optional */ }
  }
}
