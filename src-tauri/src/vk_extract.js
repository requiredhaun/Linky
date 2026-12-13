(() => {
  try {
    const out = {
      title: "",
      channel: "",
      thumbnail: "",
      description: "",
      duration: 0,
      hls: "",
      streams: [],
      subtitle: "",
    };
    const p =
      window.playerParams?.params?.[0] ||
      window.videoPlayerParams?.params?.[0] ||
      null;
    if (p) {
      out.title = p.md_title || p.title || "";
      out.channel = p.md_author || p.authorName || "";
      out.thumbnail = p.jpg || p.thumb || "";
      out.duration = Number(p.duration || 0);
      if (typeof p.hls === "string" && p.hls.startsWith("http")) out.hls = p.hls;
      else if (typeof p.hls_ondemand === "string" && p.hls_ondemand.startsWith("http"))
        out.hls = p.hls_ondemand;
      for (const h of [2160, 1440, 1080, 720, 480, 360, 240]) {
        const u = p["url" + h] || p["mp4_" + h];
        if (typeof u === "string" && u.startsWith("http")) {
          out.streams.push({ height: h, url: u });
        }
      }
      if (Array.isArray(p.subs) && p.subs.length) {
        const ru =
          p.subs.find((s) => String(s.lang || "").startsWith("ru")) || p.subs[0];
        if (ru?.url && String(ru.url).startsWith("http")) out.subtitle = ru.url;
      }
    }
    if (!out.hls && !out.streams.length) {
      const html = document.documentElement?.innerHTML || "";
      const hlsMatch = html.match(/"hls(?:_ondemand)?"\s*:\s*"(https?:[^"]+)"/);
      if (hlsMatch) out.hls = hlsMatch[1].replace(/\\\//g, "/");
      for (const h of [2160, 1440, 1080, 720, 480, 360, 240]) {
        const m = html.match(
          new RegExp(`"(?:url|mp4_)${h}"\\s*:\\s*"(https?:[^"]+)"`),
        );
        if (m) out.streams.push({ height: h, url: m[1].replace(/\\\//g, "/") });
      }
      if (!out.title) {
        const tm = html.match(/"md_title"\s*:\s*"([^"]+)"/);
        if (tm) {
          try {
            out.title = JSON.parse(`"${tm[1]}"`);
          } catch {}
        }
      }
      if (!out.channel) {
        const am = html.match(/"md_author"\s*:\s*"([^"]+)"/);
        if (am) {
          try {
            out.channel = JSON.parse(`"${am[1]}"`);
          } catch {}
        }
      }
    }
    if (!out.hls && !out.streams.length) {
      const res = performance.getEntriesByType?.("resource") || [];
      for (const r of res) {
        const name = String(r.name || "");
        if (name.includes(".m3u8") && name.startsWith("http")) {
          out.hls = name;
          break;
        }
      }
    }
    if (!out.title && document.title && document.title !== "VK") {
      out.title = document.title;
    }
    return out.hls || out.streams.length ? out : null;
  } catch {
    return null;
  }
})();
