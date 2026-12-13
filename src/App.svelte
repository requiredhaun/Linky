<script lang="ts">
  import { listen } from "@tauri-apps/api/event";
  import { invoke } from "@tauri-apps/api/core";
  import { videoLink } from "./links";
  import {
    channelName,
    type PanelState,
    type Control,
    type MiniStream,
  } from "./mini";
  import type { Cue } from "./subtitles";
  import { onMount, tick, untrack } from "svelte";
  import { getCurrentWindow } from "@tauri-apps/api/window";
  import {
    House,
    Search,
    LibraryBig,
    History,
    Settings,
    Heart,
    ArrowRight,
    Plus,
    ChevronLeft,
    ChevronRight,
    Minus,
    Square,
    X,
    Pin,
    ListVideo,
    Pencil,
    Trash2,
    RefreshCw,
    Copy,
    Sparkles,
    Play,
    KeyRound,
    Tv,
  } from "@lucide/svelte";
  import { flip } from "svelte/animate";
  import { fade } from "svelte/transition";
  import {
    db,
    ui,
    init,
    persist,
    notify,
    dismissToast,
    pauseToast,
    resumeToast,
    connectedAccountsCount,
    like,
    newTab,
    key,
    sources,
    lookup,
    update,
    channelFromVideo,
    channelKey,
    channelFeed,
    type Video,
    type Page,
    type List,
    type ChannelRef,
  } from "./state.svelte";
  import { makeMix, familiar } from "./mixes";
  import Wave from "./Wave.svelte";
  import Card from "./Card.svelte";
  import { preview } from "./preview";
  import { combo } from "./keys";
  import logo from "../Linky.png";

  const win = getCurrentWindow();
  const nav = [
    { kind: "Главная", icon: House },
    { kind: "Поиск", icon: Search },
    { kind: "Аниме", icon: Tv },
    { kind: "Библиотека", icon: LibraryBig },
    { kind: "История", icon: History },
    { kind: "Понравившиеся", icon: Heart },
  ] as const;

  const pref = $derived(db.prefs);
  const current = $derived(
    db.tabs.find((t) => t.id === db.active) ?? db.tabs[0],
  );
  const page = $derived(current.pages[current.index]);
  const kind = $derived(page.kind);
  const list = $derived(db.lists.find((l) => l.id === page.list));
  const history = $derived(db.history.map((e) => e.video));
  const unfinished = $derived(
    db.history
      .filter((e) => e.position > 3 && e.position < e.video.duration - 5)
      .map((e) => e.video),
  );
  const accountsCount = $derived(connectedAccountsCount());

  const ambientTheme = $derived.by(() => {
    switch (kind) {
      case "Главная":
        return "home";
      case "Поиск":
        return "search";
      case "Библиотека":
      case "Плейлист":
      case "Канал":
      case "Аниме":
        return "library";
      case "История":
        return "history";
      case "Понравившиеся":
        return "likes";
      case "Настройки":
        return "settings";
      default:
        return "video";
    }
  });

  const activeNavIndex = $derived(nav.findIndex((item) => item.kind === kind));

  // Reactive reduced-motion combining OS preference and Linky setting
  const motionMedia = matchMedia("(prefers-reduced-motion: reduce)");
  let osReduced = $state(motionMedia.matches);
  const reducedMotion = $derived(
    pref.motion === "Всегда" || (pref.motion === "Системное" && osReduced),
  );

  $effect(() => {
    document.documentElement.classList.toggle("reduced-motion", reducedMotion);
  });

  const titles = (p: Page) =>
    p.video?.title ||
    p.channel?.name ||
    p.query ||
    db.lists.find((l) => l.id === p.list)?.title ||
    p.kind;

  let main: HTMLElement, field: HTMLInputElement, dialog: HTMLDialogElement;
  let lastOpener: HTMLElement | null = null;
  let player = $state<{
    shortcut: (n: number) => void;
    getMiniSnapshot?: () => {
      stream?: MiniStream;
      time: number;
      duration: number;
      paused: boolean;
      volume: number;
      rate: number;
      cues: Cue[];
    };
    applyMiniSync?: (
      time: number,
      paused: boolean,
      restorePlay?: boolean,
    ) => void;
    kickAutoSubs?: () => void;
  }>();
  let miniSnap = $state<{
    stream?: MiniStream;
    time: number;
    duration: number;
    paused: boolean;
    volume: number;
    rate: number;
    cues: Cue[];
  } | null>(null);
  let lastMiniSync = { time: 0, paused: true, valid: false };
  let miniDismissed = false;

  let input = $state(""),
    suggest = $state(false),
    suggestIndex = $state(-1),
    popup = $state(""),
    name = $state(""),
    selected = $state<Video>();

  let drag = $state(""),
    draggingTab = $state(""),
    pinMenu = $state(""),
    pinPos = $state({ x: 60, y: 40 }),
    max = $state(false);

  // Sliding tab indicator
  let tabStrip: HTMLDivElement;
  let tabElements: Record<string, HTMLDivElement | undefined> = {};
  let tabLine = $state({ x: 0, w: 0, visible: false });

  function updateTabLine() {
    const el = tabElements[db.active];
    if (!el || !tabStrip) {
      tabLine = { x: 0, w: 0, visible: false };
      return;
    }
    tabLine = { x: el.offsetLeft, w: el.offsetWidth, visible: true };
  }

  $effect(() => {
    void db.active;
    void db.tabs.length;
    void db.tabs.map((t) => t.id + t.pinned).join(",");
    tick().then(() => requestAnimationFrame(updateTabLine));
  });

  // Smart sidebar tooltip (400ms initial delay, 0ms when moving across neighbors)
  let tipText = $state("");
  let tipY = $state(0);
  let tipTimer: number | undefined;
  let tipWarmUntil = 0;

  function showTip(text: string, e: PointerEvent | FocusEvent) {
    const target = e.currentTarget as HTMLElement;
    const rect = target.getBoundingClientRect();
    const y = rect.top + rect.height / 2;
    clearTimeout(tipTimer);
    const delay = Date.now() < tipWarmUntil ? 0 : 400;
    if (delay === 0) {
      tipText = text;
      tipY = y;
    } else {
      tipTimer = window.setTimeout(() => {
        tipText = text;
        tipY = y;
      }, delay);
    }
  }

  function hideTip() {
    clearTimeout(tipTimer);
    if (tipText) tipWarmUntil = Date.now() + 360;
    tipText = "";
  }

  let feed = $state<Video[]>([]),
    loadingFeed = $state(false),
    topic = $state("Для вас");
  const topics = ["Для вас", "Путешествия", "Наука", "Технологии", "Природа"];

  let pending = $state<string[]>([]),
    loadingMoreSearch = $state<string[]>([]),
    results = $state<Record<string, Video[]>>({}),
    errors = $state<Record<string, string>>({}),
    searchPages = $state<Record<string, number>>({}),
    exhausted = $state<Record<string, boolean>>({});
  let searchSentinel = $state<HTMLDivElement | null>(null);
  let generation = 0;

  const filter = $derived(
    page.filter && pref.enabled.includes(page.filter) ? page.filter : "Все",
  );
  const visibleErrors = $derived(
    Object.entries(errors).filter(([s]) => filter === "Все" || filter === s),
  );
  const visiblePending = $derived(
    pending.filter((s) => filter === "Все" || filter === s),
  );
  const visibleLoadingMore = $derived(
    loadingMoreSearch.filter((s) => filter === "Все" || filter === s),
  );
  const canLoadMore = $derived.by(() => {
    if (kind !== "Поиск" || !page.query || /^https?:\/\//i.test(page.query))
      return false;
    const active = filter === "Все" ? pref.enabled : [filter];
    return active.some((s) => !exhausted[s] && (results[s]?.length ?? 0) > 0);
  });

  const filteredQueries = $derived(
    db.queries
      .filter((q) => q.toLowerCase().includes(input.toLowerCase()))
      .slice(0, 6),
  );

  const videos = $derived.by(() => {
    if (filter !== "Все") return results[filter] ?? [];
    const multi = pref.enabled.map((s) => results[s] ?? []);
    if (pref.mix === "Сначала выбранная")
      return [
        ...(results[pref.first] ?? []),
        ...pref.enabled
          .filter((s) => s !== pref.first)
          .flatMap((s) => results[s] ?? []),
      ];
    if (pref.mix === "По релевантности")
      return multi.flat().sort((a, b) => score(b) - score(a));
    const maxLen = Math.max(0, ...multi.map((arr) => arr.length));
    return Array.from({ length: maxLen }, (_, i) =>
      multi.flatMap((arr) => (arr[i] ? [arr[i]] : [])),
    ).flat();
  });

  function score(v: Video) {
    return (page.query || "")
      .toLowerCase()
      .split(/\s+/)
      .filter((w) => v.title.toLowerCase().includes(w)).length;
  }

  let building = $state(false);
  let mixJob = 0;
  async function createMix(fresh: boolean) {
    const job = ++mixJob;
    building = true;
    try {
      const items = await makeMix(fresh, feed);
      if (job !== mixJob || !dialog.open) return;
      if (!items.length) {
        dialog.close();
        notify("Нет доступных роликов. Попробуйте ещё раз.");
        return;
      }
      const title = fresh ? "Что-то новое" : "Знакомое";
      const id = crypto.randomUUID();
      const number =
        db.lists.filter((l) => l.title.startsWith(title)).length + 1;
      db.lists.unshift({
        id,
        title: title + (number > 1 ? " · " + number : ""),
        items,
      });
      dialog.close();
      go({ kind: "Плейлист", list: id });
    } finally {
      if (job === mixJob) building = false;
    }
  }

  let feedRun = 0;
  async function discover(t: string, refresh = false) {
    const run = ++feedRun;
    topic = t;
    const source = pref.enabled.includes("Rutube") ? "Rutube" : pref.enabled[0];
    const slot = "linky:feed:" + [source, t, pref.lang, pref.region].join(":");
    let saved: Video[] = [];
    try {
      const entry = JSON.parse(localStorage.getItem(slot) ?? "null");
      if (entry && Date.now() - entry.time < 86400000) saved = entry.items;
    } catch {}
    feed = saved;
    loadingFeed = true;
    const queries =
      t === "Для вас"
        ? [
            "путешествия Исландия 4к",
            "космос документальный фильм",
            "автомобили тест драйв",
            "дикая природа океан",
          ]
        : [t];
    if (source !== "Rutube") queries.splice(1);
    const rows: Video[][] = queries.map(() => []);
    function merged() {
      const unique = new Map<string, Video>();
      for (let i = 0; i < 12; i++)
        for (const row of rows) if (row[i]) unique.set(key(row[i]), row[i]);
      return [...unique.values()].slice(0, 12);
    }
    await Promise.all(
      queries.map(async (q, i) => {
        rows[i] = await lookup(source, q, 12, refresh).catch(() => []);
        if (run === feedRun && !saved.length && rows[i].length) feed = merged();
      }),
    );
    if (run !== feedRun) return;
    const items = merged();
    if (items.length) {
      feed = items;
      try {
        localStorage.setItem(slot, JSON.stringify({ time: Date.now(), items }));
      } catch {}
    }
    loadingFeed = false;
  }

  function runSearch(query: string, retry?: string) {
    const interactive =
      retry === "VK Видео" && errors[retry]?.includes("проверк");
    const n = retry ? generation : ++generation;
    if (!retry) {
      results = {};
      errors = {};
      searchPages = {};
      exhausted = {};
      loadingMoreSearch = [];
      pending = [...pref.enabled];
    } else {
      delete errors[retry];
      delete exhausted[retry];
      pending.push(retry);
    }
    for (const s of retry ? [retry] : pref.enabled) {
      searchPages[s] = 1;
      lookup(s, query, pref.limit, !!retry, interactive, 1)
        .then((v) => {
          if (n !== generation) return;
          results[s] = v;
          if (!v.length) exhausted[s] = true;
        })
        .catch((err) => {
          if (n === generation) errors[s] = String(err);
        })
        .finally(() => {
          if (n === generation) pending = pending.filter((p) => p !== s);
        });
    }
  }

  function loadMoreSearch() {
    const query = page.query;
    if (!query || /^https?:\/\//i.test(query)) return;
    const n = generation;
    const active = filter === "Все" ? pref.enabled : [filter];
    const targets = active.filter(
      (s) =>
        !exhausted[s] &&
        !pending.includes(s) &&
        !loadingMoreSearch.includes(s) &&
        (results[s]?.length ?? 0) > 0,
    );
    if (!targets.length) return;
    loadingMoreSearch = [...loadingMoreSearch, ...targets];
    for (const s of targets) {
      const nextPage = (searchPages[s] ?? 1) + 1;
      searchPages[s] = nextPage;
      lookup(s, query, pref.limit, false, false, nextPage)
        .then((more) => {
          if (n !== generation) return;
          const prev = results[s] ?? [];
          const seen = new Set(prev.map(key));
          const fresh = more.filter((v) => !seen.has(key(v)));
          if (!fresh.length) {
            exhausted[s] = true;
          } else {
            results[s] = [...prev, ...fresh];
          }
        })
        .catch(() => {
          if (n === generation) exhausted[s] = true;
        })
        .finally(() => {
          if (n === generation)
            loadingMoreSearch = loadingMoreSearch.filter((p) => p !== s);
        });
    }
  }

  $effect(() => {
    const el = searchSentinel;
    const root = main;
    if (!el || !root || !canLoadMore) return;
    const obs = new IntersectionObserver(
      (entries) => {
        if (entries.some((e) => e.isIntersecting)) {
          loadMoreSearch();
        }
      },
      { root, rootMargin: "700px" },
    );
    obs.observe(el);
    return () => obs.disconnect();
  });

  function onMainScroll() {
    if (!main || !canLoadMore) return;
    const remaining = main.scrollHeight - (main.scrollTop + main.clientHeight);
    if (remaining < 700) loadMoreSearch();
  }

  function go(p: Page, tab = false) {
    suggest = false;
    suggestIndex = -1;
    pinMenu = "";
    if (tab) {
      const t = newTab(p);
      db.tabs.push(t);
      db.active = t.id;
    } else {
      current.pages.splice(current.index + 1, Infinity, p);
      current.index++;
    }
  }

  function openSettingsSection(section: number) {
    ui.section = section;
    if (kind !== "Настройки") go({ kind: "Настройки" });
  }

  function openLink(text: string, tab = pref.newTab) {
    const link = videoLink(text);
    if (!link) return false;
    const saved = [...history, ...db.likes, ...feed, ...videos].find(
      (v) => key(v) === key(link.video),
    );
    go({ kind: "Видео", video: saved ?? link.video, start: link.start }, tab);
    return true;
  }

  function pasted(e: ClipboardEvent) {
    if (
      e.target instanceof HTMLInputElement ||
      e.target instanceof HTMLTextAreaElement ||
      document.querySelector("dialog[open]")
    )
      return;
    if (openLink(e.clipboardData?.getData("text/plain") ?? ""))
      e.preventDefault();
  }

  async function incoming() {
    const links = await invoke<string[]>("take_links");
    for (const text of links)
      if (!openLink(text, true))
        notify("Поддерживаются ссылки на видео YouTube, Rutube и VK Видео");
  }

  function submit(q: string) {
    const query = q.trim();
    if (!query) return field?.focus();
    if (openLink(query)) return;
    if (/^https?:\/\//i.test(query)) {
      notify("Проверьте ссылку на видео YouTube, Rutube или VK Видео");
      return;
    }
    if (pref.record)
      db.queries = [query, ...db.queries.filter((x) => x !== query)].slice(
        0,
        40,
      );
    go({
      kind: "Поиск",
      query,
      filter: kind === "Поиск" && !/^https?:/.test(query) ? filter : "Все",
    });
  }

  function searchKeydown(e: KeyboardEvent) {
    if (!suggest || !pref.suggest || !filteredQueries.length) return;
    if (e.key === "ArrowDown") {
      e.preventDefault();
      suggestIndex = (suggestIndex + 1) % filteredQueries.length;
    } else if (e.key === "ArrowUp") {
      e.preventDefault();
      suggestIndex =
        (suggestIndex - 1 + filteredQueries.length) % filteredQueries.length;
    } else if (e.key === "Home") {
      suggestIndex = 0;
    } else if (e.key === "End") {
      suggestIndex = filteredQueries.length - 1;
    } else if (e.key === "Enter" && suggestIndex >= 0) {
      e.preventDefault();
      submit(filteredQueries[suggestIndex]);
    } else if (e.key === "Escape") {
      e.preventDefault();
      suggest = false;
      suggestIndex = -1;
    }
  }

  function open(v: Video, tab = false) {
    // Clicking an anime release card opens the season & episode selector first
    if (v.platform === "Аниме" && v.id.endsWith("_0")) {
      openChannel(v, tab || pref.newTab);
      return;
    }
    go({ kind: "Видео", video: v, list: page.list }, tab || pref.newTab);
  }

  function openChannel(target: Video | ChannelRef, tab = false) {
    const ref: ChannelRef =
      "title" in target ? channelFromVideo(target) : { ...target };
    go({ kind: "Канал", channel: ref }, tab);
  }

  function close(id: string) {
    if (db.tabs.length === 1) {
      if (pref.closeLast) {
        void quit();
        return;
      }
      const t = newTab();
      db.tabs = [t];
      db.active = t.id;
      return;
    }
    const i = db.tabs.findIndex((t) => t.id === id);
    if (i < 0) return;
    db.tabs.splice(i, 1);
    if (id === db.active)
      db.active = db.tabs[Math.min(i, db.tabs.length - 1)].id;
  }

  function tabMove(id: string) {
    const a = db.tabs.findIndex((t) => t.id === drag),
      b = db.tabs.findIndex((t) => t.id === id);
    if (a >= 0 && b >= 0 && db.tabs[a].pinned === db.tabs[b].pinned)
      db.tabs.splice(b, 0, db.tabs.splice(a, 1)[0]);
    drag = "";
    draggingTab = "";
  }

  function modal(action: string, v?: Video) {
    lastOpener = document.activeElement as HTMLElement | null;
    popup = action;
    selected = v;
    name = action === "Переименовать" ? (list?.title ?? "") : "";
    if (!dialog.open) dialog.showModal();
    tick().then(() => dialog.querySelector("input")?.focus());
  }

  function add(v: Video) {
    modal("В плейлист", v);
  }

  function insert(l: List, v: Video) {
    if (!l.items.some((x) => key(x) === key(v))) l.items.push(v);
    dialog.close();
    notify("Добавлено в «" + l.title + "»");
  }

  function confirm() {
    if (popup === "Удалить плейлист") {
      db.lists = db.lists.filter((l) => l.id !== list?.id);
      go({ kind: "Библиотека" });
    } else if (popup === "Переименовать" && list) list.title = name.trim();
    else if (name.trim()) {
      db.lists.unshift({
        id: crypto.randomUUID(),
        title: name.trim(),
        items: selected ? [selected] : [],
      });
      notify("Плейлист создан");
    }
    dialog.close();
  }

  async function quit() {
    await persist();
    await win.close();
  }

  async function hotkey(e: KeyboardEvent) {
    if (
      dialog?.open ||
      document.querySelector("dialog[open]") ||
      e.defaultPrevented
    )
      return;
    if (e.key === "Escape") {
      pinMenu = "";
      suggest = false;
      suggestIndex = -1;
      field?.blur();
      return;
    }
    if (
      (e.target instanceof HTMLInputElement ||
        e.target instanceof HTMLSelectElement ||
        e.target instanceof HTMLTextAreaElement) &&
      !e.ctrlKey
    )
      return;
    if (e.altKey && e.shiftKey && e.code === "KeyO") {
      if (!hotkeyAvailable && !e.repeat)
        void panel(compact ? "restore" : "show");
      return;
    }
    const i = pref.keys.indexOf(combo(e));
    if (i < 0) return;
    e.preventDefault();
    if (i === 0) go({ kind: "Главная" }, true);
    else if (i === 1) close(db.active);
    else if (i === 2 || i === 3) {
      const n = db.tabs.length;
      db.active =
        db.tabs[(db.tabs.indexOf(current) + (i === 2 ? 1 : -1) + n) % n].id;
    } else if (i === 4 || i === 5) {
      if (!field?.isConnected) go({ kind: "Поиск" });
      await tick();
      field?.focus();
      field?.select();
    } else player?.shortcut(i);
  }

  let lastPage: Page | undefined;
  $effect(() => {
    if (!ui.ready) return;
    const p = page;
    if (p === lastPage) return;
    lastPage = p;
    input = p.query ?? "";
    suggest = false;
    suggestIndex = -1;
    if (p.kind === "Поиск") {
      if (p.query) untrack(() => runSearch(p.query!));
      else tick().then(() => field?.focus());
    }
    if (p.kind === "Главная" && !feed.length && !loadingFeed)
      untrack(() => void discover(topic));
    tick().then(() => main?.scrollTo(0, 0));
  });

  $effect(() => {
    if (ui.ready) {
      const data = $state.snapshot(db);
      const id = setTimeout(() => persist(data), 180);
      return () => clearTimeout(id);
    }
  });

  const channel = new BroadcastChannel(channelName);
  let compact = $state(false),
    hotkeyAvailable = $state(true);
  let transitioning = false;

  const queue = $derived.by(() => {
    if (!page.video) return [];
    if (list) return list.items;
    const id = key(page.video);
    const fromChannel =
      channelFeed[channelKey(channelFromVideo(page.video))] ?? [];
    return (
      [fromChannel, ...Object.values(channelFeed), videos, feed, db.likes, history].find(
        (row) => row.some((v) => key(v) === id),
      ) ?? []
    );
  });

  const at = $derived(
    page.video ? queue.findIndex((v) => key(v) === key(page.video!)) : -1,
  );

  const model = $derived.by((): PanelState | undefined => {
    if (!page.video) return;
    return {
      video: page.video,
      liked: db.likes.some((v) => key(v) === key(page.video!)),
      paused: miniSnap ? miniSnap.paused : ui.playerPaused,
      previous: at > 0,
      next: at >= 0 && at < queue.length - 1,
      subtitle: ui.cue,
      cues: miniSnap?.cues ?? [],
      top: pref.miniSubPosition === "Сверху",
      subtitles: pref.miniSubs,
      error: ui.playerError,
      corner: pref.miniCorner,
      time: miniSnap?.time ?? 0,
      duration: miniSnap?.duration ?? page.video.duration ?? 0,
      volume: miniSnap?.volume ?? pref.volume,
      rate: miniSnap?.rate ?? pref.speed,
      stream: miniSnap?.stream,
    };
  });

  function publish() {
    if (!model) return;
    const snap = $state.snapshot(model);
    channel.postMessage(snap);
    void invoke("mini_emit", {
      target: "mini",
      event: "mini-state",
      payload: snap,
    }).catch(() => {});
  }

  $effect(() => {
    if (compact) publish();
  });

  const hasVideo = $derived(!!page.video);
  $effect(() => {
    const active = hasVideo;
    invoke("mini_hotkey", { active })
      .then(() => (hotkeyAvailable = true))
      .catch(() => (hotkeyAvailable = false));
    if (!active && compact) void panel("restore");
  });

  async function panel(action: "show" | "restore" | "hide" | "dismiss") {
    if (transitioning || (action === "show" && !page.video)) return;
    transitioning = true;
    try {
      if (action === "show") {
        miniDismissed = false;
        if (document.fullscreenElement) await document.exitFullscreen();
        miniSnap = player?.getMiniSnapshot?.() ?? null;
        lastMiniSync = {
          time: miniSnap?.time ?? 0,
          paused: miniSnap?.paused ?? ui.playerPaused,
          valid: true,
        };
        await invoke("mini_window", {
          action: "show",
          corner: pref.miniCorner,
          videoMode: true,
        });
        compact = true;
        publish();
        if (pref.miniSubs && pref.autoSubs) {
          player?.kickAutoSubs?.();
        }
      } else if (action === "dismiss") {
        miniDismissed = true;
        const finalTime = lastMiniSync.valid
          ? lastMiniSync.time
          : (miniSnap?.time ?? 0);
        await invoke("mini_emit", {
          target: "mini",
          event: "mini-stop",
          payload: null,
        }).catch(() => {});
        await invoke("mini_window", {
          action: "hide",
          corner: pref.miniCorner,
        });
        compact = false;
        ui.playerPaused = true;
        player?.applyMiniSync?.(finalTime, true, true);
        miniSnap = null;
      } else {
        miniDismissed = false;
        const finalTime = lastMiniSync.valid
          ? lastMiniSync.time
          : (miniSnap?.time ?? 0);
        const finalPaused = lastMiniSync.valid
          ? lastMiniSync.paused
          : (miniSnap?.paused ?? ui.playerPaused);
        await invoke("mini_emit", {
          target: "mini",
          event: "mini-stop",
          payload: null,
        }).catch(() => {});
        await invoke("mini_window", {
          action,
          corner: pref.miniCorner,
        });
        compact = false;
        ui.playerPaused = finalPaused;
        player?.applyMiniSync?.(finalTime, finalPaused, true);
        miniSnap = null;
      }
    } catch {
      notify("Не удалось переключить мини-плеер", true);
    } finally {
      transitioning = false;
    }
  }

  function control({ data }: { data: Control }) {
    if (data === "ready") {
      if (compact) publish();
      return;
    }
    if (typeof data === "object" && data.type === "sync") {
      lastMiniSync = { time: data.time, paused: data.paused, valid: true };
      if (miniSnap) {
        miniSnap.time = data.time;
        miniSnap.paused = data.paused;
      }
      ui.playerPaused = data.paused;
      player?.applyMiniSync?.(data.time, data.paused, false);
      return;
    }
    if (data === "restore") {
      void panel("restore");
      return;
    }
    if (data === "dismiss") {
      void panel("dismiss");
      return;
    }
    if (!page.video) return;
    if (data === "like") like(page.video);
    if (data === "captions") {
      pref.miniSubs = !pref.miniSubs;
      if (pref.miniSubs && pref.autoSubs) {
        player?.kickAutoSubs?.();
      }
    }
    if (data === "toggle") {
      if (ui.playerError) void panel("restore");
      else player?.shortcut(6);
    }
    if (data === "next" || data === "previous") {
      const v = queue[at + (data === "next" ? 1 : -1)];
      if (v) {
        miniSnap = null;
        go({ kind: "Видео", video: v, list: page.list });
        if (compact) {
          // Give Player a moment to resolve next stream and hand it off to mini-player
          const waitNext = window.setInterval(() => {
            if (!compact) {
              clearInterval(waitNext);
              return;
            }
            const snap = player?.getMiniSnapshot?.();
            if (snap?.stream) {
              clearInterval(waitNext);
              miniSnap = snap;
              publish();
            }
          }, 350);
          window.setTimeout(() => clearInterval(waitNext), 9000);
        }
      }
    }
  }

  onMount(() => {
    const onMotionChange = () => (osReduced = motionMedia.matches);
    motionMedia.addEventListener("change", onMotionChange);
    channel.onmessage = control;
    const handlers = [
      listen("incoming", () => {
        if (ui.ready) void incoming();
      }),
      listen("mini-toggle", () => {
        if (compact) {
          void panel(
            pref.miniSecondPress === "Открыть окно Linky"
              ? "restore"
              : "dismiss",
          );
        } else {
          void panel("show");
        }
      }),
      listen<Control>("mini-control", ({ payload }) =>
        control({ data: payload }),
      ),
      listen<boolean>("mini-resize", ({ payload: minimized }) => {
        if (minimized && pref.miniAuto && !compact && !miniDismissed && hasVideo)
          void panel("show");
        if (!minimized) {
          miniDismissed = false;
          if (compact) void panel("hide");
        }
      }),
    ];
    Promise.all(handlers).then(async () => {
      await init();
      await incoming();
      requestAnimationFrame(updateTabLine);
    });
    const unlisten = win.onResized(async () => {
      max = await win.isMaximized();
      requestAnimationFrame(updateTabLine);
    });
    return () => {
      motionMedia.removeEventListener("change", onMotionChange);
      clearTimeout(tipTimer);
      void unlisten.then((f) => f());
      handlers.forEach((p) => p.then((f) => f()));
      channel.close();
    };
  });
</script>

<svelte:window
  onpaste={pasted}
  onkeydown={hotkey}
  onclick={() => (pinMenu = "")}
  onblur={() => {
    pinMenu = "";
    suggest = false;
    suggestIndex = -1;
    hideTip();
  }}
/>

{#snippet searchBox()}
  <form
    class="search"
    onsubmit={(e) => {
      e.preventDefault();
      submit(input);
    }}
  >
    <Search size={18} />
    <input
      bind:this={field}
      bind:value={input}
      placeholder="Поиск видео или прямая ссылка"
      aria-label="Поиск видео"
      aria-expanded={suggest && pref.suggest && filteredQueries.length > 0}
      onfocus={() => {
        suggest = true;
        suggestIndex = -1;
      }}
      onblur={() =>
        setTimeout(() => {
          suggest = false;
          suggestIndex = -1;
        }, 150)}
      onkeydown={searchKeydown}
    />
    {#if input}
      <button
        type="button"
        class="icon"
        title="Очистить"
        onclick={() => {
          input = "";
          suggestIndex = -1;
          field.focus();
        }}><X size={16} /></button
      >
    {/if}
    <button class="primary" aria-label="Найти">
      <ArrowRight size={18} />
    </button>
    {#if suggest && pref.suggest && filteredQueries.length}
      <div class="drop" role="listbox">
        {#each filteredQueries as q, idx}
          <button
            type="button"
            role="option"
            aria-selected={suggestIndex === idx}
            class:highlighted={suggestIndex === idx}
            style:animation-delay={`${idx * 18}ms`}
            onmousedown={(e) => e.preventDefault()}
            onclick={() => submit(q)}
          >
            <History size={15} />
            <span>{q}</span>
          </button>
        {/each}
      </div>
    {/if}
  </form>
{/snippet}

{#snippet cards(items: Video[], editable = false)}
  <div class="grid">
    {#each items as v, i (key(v))}
      <div
        animate:flip={{ duration: reducedMotion ? 0 : 200 }}
        draggable={editable}
        role="group"
        ondragstart={() => (drag = key(v))}
        ondragover={(e) => {
          if (editable) e.preventDefault();
        }}
        ondrop={() => {
          if (!editable || !list) return;
          const from = list.items.findIndex((x) => key(x) === drag);
          if (from >= 0) list.items.splice(i, 0, list.items.splice(from, 1)[0]);
          drag = "";
        }}
      >
        <Card
          {v}
          index={i}
          {open}
          {add}
          openChannel={(video, tab) => openChannel(video, tab)}
          remove={editable
            ? () => list?.items.splice(i, 1)
            : kind === "История"
              ? () => db.history.splice(i, 1)
              : kind === "Понравившиеся"
                ? () => db.likes.splice(i, 1)
                : undefined}
        />
      </div>
    {/each}
  </div>
{/snippet}

{#snippet channelsBlock()}
  {#if db.channels.length}
    <div class="row heading">
      <h2>Ваши <em>каналы</em></h2>
    </div>
    <div class="channels-grid">
      {#each db.channels as ch (channelKey(ch))}
        <button
          class="channel-card"
          onclick={(e) => openChannel(ch, e.ctrlKey)}
          onauxclick={(e) => {
            if (e.button === 1) openChannel(ch, true);
          }}
        >
          <span class="ch-card-avatar">
            {#if ch.avatar}
              <img src={ch.avatar} alt="" />
            {:else}
              {(ch.name || ch.platform)[0]?.toUpperCase() || "L"}
            {/if}
          </span>
          <span class="ch-card-meta">
            <b>{ch.name}</b>
            <small>{ch.platform}</small>
          </span>
        </button>
      {/each}
    </div>
  {/if}
{/snippet}

{#snippet lists()}
  <div class="row heading">
    <h2>Ваши <em>плейлисты</em></h2>
    <button onclick={() => modal("Новый плейлист")}>
      <Plus size={16} />
      Создать плейлист
    </button>
  </div>
  {#if db.lists.length}
    <div class="grid lists">
      {#each db.lists as l}
        <button
          class="album"
          onclick={() => go({ kind: "Плейлист", list: l.id })}
        >
          <span class="cover" class:collage={l.items.length >= 4}>
            {#each l.items.slice(0, l.items.length >= 4 ? 4 : 1) as v}
              <img alt="" use:preview={v} src={v.thumbnail} />
            {:else}
              <ListVideo size={36} />
            {/each}
          </span>
          <b>{l.title}</b>
          <small>{l.items.length} видео</small>
        </button>
      {/each}
    </div>
  {:else}
    <div class="empty-state">
      <p>
        Собирайте смешанные плейлисты из видео YouTube, Rutube и VK Видео в
        одном списке.
      </p>
    </div>
  {/if}
{/snippet}

{#snippet skeleton(count = 4)}
  <div class="grid">
    {#each Array(count) as _}
      <div class="skeleton-card">
        <div class="skeleton"></div>
        <div class="skeleton-line"></div>
        <div class="skeleton-line short"></div>
      </div>
    {/each}
  </div>
{/snippet}

<div
  class="shell"
  class:dense={pref.dense}
  class:eco={pref.eco}
  class:reduced-motion={reducedMotion}
  style:zoom={pref.zoom / 100}
>
  <aside aria-label="Основная навигация">
    <button
      class="brand icon"
      aria-label="Linky — на главную"
      onpointerenter={(e) => showTip("Linky", e)}
      onpointerleave={hideTip}
      onclick={() => go({ kind: "Главная" })}
    >
      <img src={logo} alt="Linky" />
    </button>

    <div class="nav-group">
      {#if activeNavIndex >= 0}
        <span
          class="nav-indicator"
          aria-hidden="true"
          style:transform={`translateY(${activeNavIndex * 48}px)`}
        ></span>
      {/if}
      {#each nav as item}
        <button
          class="icon"
          class:active={kind === item.kind}
          aria-label={item.kind}
          onpointerenter={(e) => showTip(item.kind, e)}
          onpointerleave={hideTip}
          onfocus={(e) => showTip(item.kind, e)}
          onblur={hideTip}
          onclick={() => go({ kind: item.kind })}
        >
          <item.icon
            size={21}
            fill={kind === item.kind ? "currentColor" : "none"}
          />
        </button>
      {/each}
    </div>

    {#if db.lists.length}<hr />{/if}
    {#each db.lists.slice(0, 4) as l}
      <button
        class="icon mini"
        aria-label={l.title}
        onpointerenter={(e) => showTip(l.title, e)}
        onpointerleave={hideTip}
        onclick={() => go({ kind: "Плейлист", list: l.id })}
      >
        {#if l.items[0]?.thumbnail}
          <img use:preview={l.items[0]} src={l.items[0].thumbnail} alt="" />
        {:else}
          {l.title[0]}
        {/if}
      </button>
    {/each}

    <div class="spacer"></div>

    <!-- Accounts & cookies quick switch in bottom rail -->
    <button
      class="icon"
      class:active-standalone={kind === "Настройки" && ui.section === 2}
      aria-label="Аккаунты и cookies"
      onpointerenter={(e) =>
        showTip(
          accountsCount
            ? `Аккаунты и cookies (${accountsCount})`
            : "Аккаунты и cookies",
          e,
        )}
      onpointerleave={hideTip}
      onfocus={(e) => showTip("Аккаунты и cookies", e)}
      onblur={hideTip}
      onclick={() => openSettingsSection(2)}
    >
      <KeyRound size={20} />
      {#if accountsCount > 0}
        <span class="aside-badge" aria-hidden="true"></span>
      {/if}
    </button>

    <button
      class="icon"
      class:active-standalone={kind === "Настройки" && ui.section !== 2}
      aria-label="Настройки"
      onpointerenter={(e) => showTip("Настройки", e)}
      onpointerleave={hideTip}
      onfocus={(e) => showTip("Настройки", e)}
      onblur={hideTip}
      onclick={() => openSettingsSection(ui.section === 2 ? 0 : ui.section)}
    >
      <Settings size={21} />
    </button>
  </aside>

  {#if tipText}
    <div class="rail-tip" style:top={`${tipY}px`}>{tipText}</div>
  {/if}

  <header data-tauri-drag-region>
    <button
      class="icon"
      title="Назад"
      disabled={!current.index}
      onclick={() => current.index--}><ChevronLeft /></button
    >
    <button
      class="icon"
      title="Вперёд"
      disabled={current.index === current.pages.length - 1}
      onclick={() => current.index++}><ChevronRight /></button
    >
    <div class="tabs" bind:this={tabStrip}>
      {#if tabLine.visible}
        <span
          class="tab-indicator"
          aria-hidden="true"
          style:transform={`translateX(${tabLine.x}px) scaleX(${tabLine.w / 100})`}
          style:width="100px"
        ></span>
      {/if}
      {#each db.tabs as t (t.id)}
        <div
          bind:this={tabElements[t.id]}
          animate:flip={{ duration: reducedMotion ? 0 : 200 }}
          in:fade={{ duration: reducedMotion ? 80 : 180 }}
          out:fade={{ duration: reducedMotion ? 60 : 150 }}
          class="tab"
          class:chosen={t === current}
          class:dragging={draggingTab === t.id}
          draggable="true"
          role="group"
          ondragstart={() => {
            drag = t.id;
            draggingTab = t.id;
          }}
          ondragend={() => {
            draggingTab = "";
          }}
          ondragover={(e) => e.preventDefault()}
          ondrop={() => tabMove(t.id)}
          oncontextmenu={(e) => {
            e.preventDefault();
            pinPos = {
              x: Math.min(e.clientX, window.innerWidth - 210),
              y: Math.min(e.clientY, window.innerHeight - 110),
            };
            pinMenu = t.id;
          }}
        >
          <button
            onclick={() => (db.active = t.id)}
            onauxclick={(e) => {
              if (e.button === 1) close(t.id);
            }}
          >
            {#if t.pinned}<Pin size={13} />{/if}
            <span>{titles(t.pages[t.index])}</span>
          </button>
          {#if !t.pinned}
            <button
              class="icon"
              title="Закрыть вкладку"
              onclick={() => close(t.id)}><X size={13} /></button
            >
          {/if}
        </div>
      {/each}
    </div>
    <button
      class="icon"
      title="Новая вкладка (Ctrl+T)"
      onclick={() => go({ kind: "Главная" }, true)}><Plus size={18} /></button
    >
    <div class="spacer" data-tauri-drag-region></div>
    <button
      class="win"
      title="Свернуть"
      onclick={() =>
        pref.miniAuto && page.video ? panel("show") : win.minimize()}
      ><Minus size={15} /></button
    >
    <button
      class="win"
      title="Развернуть"
      onclick={() => win.toggleMaximize()}
    >
      {#if max}<Copy size={13} />{:else}<Square size={12} />{/if}
    </button>
    <button class="win close" title="Закрыть" onclick={quit}>
      <X size={16} />
    </button>

    {#if pinMenu}
      {@const target = db.tabs.find((t) => t.id === pinMenu)}
      {#if target}
        <div
          class="drop tab-menu"
          style:left={`${pinPos.x}px`}
          style:top={`${pinPos.y}px`}
        >
          <button
            style:animation-delay="0ms"
            onclick={() => {
              target.pinned = !target.pinned;
              db.tabs.sort((a, b) => Number(b.pinned) - Number(a.pinned));
            }}
          >
            <Pin size={15} />
            {target.pinned ? "Открепить вкладку" : "Закрепить вкладку"}
          </button>
          <button
            style:animation-delay="20ms"
            onclick={() => close(target.id)}
          >
            <X size={15} />
            Закрыть вкладку
          </button>
        </div>
      {/if}
    {/if}
  </header>

  <main bind:this={main} onscroll={onMainScroll}>
    {#if pref.glow && !pref.eco}
      <div class="ambient-layer" aria-hidden="true">
        <div class="ambient-blob home" class:on={ambientTheme === "home"}></div>
        <div
          class="ambient-blob search"
          class:on={ambientTheme === "search"}
        ></div>
        <div
          class="ambient-blob library"
          class:on={ambientTheme === "library"}
        ></div>
        <div
          class="ambient-blob history"
          class:on={ambientTheme === "history"}
        ></div>
        <div
          class="ambient-blob likes"
          class:on={ambientTheme === "likes"}
        ></div>
        <div
          class="ambient-blob settings"
          class:on={ambientTheme === "settings"}
        ></div>
        <div
          class="ambient-blob video"
          class:on={ambientTheme === "video"}
        ></div>
      </div>
    {/if}

    {#if ui.ready}
      {#key page}
        <section class="page">
          {#if kind === "Главная"}
            <div class="hero" class:glow={pref.glow && !pref.eco}>
              <Wave choose={() => modal("Создать микс")} />
              <span class="hero-eyebrow"
                >Локальный видеоклиент · без рекламы</span
              >
              <h1>Lin<em>ky</em></h1>
              {@render searchBox()}
              <div class="row platforms">
                {#each sources as s}
                  <button
                    class:muted={!pref.enabled.includes(s)}
                    onclick={() => {
                      if (pref.enabled.includes(s)) {
                        if (pref.enabled.length > 1)
                          pref.enabled = pref.enabled.filter((i) => i !== s);
                        else notify("Выберите хотя бы один источник");
                      } else pref.enabled.push(s);
                    }}><span></span>{s}</button
                  >
                {/each}
                <button
                  class="account-chip"
                  onclick={() => openSettingsSection(2)}
                >
                  <KeyRound size={13} />
                  {accountsCount > 0
                    ? `Cookies · ${accountsCount}`
                    : "Cookies"}
                </button>
              </div>
            </div>

            {#if unfinished.length && pref.remember}
              <h2>Продолжить <em>просмотр</em></h2>
              {@render cards(unfinished.slice(0, 4))}
            {/if}

            {#if history.length}
              <h2>Недавние</h2>
              {@render cards(history.slice(0, 4))}
            {/if}

            {#if db.channels.length}
              {@render channelsBlock()}
            {/if}

            {#if db.lists.length}
              {@render lists()}
            {/if}

            <div class="heading row">
              <h2>Что <em>посмотреть</em></h2>
              <button
                class="icon"
                class:loading={loadingFeed}
                title="Обновить подборку"
                disabled={loadingFeed}
                onclick={() => discover(topic, true)}
              >
                <span class="btn-label"><RefreshCw size={17} /></span>
              </button>
            </div>
            <div class="row filters">
              {#each topics as t}
                <button
                  class:primary={topic === t}
                  onclick={() => discover(t)}>{t}</button
                >
              {/each}
            </div>
            {#if loadingFeed && !feed.length}
              {@render skeleton(8)}
            {:else if feed.length}
              {@render cards(feed)}
            {:else}
              <div class="empty-state">
                <p>
                  Подборка недоступна. Проверьте сеть или выберите другую тему.
                </p>
              </div>
            {/if}

            {#if !db.lists.length}
              {@render lists()}
            {/if}
          {:else if kind === "Поиск"}
            <h1>По<em>иск</em></h1>
            {@render searchBox()}
            <div class="row filters">
              {#each ["Все", ...pref.enabled] as s}
                <button
                  class:primary={filter === s}
                  onclick={() => (page.filter = s)}>{s}</button
                >
              {/each}
            </div>
            {#if page.query}
              {#each visibleErrors as [s, msg]}
                <div class="notice-bar">
                  <span><b>{s}</b> · {msg}</span>
                  <div class="row">
                    {#if msg.includes("cookies") || msg.includes("Аккаунты")}
                      <button onclick={() => openSettingsSection(2)}>
                        <KeyRound size={14} />
                        Настроить cookies
                      </button>
                    {/if}
                    <button onclick={() => runSearch(page.query!, s)}>
                      {s === "VK Видео" && msg.includes("проверк")
                        ? "Открыть проверку"
                        : "Повторить"}
                    </button>
                  </div>
                </div>
              {/each}
              {#if visiblePending.length}
                <p>Ищем в {visiblePending.join(", ")}…</p>
              {/if}
              {#if videos.length}
                {@render cards(videos)}
                {#if visibleLoadingMore.length}
                  {@render skeleton(4)}
                {/if}
                {#if canLoadMore}
                  <div class="row" bind:this={searchSentinel} style:margin-top="-16px">
                    <button
                      class:loading={visibleLoadingMore.length > 0}
                      disabled={visibleLoadingMore.length > 0}
                      onclick={loadMoreSearch}
                    >
                      <span class="btn-label">Загрузить ещё (показано {videos.length})</span>
                    </button>
                  </div>
                {/if}
              {:else if visiblePending.length}
                {@render skeleton(8)}
              {:else if !visibleErrors.length}
                <div class="empty-state">
                  <p>Видео по запросу «{page.query}» не найдены.</p>
                </div>
              {/if}
            {:else if db.queries.length}
              <h2>Недавние <em>запросы</em></h2>
              <div class="row filters">
                {#each db.queries as q}
                  <button onclick={() => submit(q)}>{q}</button>
                {/each}
              </div>
            {:else}
              <div class="empty-state">
                <p>
                  Введите запрос или вставьте прямую ссылку на YouTube, Rutube
                  или VK Видео.
                </p>
              </div>
            {/if}
          {:else if kind === "Аниме"}
            {#await import("./AnimeCatalog.svelte") then module}
              <module.default
                {open}
                {add}
                openChannel={(video, tab) => openChannel(video, tab)}
              />
            {/await}
          {:else if kind === "Библиотека"}
            <h1>Библио<em>тека</em></h1>
            <div class="row filters">
              <button onclick={() => go({ kind: "Понравившиеся" })}>
                <Heart size={15} />
                Понравившиеся · {db.likes.length}
              </button>
              <button onclick={() => go({ kind: "История" })}>
                <History size={15} />
                История · {history.length}
              </button>
            </div>
            {@render channelsBlock()}
            {@render lists()}
          {:else if kind === "Канал" && page.channel}
            {#await import("./Channel.svelte") then module}
              <module.default
                channel={page.channel}
                {open}
                {add}
                openAccounts={() => openSettingsSection(2)}
              />
            {/await}
          {:else if kind === "Плейлист" && list}
            <div class="row heading">
              <h1>{list.title}</h1>
              {#if list.items.length}
                <button class="primary" onclick={() => open(list!.items[0])}>
                  <Play size={16} />
                  Смотреть
                </button>
              {/if}
              <button
                class="icon"
                title="Переименовать"
                onclick={() => modal("Переименовать")}><Pencil /></button
              >
              <button
                class="icon"
                title="Удалить"
                onclick={() => modal("Удалить плейлист")}><Trash2 /></button
              >
            </div>
            {#if list.items.length}
              {@render cards(list.items, true)}
            {:else}
              <div class="empty-state">
                <p>Добавьте видео через кнопку «В плейлист» на карточке.</p>
              </div>
            {/if}
          {:else if kind === "Настройки"}
            {#await import("./Settings.svelte") then module}
              <module.default />
            {/await}
          {:else if page.video}
            {#await import("./Player.svelte") then module}
              <module.default
                bind:this={player}
                v={page.video}
                offset={page.start}
                minimize={() => panel("show")}
                miniActive={compact}
                onCuesUpdate={(cues) => {
                  if (miniSnap) miniSnap.cues = cues;
                  if (compact) {
                    void invoke("mini_emit", {
                      target: "mini",
                      event: "mini-cues",
                      payload: cues,
                    }).catch(() => {});
                  }
                }}
                onUserPause={(isPaused) => {
                  if (compact) {
                    if (miniSnap) miniSnap.paused = isPaused;
                    lastMiniSync = {
                      ...lastMiniSync,
                      paused: isPaused,
                      valid: true,
                    };
                    ui.playerPaused = isPaused;
                    void invoke("mini_emit", {
                      target: "mini",
                      event: "mini-command",
                      payload: isPaused ? "pause" : "play",
                    }).catch(() => {});
                  }
                }}
                openAccounts={() => openSettingsSection(2)}
                openChannel={(video, tab) => openChannel(video, tab)}
                onRemoteVideo={(video, start) =>
                  go({ kind: "Видео", video, start })}
                channelVideos={channelFeed[channelKey(channelFromVideo(page.video))]}
                {list}
                {add}
                next={(v) => go({ kind: "Видео", video: v, list: page.list })}
              />
            {/await}
          {:else}
            <h1>{kind}</h1>
            {#if kind === "Плейлист"}
              <div class="empty-state"><p>Плейлист удалён.</p></div>
            {:else if (kind === "История" ? history : db.likes).length}
              {@render cards(kind === "История" ? history : db.likes)}
            {:else}
              <div class="empty-state">
                <p>
                  {kind === "История"
                    ? "Здесь появятся просмотренные видео."
                    : "Нажмите на сердце под видео, чтобы добавить его сюда."}
                </p>
              </div>
            {/if}
          {/if}
        </section>
      {/key}
    {/if}
  </main>
</div>

<dialog
  bind:this={dialog}
  onclick={(e) => {
    if (e.target === dialog) dialog.close();
  }}
  onclose={() => {
    popup = "";
    building = false;
    mixJob++;
    lastOpener?.focus();
    lastOpener = null;
  }}
>
  <form
    onsubmit={(e) => {
      e.preventDefault();
      confirm();
    }}
  >
    <div class="row heading">
      <h3>{popup}</h3>
      <button
        type="button"
        class="icon"
        title="Закрыть"
        onclick={() => dialog.close()}><X /></button
      >
    </div>
    {#if popup === "Создать микс"}
      {#if building}
        <p role="status">Подбираем видео…</p>
      {:else}
        <button
          class="mix-choice"
          type="button"
          disabled={!familiar().length}
          onclick={() => createMix(false)}
        >
          <History size={21} />
          <span>
            <b>Знакомое</b>
            <small>
              {familiar().length
                ? "Из истории, избранного и плейлистов"
                : "Сначала посмотрите или сохраните видео"}
            </small>
          </span>
        </button>
        <button
          class="mix-choice"
          type="button"
          onclick={() => createMix(true)}
        >
          <Sparkles size={21} />
          <span>
            <b>Что-то новое</b>
            <small>Видео, которых ещё нет в вашей библиотеке</small>
          </span>
        </button>
      {/if}
    {:else if popup === "В плейлист"}
      {#each db.lists as l}
        <button
          type="button"
          class="item"
          onclick={() => insert(l, selected!)}
        >
          <ListVideo size={16} />
          {l.title}
        </button>
      {/each}
      <button
        class="primary"
        type="button"
        onclick={() => modal("Новый плейлист", selected)}
      >
        <Plus size={16} />
        Создать плейлист
      </button>
    {:else if popup === "Удалить плейлист"}
      <p>Удалить «{list?.title}» из библиотеки?</p>
      <button class="primary">Удалить</button>
    {:else}
      <input
        required
        maxlength="80"
        placeholder="Название плейлиста"
        bind:value={name}
      />
      <button class="primary" disabled={!name.trim()}>
        {popup === "Переименовать" ? "Сохранить" : "Создать"}
      </button>
    {/if}
  </form>
</dialog>

{#if ui.toasts.length}
  <div class="toast-stack" role="region" aria-label="Уведомления">
    {#each ui.toasts as t (t.id)}
      <div
        animate:flip={{ duration: reducedMotion ? 0 : 200 }}
        out:fade={{ duration: reducedMotion ? 60 : 160 }}
        class="toast"
        class:error={t.error}
        role={t.error ? "alert" : "status"}
        onpointerenter={() => pauseToast(t.id)}
        onpointerleave={() => resumeToast(t.id)}
      >
        <span class="toast-text">{t.message}</span>
        {#if t.action === "update"}
          <button
            onclick={() => {
              dismissToast(t.id);
              void update();
            }}>Обновить yt-dlp</button
          >
        {:else if t.action === "cookies"}
          <button
            onclick={() => {
              dismissToast(t.id);
              openSettingsSection(2);
            }}>Аккаунты</button
          >
        {/if}
        <button
          class="icon"
          title="Закрыть"
          onclick={() => dismissToast(t.id)}><X size={15} /></button
        >
      </div>
    {/each}
  </div>
{/if}
