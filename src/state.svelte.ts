import { Channel, invoke } from "@tauri-apps/api/core";
export const sources = ["YouTube", "Rutube", "VK Видео", "Аниме"];
export type Video = {
  id: string;
  platform: string;
  title: string;
  thumbnail: string;
  duration: number;
  channel: string;
  channel_id?: string;
  channel_url?: string;
  channel_avatar?: string;
  url: string;
};
export type ChannelRef = {
  platform: string;
  id: string;
  name: string;
  url?: string;
  avatar?: string;
  videoId?: string;
};
export type SeasonInfo = {
  id: string;
  name: string;
  year?: number | null;
  kind: string;
  episodes?: number | null;
};
export type ChannelData = {
  platform: string;
  id: string;
  name: string;
  url: string;
  avatar: string;
  description: string;
  subscribers?: number | null;
  total_videos?: number | null;
  videos: Video[];
  has_more: boolean;
  seasons?: SeasonInfo[];
  dubs?: string[];
  active_dub?: string;
};
export type SubtitleHit = {
  id: string;
  name: string;
  lang: string;
  format: string;
  url: string;
  downloads: number;
};
export type Entry = { video: Video; time: number; position: number };
export type List = { id: string; title: string; items: Video[] };
export type CookieMode = "none" | "file" | "browser";
export type CookieBrowser = "chrome" | "edge" | "firefox";
export type ToastAction = "appUpdate" | "update" | "cookies";
export type Toast = {
  id: string;
  message: string;
  error: boolean;
  action?: ToastAction;
};
export type Page = {
  kind:
    | "Главная"
    | "Поиск"
    | "Аниме"
    | "Библиотека"
    | "История"
    | "Настройки"
    | "Понравившиеся"
    | "Видео"
    | "Плейлист"
    | "Канал";
  query?: string;
  video?: Video;
  start?: number;
  list?: string;
  channel?: ChannelRef;
  filter?: string;
};
export const defaults = {
  quality: "Авто",
  codec: "Авто",
  speed: 1,
  next: true,
  remember: true,
  volume: 0.8,
  keepVolume: true,
  normalize: false,
  skip: 10,
  subs: false,
  autoSubs: false,
  autoSubsOptIn: true,
  sttModel: "turbo",
  sttTurboMigrated: true,
  subPosition: "Снизу",
  miniAuto: true,
  miniSecondPress: "Скрыть мини-плеер",
  miniCorner: "Слева снизу",
  miniSubs: true,
  miniSubPosition: "Снизу",
  subLang: "ru",
  subSize: 20,
  sponsor: true,
  mode: "Пропускать",
  sponsorTypes: ["sponsor", "selfpromo", "intro", "outro"],
  animeMigrated: true,
  enabled: [...sources],
  mix: "Чередовать",
  first: "YouTube",
  limit: 20,
  region: "RU",
  lang: "ru",
  safe: true,
  record: true,
  suggest: true,
  ytCookieMode: "none" as CookieMode,
  ytCookieBrowser: "chrome" as CookieBrowser,
  ytCookieFile: "",
  vkCookieMode: "none" as CookieMode,
  vkCookieBrowser: "chrome" as CookieBrowser,
  vkCookieFile: "",
  zoom: 100,
  glow: true,
  dots: true,
  eco: false,
  motion: "Системное",
  newTab: false,
  restore: true,
  closeLast: false,
  dense: false,
  uiLang: "ru",
  cacheSize: 500,
  days: 0,
  auto: false,
  autoAppUpdate: true,
  channel: "stable",
  ffmpegPath: "",
  keys: [
    "Ctrl+T",
    "Ctrl+W",
    "Ctrl+Tab",
    "Ctrl+Shift+Tab",
    "Ctrl+K",
    "/",
    "Space",
    "F",
    "M",
    "ArrowLeft",
    "ArrowRight",
    "ArrowUp",
    "ArrowDown",
    "J",
    "L",
  ],
};
export const actions = [
  "Новая вкладка",
  "Закрыть вкладку",
  "Следующая вкладка",
  "Предыдущая вкладка",
  "Поиск",
  "Поиск (доп.)",
  "Пауза / запуск",
  "Полный экран",
  "Звук",
  "Назад",
  "Вперёд",
  "Громче",
  "Тише",
  "Назад на 10 с",
  "Вперёд на 10 с",
];
export function newTab(page: Page = { kind: "Главная" }) {
  return {
    id: crypto.randomUUID() as string,
    pinned: false,
    pages: [page],
    index: 0,
  };
}
const initial = newTab();
export const db = $state({
  tabs: [initial],
  active: initial.id,
  lists: [] as List[],
  likes: [] as Video[],
  channels: [] as ChannelRef[],
  history: [] as Entry[],
  queries: [] as string[],
  prefs: structuredClone(defaults),
});
export const ui = $state({
  ready: false,
  path: "",
  toasts: [] as Toast[],
  section: 0,
  playerPaused: true,
  playerError: false,
  cue: "",
});

const toastTimers = new Map<
  string,
  { handle: number; remaining: number; started: number }
>();

export function dismissToast(id: string) {
  const timer = toastTimers.get(id);
  if (timer) {
    clearTimeout(timer.handle);
    toastTimers.delete(id);
  }
  const idx = ui.toasts.findIndex((t) => t.id === id);
  if (idx >= 0) ui.toasts.splice(idx, 1);
}

function scheduleToast(id: string, ms: number) {
  const handle = window.setTimeout(() => dismissToast(id), ms);
  toastTimers.set(id, { handle, remaining: ms, started: Date.now() });
}

export function pauseToast(id: string) {
  const timer = toastTimers.get(id);
  if (!timer) return;
  clearTimeout(timer.handle);
  const elapsed = Date.now() - timer.started;
  timer.remaining = Math.max(800, timer.remaining - elapsed);
}

export function resumeToast(id: string) {
  const timer = toastTimers.get(id);
  if (!timer) return;
  timer.started = Date.now();
  timer.handle = window.setTimeout(() => dismissToast(id), timer.remaining);
}

export function notify(msg: string, err = false, action?: ToastAction) {
  const inferred: ToastAction | undefined =
    action ??
    (err && msg.includes("yt-dlp")
      ? "update"
      : err && (msg.includes("cookies") || msg.includes("Аккаунты"))
        ? "cookies"
        : undefined);
  const duplicate = ui.toasts.find(
    (t) => t.message === msg && t.error === err,
  );
  if (duplicate) {
    if (!err) {
      const existing = toastTimers.get(duplicate.id);
      if (existing) clearTimeout(existing.handle);
      scheduleToast(duplicate.id, 4600);
    }
    return;
  }
  const id = crypto.randomUUID();
  ui.toasts.push({ id, message: msg, error: err, action: inferred });
  if (ui.toasts.length > 4) {
    const oldest = ui.toasts[0];
    if (oldest) dismissToast(oldest.id);
  }
  if (!err) scheduleToast(id, 4600);
}

export function connectedAccountsCount() {
  let n = 0;
  if (db.prefs.ytCookieMode !== "none") n++;
  if (db.prefs.vkCookieMode !== "none") n++;
  return n;
}

export function channelFromVideo(v: Video): ChannelRef {
  return {
    platform: v.platform,
    id: v.channel_id || (v.platform === "VK Видео" ? v.id.split("_")[0] : ""),
    name: v.channel || v.platform,
    url: v.channel_url || "",
    avatar: v.channel_avatar || "",
    videoId: v.id,
  };
}

export const channelKey = (c: { platform: string; id?: string; url?: string; name?: string }) =>
  c.platform + ":" + (c.id || c.url || c.name || "");

export function isFollowed(c: ChannelRef) {
  const k = channelKey(c);
  return db.channels.some((item) => channelKey(item) === k);
}

export function follow(c: ChannelRef) {
  const k = channelKey(c);
  const idx = db.channels.findIndex((item) => channelKey(item) === k);
  if (idx < 0) {
    db.channels.unshift({
      platform: c.platform,
      id: c.id,
      name: c.name,
      url: c.url,
      avatar: c.avatar,
    });
    notify(`Вы подписались на «${c.name}»`);
  } else {
    db.channels.splice(idx, 1);
    notify(`Подписка на «${c.name}» отменена`);
  }
}

export const channelFeed = $state<Record<string, Video[]>>({});
const channelCache = new Map<string, { expires: number; task: Promise<ChannelData> }>();

export function clearChannelCache() {
  channelCache.clear();
}

export function fetchChannel(
  ref: ChannelRef,
  page = 1,
  tab = "videos",
  refresh = false,
) {
  const cacheId = JSON.stringify([
    ref.platform,
    ref.id,
    ref.url || "",
    ref.videoId || "",
    page,
    tab,
    db.prefs.safe,
  ]);
  const existing = channelCache.get(cacheId);
  if (!refresh && existing && existing.expires > Date.now())
    return existing.task;
  const task = invoke<ChannelData>("channel", {
    platform: ref.platform,
    channelId: ref.id || "",
    channelUrl: ref.url || "",
    channelName: ref.name || "",
    videoId: ref.videoId || "",
    page,
    tab,
  });
  channelCache.set(cacheId, { task, expires: Date.now() + 5 * 60000 });
  task.catch(() => {
    if (channelCache.get(cacheId)?.task === task) channelCache.delete(cacheId);
  });
  if (channelCache.size > 30)
    channelCache.delete(channelCache.keys().next().value!);
  return task;
}

export const openExternal = (url: string) =>
  invoke("open_url", { url }).catch(() =>
    notify("Не удалось открыть страницу на платформе", true),
  );

export const key = (v: Video) => v.platform + v.id;
export const clock = (secs: number) =>
  new Date(Math.max(0, Number.isFinite(secs) ? secs : 0) * 1000)
    .toISOString()
    .slice(secs >= 3600 ? 11 : 14, 19);
export function trimHistory() {
  if (db.prefs.days)
    db.history = db.history.filter(
      (e) => e.time > Date.now() - db.prefs.days * 86400000,
    );
}
export async function init() {
  try {
    const saved = await invoke<Partial<typeof db> & { path: string }>("load");
    ui.path = saved.path;
    const { path, prefs, tabs, active, ...library } = saved;
    Object.assign(db, library);
    Object.assign(db.prefs, prefs);
    if (!prefs || !("animeMigrated" in prefs)) {
      if (!db.prefs.enabled.includes("Аниме")) db.prefs.enabled.push("Аниме");
      db.prefs.sponsor = true;
      db.prefs.animeMigrated = true;
    }
    if (!prefs || !("sttTurboMigrated" in prefs)) {
      if (!db.prefs.sttModel || db.prefs.sttModel === "ru") {
        db.prefs.sttModel = "turbo";
      }
      db.prefs.sttTurboMigrated = true;
    }
    // Older versions persisted true even if the user never enabled Whisper.
    if (!prefs?.autoSubsOptIn) {
      db.prefs.autoSubs = false;
      db.prefs.autoSubsOptIn = true;
    }
    if (!db.prefs.keepVolume) db.prefs.volume = defaults.volume;
    if (db.prefs.restore && tabs?.length) {
      db.tabs = tabs;
      db.active = tabs.find((t) => t.id === active)?.id ?? tabs[0].id;
    }
    trimHistory();
    ui.ready = true;
    if (db.prefs.auto) void update(true);
    if (db.prefs.autoAppUpdate) void checkAppUpdate(true);
  } catch {
    notify("Не удалось прочитать локальную базу. Перезапустите Linky.", true);
  }
}
let pending = Promise.resolve();
export function persist(data = $state.snapshot(db)) {
  if (!ui.ready) return pending;
  pending = pending
    .then(() => invoke<void>("save", { data }))
    .catch(() => notify("Не удалось записать изменения на диск", true));
  return pending;
}
type DownloadProgress = { bytes: number; total: number; retry: number };
type UpdatePhase = "idle" | "checking" | "available" | "downloading" | "paused" | "ready" | "installing";
export const appUpdate = $state({
  phase: "idle" as UpdatePhase,
  latest: "",
  error: "",
  progress: { bytes: 0, total: 0, retry: 0 } as DownloadProgress,
});

export async function checkAppUpdate(auto = false) {
  if (appUpdate.phase !== "idle") return;
  appUpdate.phase = "checking";
  appUpdate.error = "";
  try {
    const latest = await invoke<string | null>("check_app_update");
    appUpdate.latest = latest ?? "";
    appUpdate.phase = latest ? "available" : "idle";
    if (latest && auto && db.prefs.autoAppUpdate) await downloadAppUpdate();
    else if (!latest && !auto) notify("Установлена последняя версия Linky");
  } catch (e) {
    appUpdate.phase = "idle";
    appUpdate.error = String(e);
  }
}

export async function downloadAppUpdate() {
  if (!["available", "paused"].includes(appUpdate.phase)) return;
  appUpdate.phase = "downloading";
  appUpdate.error = "";
  const progress = new Channel<DownloadProgress>();
  progress.onmessage = (data) => { appUpdate.progress = data; };
  try {
    const done = await invoke<boolean>("download_app_update", { progress });
    appUpdate.phase = done ? "ready" : "paused";
    if (done) notify("Linky v" + appUpdate.latest + " скачан и готов к установке", false, "appUpdate");
  } catch (e) {
    appUpdate.phase = "paused";
    appUpdate.error = String(e);
    notify("Загрузка Linky прервана. Можно продолжить в настройках.", false, "appUpdate");
  }
}

export async function installAppUpdate() {
  if (appUpdate.phase !== "ready") return;
  appUpdate.phase = "installing";
  appUpdate.error = "";
  try {
    await persist();
    await invoke("install_app_update");
  } catch (e) {
    appUpdate.error = String(e);
    appUpdate.phase = "available";
  }
}

export async function update(silent = false) {
  try {
    const msg = await invoke<string>("update", { channel: db.prefs.channel });
    if (!silent || msg.includes("обновлён")) notify(msg);
  } catch {
    notify(
      "Не удалось обновить yt-dlp. Проверьте сеть и повторите позже.",
      true,
      "update",
    );
  }
}
let verification = { until: 0, message: "" };
const cache = new Map<string, { expires: number; task: Promise<Video[]> }>();
export function clearSearchCache() {
  cache.clear();
  channelCache.clear();
}
export function lookup(
  platform: string,
  query: string,
  count = db.prefs.limit,
  refresh = false,
  interactive = false,
  page = 1,
) {
  const { lang, region, safe, ytCookieMode, vkCookieMode } = db.prefs;
  const authKey = platform === "YouTube" ? ytCookieMode : vkCookieMode;
  const id = JSON.stringify([
    platform,
    query.trim(),
    count,
    lang,
    region,
    safe,
    authKey,
    page,
  ]);
  const existing = cache.get(id);
  if (!refresh && existing && existing.expires > Date.now())
    return existing.task;
  const vkSearch = platform === "VK Видео" && !/^https?:/.test(query);
  if (vkSearch && !interactive && verification.until > Date.now())
    return Promise.reject(verification.message);
  const task = invoke<Video[]>(interactive ? "vk_retry" : "search", {
    platform,
    query,
    count,
    lang,
    region,
    page,
  });
  cache.set(id, { task, expires: Date.now() + 5 * 60000 });
  const clear = () => {
    if (cache.get(id)?.task === task) cache.delete(id);
  };
  task.then(
    (items) => {
      if (vkSearch) verification.until = 0;
      if (!items.length) clear();
    },
    (e) => {
      clear();
      if (vkSearch && String(e).includes("проверк"))
        verification = { until: Date.now() + 120000, message: String(e) };
    },
  );
  if (cache.size > 40) cache.delete(cache.keys().next().value!);
  return task;
}
export function like(v: Video) {
  const i = db.likes.findIndex((item) => key(item) === key(v));
  if (i < 0) db.likes.unshift(v);
  else db.likes.splice(i, 1);
}
export const original = (v: Video) =>
  invoke("original", { platform: v.platform, id: v.id }).catch(() =>
    notify("Ошибка открытия ссылки", true),
  );
export const position = (v: Video) =>
  db.history.find((e) => key(e.video) === key(v))?.position ?? 0;
