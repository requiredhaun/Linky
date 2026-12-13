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
  const domain = url.hostname.toLowerCase().replace(/^(www|m|music)\./, "");
  const parts = url.pathname.split("/").filter(Boolean);
  const params = url.searchParams;
  let platform: string, id: string | undefined;
  if (["youtube.com", "youtu.be", "youtube-nocookie.com"].includes(domain)) {
    platform = "YouTube";
    id =
      domain === "youtu.be"
        ? parts[0]
        : parts[0] === "watch"
          ? (params.get("v") ?? undefined)
          : ["shorts", "embed", "live", "v"].includes(parts[0])
            ? parts[1]
            : undefined;
    if (!id || !/^[-\w]{11}$/.test(id)) return null;
  } else if (domain === "rutube.ru") {
    platform = "Rutube";
    id = url.pathname
      .match(/^\/(?:video|shorts|play\/embed)\/([a-f0-9]{32})(?:\/|$)/i)?.[1]
      .toLowerCase();
    if (!id) return null;
  } else if (["vk.com", "vk.ru", "vkvideo.ru"].includes(domain)) {
    platform = "VK Видео";
    id =
      parts[0] === "video_ext.php"
        ? params.get("oid") + "_" + params.get("id")
        : (params.get("z") ?? parts[0] ?? "").match(
            /^(?:video|clip)(-?\d+_\d+)(?:$|[/?])/i,
          )?.[1];
    if (!id || !/^-?\d+_\d+$/.test(id)) return null;
  } else if (["aniliberty.top", "anilibria.top"].includes(domain)) {
    platform = "Аниме";
    const rid = url.pathname.match(/\/release\/(\d+)/i)?.[1];
    if (!rid) return null;
    id = rid + "_0";
  } else return null;
  const stamp =
    params.get("t") ??
    params.get("start") ??
    params.get("time") ??
    new URLSearchParams(url.hash.slice(1)).get("t");
  const match = stamp?.match(/^(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s?)?$/i);
  const start = match
    ? Number(match[1] || 0) * 3600 +
      Number(match[2] || 0) * 60 +
      Number(match[3] || 0)
    : undefined;
  const thumbnail =
    platform === "YouTube"
      ? "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg"
      : "";
  return {
    video: {
      platform,
      id,
      title: "Видео · " + platform,
      channel: "",
      url: url.href,
      thumbnail,
      duration: 0,
    },
    start: start !== undefined && start <= 604800 ? start : undefined,
  };
}
