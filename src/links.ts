import type { Video } from "./state.svelte";

export function videoLink(
  input: string,
): { video: Video; start?: number } | null {
  let raw = input.trim();
  if (!/^https?:\/\//i.test(raw)) raw = "https://" + raw;
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    return null;
  }
  if (url.username || url.password || url.port) return null;
  const domain = url.hostname.replace(/^www\./, "");
  const al = ["aniliberty.top", "anilibria.top"].includes(domain)
    && url.pathname.match(/^\/(?:anime\/releases\/)?release\/(\d+)\/?$/i);
  const ya = ["site.yummyani.me","yummyani.me"].includes(domain)
    && url.pathname.match(/^\/catalog\/item\/(\d+)\/?$/i);
  const rid = al ? al[1] : ya ? "y" + ya[1] : "";
  if (!rid) return null;
  return {video:{platform:"Аниме", id: rid + "_0", channel_id:rid, title:"Список серий",
    channel:"", url:url.href, thumbnail:"",duration:0}};
}
