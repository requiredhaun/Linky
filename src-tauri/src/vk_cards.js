(() => {
  if (location.hostname !== "vkvideo.ru")
    return [];
  const cards = new Map();
  for (const link of document.querySelectorAll('a[href*="/video"]')) {
    const id = /^\/video(-?\d+_\d+)$/.exec(link.pathname)?.[1];
    if (!id) continue;
    const owner = id.split("_")[0] || "";
    const card = cards.get(id) ?? {
      id,
      platform: "",
      url: "",
      title: "",
      channel: "",
      channel_id: owner,
      channel_url: "",
      channel_avatar: "",
      thumbnail: "",
      duration: 0,
    };
    const text = link.innerText.trim();
    const image =
      link.querySelector("img") || link.parentElement?.querySelector("img");
    if (image?.src) card.thumbnail = image.currentSrc || image.src;
    const stamp = text.match(/^(?:\d+:)?\d{1,2}:\d\d$/m);
    if (stamp)
      card.duration = stamp[0]
        .split(":")
        .reduce((sum, n) => sum * 60 + Number(n), 0);
    else if (text) {
      card.title = text.split("\n")[0];
      const channel =
        link.parentElement?.parentElement?.querySelector('a[href^="/@"]');
      if (channel) {
        card.channel = channel.innerText.trim();
        const href = channel.getAttribute("href");
        if (href) card.channel_url = "https://vkvideo.ru" + href;
      }
    }
    cards.set(id, card);
  }
  return [...cards.values()]
    .filter((c) => c.title && !c.title.includes("18+"))
    .slice(0, 150);
})();
