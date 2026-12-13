(() => {
  if (location.hostname !== "vkvideo.ru") return null;
  const h1 =
    document.querySelector("h1")?.innerText?.trim() ||
    document.title.replace(/\s*[—–|-]\s*VK\s*Видео.*$/i, "").trim();
  const headerImg =
    document.querySelector('header img, [class*="Avatar"] img, [class*="avatar"] img, main img[width]') ||
    null;
  const avatar =
    headerImg && headerImg.src && headerImg.src.startsWith("https://")
      ? headerImg.currentSrc || headerImg.src
      : "";
  const cards = new Map();
  for (const link of document.querySelectorAll('a[href*="/video"]')) {
    const id = /^\/video(-?\d+_\d+)$/.exec(link.pathname)?.[1];
    if (!id) continue;
    const card = cards.get(id) ?? {
      id,
      platform: "VK Видео",
      url: "",
      title: "",
      channel: h1 || "",
      channel_id: id.split("_")[0] || "",
      channel_url: location.origin + location.pathname,
      channel_avatar: avatar,
      thumbnail: "",
      duration: 0,
    };
    const text = link.innerText.trim();
    const image =
      link.querySelector("img") || link.parentElement?.querySelector("img");
    if (image?.src) card.thumbnail = image.currentSrc || image.src;
    const stamp = text.match(/^(?:\d+:)?\d{1,2}:\d\d$/m);
    if (stamp) {
      card.duration = stamp[0]
        .split(":")
        .reduce((sum, n) => sum * 60 + Number(n), 0);
    } else if (text && !card.title) {
      card.title = text.split("\n")[0];
    }
    cards.set(id, card);
  }
  const videos = [...cards.values()].filter((c) => c.title).slice(0, 60);
  return {
    name: h1 || "",
    avatar,
    url: location.href,
    videos,
  };
})();
