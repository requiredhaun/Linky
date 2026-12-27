import { db, type Video } from "./state.svelte";
export const limitBytes = () =>
  (db.prefs.cacheSize || 4096 * 1024) * 1024 * 1024;
export function preview(node: HTMLImageElement, _video: Video) {
  const hide = () => { node.style.visibility = "hidden"; };
  const show = () => { node.style.visibility = ""; };
  node.addEventListener("error", hide);
  node.addEventListener("load", show);
  return { update: (_next: Video) => show(), destroy() {
    node.removeEventListener("error", hide);
    node.removeEventListener("load", show);
  }};
}
