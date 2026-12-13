import { invoke } from "@tauri-apps/api/core";
import { db, type Video } from "./state.svelte";
export const limitBytes = () =>
  (db.prefs.cacheSize || 4096 * 1024) * 1024 * 1024;
const inFlight = new Map<string, Promise<string | null>>();
function frame(id: string) {
  const running = inFlight.get(id);
  if (running) return running;
  const task = invoke<string | null>("thumbnail", { id, limit: limitBytes() })
    .catch(() => null)
    .finally(() => inFlight.delete(id));
  inFlight.set(id, task);
  return task;
}
export function preview(node: HTMLImageElement, video: Video) {
  let token = 0;
  const observer = new IntersectionObserver(
    (entries) => {
      if (!entries.some((e) => e.isIntersecting)) return;
      observer.disconnect();
      if (video.platform !== "Rutube" || node.naturalWidth) return;
      const current = ++token;
      frame(video.id).then((src) => {
        if (src && token === current && !node.naturalWidth) node.src = src;
      });
    },
    { rootMargin: "100px" },
  );
  observer.observe(node);
  function stop() {
    token++;
    observer.disconnect();
  }
  return {
    destroy: stop,
    update(v: Video) {
      if (v.id === video.id) return;
      stop();
      video = v;
      observer.observe(node);
    },
  };
}
