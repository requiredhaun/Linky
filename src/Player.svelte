<script lang="ts">
  import VkPlayer from "./VkPlayer.svelte";
  import { onMount, untrack } from "svelte";
  import { invoke } from "@tauri-apps/api/core";
  import { listen } from "@tauri-apps/api/event";
  import {
    Heart,
    ListPlus,
    ArrowUpRight,
    Play,
    Pause,
    Volume2,
    VolumeX,
    Maximize,
    Minimize,
    SkipForward,
    Subtitles,
    PictureInPicture2,
    FilePlus2,
    KeyRound,
    ChevronRight,
    UserPlus,
    UserCheck,
    Users,
    Copy,
    Send,
    Unplug,
    RotateCcw,
    Search,
    Download,
    Mic,
  } from "@lucide/svelte";
  import {
    db,
    ui,
    key,
    clock,
    position,
    original,
    like,
    notify,
    update,
    trimHistory,
    channelFromVideo,
    channelKey,
    channelFeed,
    follow,
    isFollowed,
    type List,
    type SeasonInfo,
    type SubtitleHit,
    type Video,
  } from "./state.svelte";
  import {
    parseSubtitles,
    fetchSubtitles,
    cueAt,
    type Cue,
  } from "./subtitles";
  import {
    p2p,
    createRoom,
    joinRoom,
    disconnectP2P,
    sendP2P,
    sendChat,
    onP2PMessage,
  } from "./p2p.svelte";
  import Mini from "./Mini.svelte";
  type MiniStream = { hls?: string; url?: string; audio?: string };
  import type Hls from "hls.js";

  let {
    v,
    add,
    next,
    list,
    channelVideos,
    offset,
    minimize,
    openAccounts,
    openChannel,
    onRemoteVideo,
    miniActive = false,
    restore, dismiss, previousMini, nextMini,
  }: {
    v: Video;
    add: (v: Video) => void;
    next: (v: Video) => void;
    list?: List;
    channelVideos?: Video[];
    offset?: number;
    minimize: () => void;
    openAccounts?: () => void;
    openChannel?: (v: Video, tab?: boolean) => void;
    onRemoteVideo?: (video: Video, start: number) => void;
    miniActive?: boolean;
    restore: () => void;
    dismiss: () => void;
    previousMini?: () => void;
    nextMini?: () => void;
  } = $props();

  const pref = $derived(db.prefs);

  type Stream = { height: number; url: string; audio?: string; hls?: boolean };
  type SkipSegment = { segment: [number, number]; category?: string };
  type SubTrackOption = { label: string; lang: string; url: string };
  type DubSwitch = { dub: string; id: string; same_episode: boolean };
  type Data = {
    hls?: string;
    hls_levels?: Stream[];
    streams?: Stream[];
    skip_segments?: SkipSegment[];
    episodes?: Video[];
    seasons?: SeasonInfo[];
    dubs?: string[];
    dub_switches?: DubSwitch[];
    active_dub?: string;
    resolved_id?: string;
    subtitle?: string;
    subtitles_list?: SubTrackOption[];
    title?: string;
    channel?: string;
    channel_id?: string;
    channel_url?: string;
    channel_avatar?: string;
    thumbnail?: string;
    description?: string;
    duration?: number;
  };

  let data = $state<Data>({}),
    useVkFallback = $state(false),
    error = $state(""),
    loading = $state(true),
    paused = $state(true),
    muted = $state(false),
    visible = $state(true),
    isFull = $state(false);

  let rate = $state(1),
    time = $state(0),
    duration = $state(0),
    quality = $state("Авто"),
    heights = $state<number[]>([]);

  let split = $state(false),
    activeStream = $state<MiniStream | undefined>(undefined),
    localSub = $state(""),
    parsedCues = $state<Cue[]>([]),
    segments = $state<SkipSegment[]>([]),
    ask = $state<{ end: number; label: string } | null>(null),
    undoSkip = $state<{ from: number; label: string } | null>(null);

  const skippedRanges = new Set<string>();
  let undoTimer: number | undefined;

  // Automatic streaming local subtitles (whisper.cpp rolling chunks)
  const sttDone = new Set<number>();
  let sttRunning = false;
  let sttUsingAi = $state(false);
  let sttBadge = $state("");
  let sttErrors = 0;
  let sttSession = 0;
  let lastSttModel = "";
  let miniVideo = $state(true);
  let aspect = $state(16 / 9);
  export function videoAspect() {
    return useVkFallback ? 16 / 9 : aspect;
  }
  function readAspect() {
    if (!video?.videoWidth || !video.videoHeight) return;
    const next = video.videoWidth / video.videoHeight;
    if (Math.abs(next / aspect - 1) < 0.002) return;
    aspect = next;
    if (miniActive && miniVideo) {
      void invoke("mini_window", { action: "aspect", aspect, corner: pref.miniCorner })
        .catch(() => notify("Не удалось изменить размер мини-плеера", true));
    }
  }
  let loadId = 0;
  let mountId = 0;
  let pauseRequested = false;

  function sttChunkLen() {
    // With Vulkan GPU acceleration, even Large v3 Turbo transcribes a 16s chunk in ~1.4s!
    return 16;
  }

  function sttStreamUrl() {
    return activeStream?.audio || activeStream?.url || activeStream?.hls || "";
  }

  function subsWanted() {
    return pref.subs || (miniActive && pref.miniSubs);
  }

  function hasNonAiSubtitles() {
    // Never let empty HLS CEA-608 phantom tracks block Whisper AI auto-subtitles
    return !sttUsingAi && (parsedCues.length > 0 || !!localSub);
  }

  function mergeCues(incoming: Cue[]) {
    if (!incoming.length) return;
    const merged = [...parsedCues, ...incoming];
    merged.sort((a, b) => a.start - b.start);
    const dedup: Cue[] = [];
    for (const c of merged) {
      const prev = dedup[dedup.length - 1];
      if (
        prev &&
        Math.abs(prev.start - c.start) < 0.35 &&
        prev.text === c.text
      )
        continue;
      dedup.push(c);
    }
    parsedCues = dedup;
    refreshCue();

  }

  async function pumpAutoSubs() {
    if (
      disposed ||
      sttRunning ||
      useVkFallback ||
      !subsWanted() ||
      !pref.autoSubs ||
      hasNonAiSubtitles()
    )
      return;
    const streamUrl = sttStreamUrl();
    if (!streamUrl || sttErrors >= 3) return;

    const chunkLen = sttChunkLen();
    const nowTime =
      (video && video.currentTime > 0 ? video.currentTime : 0) || start || time;
    const curChunk = Math.max(0, Math.floor(nowTime / chunkLen));
    const maxChunk =
      duration > 0
        ? Math.floor(Math.max(0, duration - 1) / chunkLen)
        : curChunk + 2;

    let target: number | null = null;
    for (let offsetIdx = 0; offsetIdx <= 2; offsetIdx++) {
      const idx = curChunk + offsetIdx;
      if (idx > maxChunk) break;
      if (!sttDone.has(idx)) {
        target = idx;
        break;
      }
    }
    if (target === null) {
      sttBadge = "";
      return;
    }

    const mySession = sttSession;
    const modelId = pref.sttModel || "turbo";
    sttRunning = true;
    sttUsingAi = true;
    activeSubLabel =
      modelId === "turbo"
        ? "Автосубтитры (Whisper Large Turbo · GPU)"
        : modelId === "small-q5"
          ? "Автосубтитры (Whisper Small Q5)"
          : modelId === "small-ru"
            ? "Автосубтитры (Whisper Small RU)"
            : "Автосубтитры (Whisper AI)";
    if (!parsedCues.length || target === curChunk) {
      sttBadge = "Автосубтитры (AI)…";
    }

    try {
      const isHls =
        !activeStream?.audio && !activeStream?.url && !!activeStream?.hls;
      const cues = await invoke<Cue[]>("stt_transcribe_chunk", {
        streamUrl,
        start: target * chunkLen,
        duration: chunkLen,
        lang: pref.subLang,
        model: modelId,
        isHls,
      });
      if (disposed || mySession !== sttSession) return;
      sttDone.add(target);
      sttErrors = 0;
      mergeCues(cues);
      sttBadge = "";
    } catch (e) {
      if (disposed || mySession !== sttSession) return;
      sttErrors++;
      sttBadge = "";
      if (sttErrors >= 3) {
        notify(String(e) || "Не удалось запустить автосубтитры", true);
      }
    } finally {
      sttRunning = false;
      if (
        !disposed &&
        mySession === sttSession &&
        subsWanted() &&
        pref.autoSubs &&
        !hasNonAiSubtitles() &&
        sttErrors < 3
      ) {
        // Schedule next lookahead chunk smoothly
        window.setTimeout(() => void pumpAutoSubs(), 150);
      }
    }
  }

  function startAutoSubsNow() {
    sttSession++;
    sttUsingAi = true;
    sttDone.clear();
    sttErrors = 0;
    parsedCues = [];
    pref.subs = true;
    pref.autoSubs = true;
    void pumpAutoSubs();
  }

  function kickAutoSubs() {
    sttErrors = 0;
    if (subsWanted() && pref.autoSubs && !hasNonAiSubtitles()) {
      void pumpAutoSubs();
    }
  }

  $effect(() => {
    if (!miniActive) miniVideo = true;
    if (miniActive && pref.miniSubs && pref.autoSubs) untrack(kickAutoSubs);
  });

  // Free subtitles panel state (never opens Windows Explorer automatically!)
  let subsOpen = $state(false);
  let subQuery = $state("");
  let subResults = $state<SubtitleHit[]>([]);
  let subSearching = $state(false);
  let subLoadingId = $state("");
  let activeSubLabel = $state("");

  async function selectBuiltinSub(track: SubTrackOption) {
    const cues = await fetchSubtitles(track.url);
    if (!cues.length) {
      notify("Не удалось загрузить выбранную дорожку", true);
      return;
    }
    sttUsingAi = false;
    sttBadge = "";
    parsedCues = cues;
    activeSubLabel = track.label;
    pref.subs = true;
    refreshCue();
    notify(`Субтитры: ${track.label}`);
  }

  async function searchFreeSubtitles() {
    const q = (subQuery || v.channel || v.title).trim();
    if (!q) return;
    subQuery = q;
    subSearching = true;
    try {
      subResults = await invoke<SubtitleHit[]>("subtitle_search", {
        query: q,
        lang: pref.subLang,
      });
      if (!subResults.length) {
        notify("По этому названию субтитры не найдены — попробуйте уточнить запрос");
      }
    } catch {
      notify("Ошибка поиска субтитров", true);
    } finally {
      subSearching = false;
    }
  }

  async function applyFreeSubtitle(hit: SubtitleHit) {
    subLoadingId = hit.id;
    try {
      const text = await invoke<string>("subtitle_download", { url: hit.url });
      const cues = parseSubtitles(text);
      if (!cues.length) throw new Error("Пустой файл субтитров");
      sttUsingAi = false;
      sttBadge = "";
      parsedCues = cues;
      activeSubLabel = hit.name;
      pref.subs = true;
      refreshCue();
      notify(`Субтитры подключены: ${hit.name}`);
    } catch (e) {
      notify(String(e) || "Не удалось скачать субтитры", true);
    } finally {
      subLoadingId = "";
    }
  }

  function openSubsPanel() {
    subsOpen = !subsOpen;
    if (subsOpen && !subQuery) {
      subQuery = (v.platform === "Аниме" ? v.channel : v.title)
        .replace(/[—–|].*$/, "")
        .trim();
      if (!parsedCues.length && !subResults.length) {
        void searchFreeSubtitles();
      }
    }
  }

  function switchPlayerDub(targetId: string) {
    if (!targetId || targetId === v.id) return;
    if (p2p.status !== "idle") disconnectP2P();
    start = video?.currentTime ?? time;
    v.id = targetId;
    void load();
  }

  function episodeLabel(item: Video, idx: number) {
    const m = /Серия\s+([\d.]+)/i.exec(item.title);
    if (m) return m[1];
    const p = item.id.split("_")[1];
    return p && p.length <= 4 ? p : String(idx + 1);
  }

  // P2P Watch Together UI state
  let p2pOpen = $state(false);
  let p2pMode = $state<"host" | "guest">("host");
  let remoteCodeInput = $state("");
  let chatInput = $state("");
  let acceptingInvite = false;
  let pendingTime: number | undefined;
  let roomWasMuted = false;
  let lastHeartbeat = 0;

  // Scrub bar hover preview & dragging
  let scrubEl: HTMLDivElement = $state(null!);
  let scrubHover = $state(false);
  let scrubDragging = $state(false);
  let hoverPct = $state(0);
  let hoverTime = $state(0);

  let video: HTMLVideoElement = $state(null!);
  let audio: HTMLAudioElement = $state(null!);
  let frame: HTMLDivElement = $state(null!);
  let barEl: HTMLDivElement = $state(null!);
  let hls: Hls | undefined,
    disposed = false,
    hideTimer: number,
    lastPtrX = -1,
    lastPtrY = -1,
    selectActive = false,
    start = 0,
    lastSave = 0,
    ctx: AudioContext | undefined;

  let localFile: HTMLInputElement = $state(null!);
  let vk: { toggle: () => void } | undefined = $state();
  let trackCount = $state(0);
  let avatarBroken = $state(false);

  const queueItems = $derived(
    list?.items ?? (data.episodes?.length ? data.episodes : channelVideos) ?? [],
  );
  const queueTitle = $derived(
    list
      ? `Очередь · ${list.title}`
      : v.platform === "Аниме"
        ? `Серии · ${v.channel || v.title}`
        : `Другие видео · ${v.channel || v.platform}`,
  );
  const currentIdx = $derived(
    queueItems.findIndex((i) => key(i) === key(v)),
  );
  const following = $derived(
    currentIdx >= 0 ? queueItems[currentIdx + 1] : undefined,
  );
  const liked = $derived(db.likes.some((x) => key(v) === key(x)));
  const channelRef = $derived(channelFromVideo(v));
  const subscribed = $derived(isFollowed(channelRef));

  function categoryLabel(cat?: string) {
    switch (cat) {
      case "sponsor":
        return "рекламная интеграция";
      case "selfpromo":
        return "самореклама";
      case "intro":
        return v.platform === "Аниме" ? "опенинг" : "интро";
      case "outro":
        return v.platform === "Аниме" ? "эндинг" : "аутро";
      case "interaction":
        return "напоминание подписаться";
      default:
        return "сегмент";
    }
  }

  function scrubPercent(clientX: number) {
    if (!scrubEl) return 0;
    const rect = scrubEl.getBoundingClientRect();
    return Math.max(0, Math.min(1, (clientX - rect.left) / rect.width));
  }

  function seekTo(sec: number, broadcast = true) {
    if (!video || !Number.isFinite(sec)) return;
    const target = Math.max(0, Math.min(duration || Infinity, sec));
    video.currentTime = target;
    time = target;
    if (split && audio?.readyState) audio.currentTime = target;
    refreshCue();
    if (broadcast && p2p.status === "connected") {
      sendP2P({ type: "seek", time: target });
    }
    if (subsWanted() && pref.autoSubs && !hasNonAiSubtitles()) {
      sttErrors = 0;
      void pumpAutoSubs();
    }
  }

  function onScrubMove(e: PointerEvent) {
    const pct = scrubPercent(e.clientX);
    hoverPct = pct * 100;
    hoverTime = pct * (duration || 0);
    if (scrubDragging && video && duration > 0) {
      seekTo(hoverTime, false);
    }
  }

  function onScrubDown(e: PointerEvent) {
    if (!video || !duration) return;
    scrubDragging = true;
    (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
    onScrubMove(e);
  }

  function onScrubUp(e: PointerEvent) {
    if (!scrubDragging) return;
    scrubDragging = false;
    try {
      (e.currentTarget as HTMLElement).releasePointerCapture(e.pointerId);
    } catch {}
    controls();
    if (p2p.status === "connected") {
      sendP2P({ type: "seek", time: video.currentTime });
    }
  }

  async function addSubtitles() {
    const file = localFile.files?.[0];
    if (!file) return;
    localFile.value = "";
    try {
      if (file.size > 5 * 1024 * 1024) throw Error();
      const text = (await file.text())
        .replace(/^\uFEFF/, "")
        .replace(/\r\n?/g, "\n");
      if (!text.includes("-->")) throw Error();
      parsedCues = parseSubtitles(text);
      const content = text.startsWith("WEBVTT")
        ? text
        : "WEBVTT\n\n" + text.replace(/(\d{2}:\d{2}:\d{2}),(\d{3})/g, "$1.$2");
      if (localSub) URL.revokeObjectURL(localSub);
      localSub = URL.createObjectURL(new Blob([content], { type: "text/vtt" }));
      pref.subs = true;
      refreshCue();
      notify("Субтитры загружены");
    } catch {
      notify("Выберите файл субтитров SRT или VTT до 5 МБ");
    }
  }

  function refreshCue() {
    if (parsedCues.length) {
      ui.cue = cueAt(parsedCues, video?.currentTime ?? time);
      return;
    }
    if (!video) return;
    const tracks = Array.from(video.textTracks).filter(
      (t) =>
        t.label !== "Нет дорожки" &&
        (t.kind === "captions" || t.kind === "subtitles"),
    );
    trackCount = tracks.length;
    const selected =
      tracks.find((t) => t.label === "Файл") ??
      tracks.find((t) => t.language === pref.subLang) ??
      tracks[0];
    for (const t of tracks) {
      if (t.mode !== (selected === t ? "hidden" : "disabled"))
        t.mode = selected === t ? "hidden" : "disabled";
    }
    const cues = Array.from(selected?.activeCues ?? []) as VTTCue[];
    ui.cue = cues
      .map((c) => c.getCueAsHTML?.().textContent ?? c.text)
      .join(" ")
      .trim();
  }

  $effect(() => {
    if (!useVkFallback) {
      ui.playerPaused = paused;
      ui.playerError = !!error;
    }
  });

  function hideControlsNow() {
    clearTimeout(hideTimer);
    if (scrubDragging || selectActive) return;
    visible = false;
    if (barEl?.contains(document.activeElement)) {
      (document.activeElement as HTMLElement).blur();
    }
  }

  function controls() {
    visible = true;
    clearTimeout(hideTimer);
    hideTimer = window.setTimeout(hideControlsNow, 2500);
  }

  function onFramePointerMove(e: PointerEvent) {
    if (selectActive && document.activeElement?.tagName !== "SELECT") {
      selectActive = false;
    }
    if (
      lastPtrX >= 0 &&
      Math.abs(e.clientX - lastPtrX) < 2 &&
      Math.abs(e.clientY - lastPtrY) < 2
    ) {
      return;
    }
    lastPtrX = e.clientX;
    lastPtrY = e.clientY;
    controls();
  }

  function onFramePointerLeave() {
    lastPtrX = -1;
    lastPtrY = -1;
    if (!paused) hideControlsNow();
  }

  function record(done = false) {
    if (!video || (!video.currentTime && !done)) return;
    const i = db.history.findIndex((e) => key(e.video) === key(v));
    if (i >= 0) db.history.splice(i, 1);
    db.history.unshift({
      video: { ...v, duration: duration || v.duration },
      time: Date.now(),
      position: pref.remember && !done ? video.currentTime : 0,
    });
    trimHistory();
  }

  function progress() {
    if (!scrubDragging) time = video.currentTime;
    refreshCue();
    if (subsWanted() && pref.autoSubs && !sttRunning && !hasNonAiSubtitles()) {
      const curIdx = Math.floor(time / sttChunkLen());
      if (!sttDone.has(curIdx) || !sttDone.has(curIdx + 1)) {
        void pumpAutoSubs();
      }
    }
    if (split && !video.seeking && !audio.seeking && audio.readyState >= 2 &&
        Math.abs(time - audio.currentTime) > 0.35) audio.currentTime = time;
    if (time > 0 && Date.now() - lastSave > 4000) {
      record();
      lastSave = Date.now();
    }
    if (p2p.status === "connected" && p2p.role === "host" && !scrubDragging && Date.now() - lastHeartbeat > 2400) {
      lastHeartbeat = Date.now();
      sendP2P({
        type: "heartbeat",
        time: video.currentTime,
        paused: video.paused,
        rate,
      });
    }

    // SponsorBlock & Anime opening/ending skip
    if (!pref.sponsor || !segments.length) {
      ask = null;
      return;
    }
    const seg = segments.find(
      (s) =>
        time >= s.segment[0] &&
        time < s.segment[1] - 0.35 &&
        (!s.category ||
          v.platform === "Аниме" ||
          pref.sponsorTypes.includes(s.category)),
    );
    if (!seg) {
      ask = null;
      return;
    }
    const segId = `${seg.segment[0].toFixed(1)}-${seg.segment[1].toFixed(1)}`;
    const label = categoryLabel(seg.category);
    if (pref.mode === "Спрашивать") {
      ask = { end: seg.segment[1], label };
    } else if (!skippedRanges.has(segId)) {
      skippedRanges.add(segId);
      const from = seg.segment[0];
      seekTo(seg.segment[1], true);
      undoSkip = { from, label };
      clearTimeout(undoTimer);
      undoTimer = window.setTimeout(() => (undoSkip = null), 5500);
    }
  }

  function resume() {
    pauseRequested = false;
    ctx?.resume();
    video?.play().catch(() => {
      paused = true;
    });
  }

  function toggle() {
    if (!video) return;
    const play = video.paused;
    if (play) resume();
    else pause();
    if (p2p.status === "connected")
      sendP2P({type:play ? "play" : "pause", time:video.currentTime});
  }

  function full() {
    if (document.fullscreenElement) void document.exitFullscreen();
    else void frame.requestFullscreen();
  }

  export function shortcut(i: number) {
    if (useVkFallback) {
      if (i === 6) vk?.toggle();
      return;
    }
    controls();
    if (i === 6) toggle();
    if (i === 7) full();
    if (i === 8) muted = !muted;
    if (i === 11 || i === 12)
      pref.volume = Math.max(
        0,
        Math.min(1, pref.volume + (i === 11 ? 0.05 : -0.05)),
      );
    if ([9, 10, 13, 14].includes(i))
      seekTo(
        time + (i === 9 || i === 13 ? -1 : 1) * (i >= 13 ? 10 : pref.skip),
      );
  }

  export function leaveAndPause() {
    if (p2p.status !== "idle") disconnectP2P();
    pause();
  }

  function pause() {
    pauseRequested = true;
    if (useVkFallback) {
      if (!ui.playerPaused) vk?.toggle();
      return;
    }
    video?.pause();
    audio?.pause();
  }

  let HlsCtor: typeof Hls | null = null;
  async function loadHlsLib() {
    if (!HlsCtor) {
      HlsCtor = (await import("hls.js")).default;
    }
    return HlsCtor;
  }

  async function mountHls(hlsUrl: string, seekStart: number) {
    const currentMount = ++mountId;
    const H = await loadHlsLib();
    if (disposed || !video || currentMount !== mountId) return;
    hls?.destroy();
    hls = new H({
      // Fast first-frame startup + resilient buffering on all platforms
      enableWorker: true,
      startFragPrefetch: true,
      maxBufferLength: 35,
      maxMaxBufferLength: 90,
      backBufferLength: 30,
      maxBufferHole: 0.5,
      capLevelToPlayerSize: quality === "Авто",
      capLevelOnFPSDrop: true,
      testBandwidth: false,
      startLevel: quality === "Авто" ? -1 : undefined,
      abrEwmaDefaultEstimate: 3_500_000,
      fragLoadingMaxRetry: 4,
      fragLoadingRetryDelay: 450,
      manifestLoadingMaxRetry: 3,
      startPosition: seekStart > 0 ? seekStart : -1,
    });
    activeStream = { hls: hlsUrl };
    split = false;
    audio?.removeAttribute("src");
    hls.on(H.Events.LEVEL_SWITCHED, () => readAspect());
    hls.on(H.Events.MANIFEST_PARSED, (_, info) => {
      if (!data.hls_levels?.length) {
        heights = [
          ...new Set(info.levels.map((l) => l.height).filter(Boolean)),
        ].sort((a, b) => b - a);
      }
      if (hls && hls.subtitleTracks.length) {
        hls.subtitleDisplay = false;
        hls.subtitleTrack = Math.max(
          0,
          hls.subtitleTracks.findIndex((t) => t.lang === pref.subLang),
        );
      }
      if (!data.hls_levels?.length && quality !== "Авто") applyQuality();
      if (!pauseRequested && !p2p.shared) resume();
      if (subsWanted() && pref.autoSubs && !hasNonAiSubtitles()) {
        void pumpAutoSubs();
      }
    });
    let recoveredAt = 0;
    hls.on(H.Events.ERROR, (_, details) => {
      if (details.fatal && hls && details.type === H.ErrorTypes.MEDIA_ERROR &&
          Date.now() - recoveredAt > 15000) {
        recoveredAt = Date.now();
        hls.recoverMediaError();
        return;
      }
      if (details.fatal) {
        error = "Поток прерван. Попробуйте загрузить видео ещё раз.";
        loading = false;
      }
    });
    hls.loadSource(hlsUrl);
    hls.attachMedia(video);
  }

  function applyQuality() {
    // Separate MP4s and single-level playlists have no adaptive bitrate.
    // Avoid starting 4K/8K in a small window. Manual choices remain unrestricted.
    const viewport = (frame?.clientWidth || 1280) * window.devicePixelRatio;
    const autoHeight = viewport > 1366 ? 1080 : 720;
    const target = parseInt(quality) || autoHeight;
    const height = heights.find((h) => h <= target) ?? heights.at(-1);
    if (data.hls_levels?.length) {
      const level = data.hls_levels.find((l) => l.height === height) ?? data.hls_levels[0];
      if (level) {
        const cur = video?.currentTime || start;
        void mountHls(level.url, cur);
      }
      return;
    }
    if (hls) {
      hls.capLevelToPlayerSize = quality === "Авто";
      hls.nextLevel =
        quality === "Авто"
          ? -1
          : hls.levels.findIndex((l) => l.height === height);
      return;
    }
    const s = data.streams?.find((f) => f.height === height);
    if (!s) return;
    start = video.currentTime || start;
    split = !!s.audio;
    activeStream = { url: s.url, audio: s.audio };
    if (s.audio) {
      if (audio.src !== s.audio) audio.src = s.audio;
    }
    else audio.removeAttribute("src");
    video.src = s.url;
  }

  async function loadSponsorSegments() {
    if (v.platform !== "YouTube") return;
    const cats = pref.sponsorTypes.length ? pref.sponsorTypes : ["sponsor"];
    try {
      const listSegs = await invoke<SkipSegment[]>("sponsor_segments", {
        videoId: v.id,
        categories: cats,
      });
      if (!disposed && Array.isArray(listSegs)) {
        segments = listSegs;
      }
    } catch {}
  }

  async function load() {
    const currentLoad = ++loadId;
    pauseRequested = p2p.shared?.paused ?? false;
    mountId++;
    sttSession++;
    // Parse the local HLS library while the provider resolves the stream.
    void loadHlsLib().catch(() => {});
    loading = true;
    error = "";
    useVkFallback = false;
    activeStream = undefined;
    parsedCues = [];
    sttDone.clear();
    sttUsingAi = false;
    sttBadge = "";
    sttErrors = 0;
    skippedRanges.clear();
    ask = null;
    undoSkip = null;
    hls?.destroy();
    hls = undefined;

    try {
      const result = await invoke<Data>("resolve", {
        platform: v.platform,
        id: v.id,
        codec: pref.codec,
        lang: pref.subLang,
      });
      if (disposed || currentLoad !== loadId) return;
      data = result;
      if (data.resolved_id) v.id = data.resolved_id;
      if (data.title) v.title = data.title;
      if (data.channel) v.channel = data.channel;
      if (data.channel_id) v.channel_id = data.channel_id;
      if (data.channel_url) v.channel_url = data.channel_url;
      if (data.channel_avatar?.startsWith("https://")) {
        v.channel_avatar = data.channel_avatar;
        avatarBroken = false;
      }
      if (data.thumbnail?.startsWith("https://")) v.thumbnail = data.thumbnail;
      if (data.duration && !v.duration) {
        v.duration = data.duration;
        duration = data.duration;
      }

      if (data.episodes?.length) {
        channelFeed[channelKey(channelFromVideo(v))] = data.episodes;
      }

      if (data.skip_segments?.length) {
        segments = data.skip_segments;
      }

      if (data.subtitle) {
        void fetchSubtitles(data.subtitle).then((cues) => {
          if (disposed || currentLoad !== loadId) return;
          if (cues.length) {
            sttUsingAi = false;
            parsedCues = cues;
            activeSubLabel =
              data.subtitles_list?.[0]?.label || `Субтитры (${pref.subLang})`;
            refreshCue();

          } else if (subsWanted() && pref.autoSubs) {
            void pumpAutoSubs();
          }
        });
      }

      if (data.hls_levels?.length) {
        heights = data.hls_levels
          .map((l) => l.height)
          .sort((a, b) => b - a);
        applyQuality();
      } else if (data.hls) {
        await mountHls(data.hls, start);
      } else if (data.streams?.length) {
        heights = data.streams.map((s) => s.height).sort((a, b) => b - a);
        applyQuality();
      } else {
        throw new Error("Не удалось получить видеопоток");
      }
    } catch (e) {
      if (!disposed && currentLoad === loadId) {
        if (v.platform === "VK Видео") {
          if (p2p.role === "guest") {
            disconnectP2P();
            loading = false;
            error = "Для совместного просмотра нужен прямой поток VK Видео.";
            return;
          }
          if (p2p.status !== "idle") disconnectP2P();
          useVkFallback = true;
          loading = false;
          return;
        }
        error = String(e);
        loading = false;
      }
    }
  }

  function ready() {
    readAspect();
    loading = false;
    duration = Number.isFinite(video.duration) ? video.duration : v.duration;
    if (!hls && start > 0 && start < duration - 4) video.currentTime = start;
    start = 0;
    video.playbackRate = audio.playbackRate = rate;
    if (pendingTime !== undefined) {
      seekTo(pendingTime, false);
      pendingTime = undefined;
    }
    if (!pauseRequested) resume();
    if (p2p.status === "connected") broadcastCurrentVideo();
    if (subsWanted() && pref.autoSubs && !hasNonAiSubtitles()) {
      void pumpAutoSubs();
    }
  }

  // Re-run AI subtitles automatically if user changes Whisper model or language
  $effect(() => {
    const keyNow = `${pref.sttModel || "turbo"}|${pref.subLang}`;
    if (lastSttModel && keyNow !== lastSttModel && sttUsingAi && subsWanted() && pref.autoSubs) {
      sttSession++;
      sttDone.clear();
      sttErrors = 0;
      parsedCues = [];
      void pumpAutoSubs();
    }
    lastSttModel = keyNow;
  });

  $effect(() => {
    if (video && audio) {
      audio.volume = video.volume = pref.volume;
      audio.muted = video.muted = muted;
      audio.playbackRate = video.playbackRate = rate;
    }
  });

  // React to SponsorBlock toggle/categories even while watching
  $effect(() => {
    const enabled = pref.sponsor;
    const count = pref.sponsorTypes.length;
    if (enabled && count && v.platform === "YouTube" && !segments.length) {
      void loadSponsorSegments();
    }
  });

  async function copyInvitation() {
    try {
      await navigator.clipboard.writeText(p2p.inviteCode);
      notify("Код скопирован");
    } catch {
      notify("Выделите код и нажмите Ctrl+C", true);
    }
  }

  function broadcastCurrentVideo() {
    if (p2p.status !== "connected") return;
    if (p2p.role === "guest") {
      sendP2P({type:"request"});
    } else if (video && !loading) {
      sendP2P({
        type: "video", video: v, time: video.currentTime,
        paused: video.paused, rate,
      });
    }
  }

  function syncPlayback(at: number, stopped: boolean, speed: number, tolerance: number) {
    rate = speed;
    pauseRequested = stopped;
    if (!video || loading || !video.readyState) {
      pendingTime = at;
      return;
    }
    if (!video.seeking && Math.abs(video.currentTime - at) > tolerance) seekTo(at, false);
    if (stopped && !video.paused) pause();
    else if (!stopped && video.paused) resume();
  }

  onMount(() => {
    const onFs = () => {
      isFull = !!document.fullscreenElement;
      if (barEl?.contains(document.activeElement)) {
        (document.activeElement as HTMLElement).blur();
      }
      controls();
    };
    document.addEventListener("fullscreenchange", onFs);
    const unlistenStt = listen<{ stage: string; percent: number }>(
      "stt-progress",
      ({ payload }) => {
        if (payload.stage === "download") {
          sttBadge = `Загрузка модели автосубтитров… ${payload.percent}%`;
        } else if (payload.stage === "ready") {
          sttBadge = "Распознавание речи…";
        }
      },
    );

    rate = pref.speed;
    quality = pref.quality;
    duration = v.duration;
    start = offset ?? (pref.remember ? position(v) : 0);

    // One room is scoped to the invited video. A change of page ends the
    // session, except for the initial jump to the host's video.
    if (p2p.role === "guest" && p2p.shared) {
      muted = true;
      p2pOpen = true;
      rate = p2p.shared.rate;
      start = p2p.shared.time;
    }
    const unsubP2P = onP2PMessage(
      (msg) => {
        if (disposed || acceptingInvite) return;
        if (msg.type === "request") {
          if (p2p.role === "host") broadcastCurrentVideo();
          return;
        }
        if (msg.type === "video") {
          if (key(msg.video) !== key(v)) {
            acceptingInvite = true;
            pause();
            onRemoteVideo?.($state.snapshot(msg.video), msg.time);
          } else syncPlayback(msg.time, msg.paused, msg.rate, 0.4);
          return;
        }
        if (!video) return;
        if (msg.type === "play" || msg.type === "pause") {
          syncPlayback(msg.time, msg.type === "pause", rate, 0.35);
        } else if (msg.type === "seek") {
          if (loading) pendingTime = msg.time;
          else seekTo(msg.time, false);
        } else if (msg.type === "rate") {
          rate = msg.rate;
        } else if (msg.type === "heartbeat" && !scrubDragging) {
          syncPlayback(msg.time, msg.paused, msg.rate, 1.5);
        }
      },
      () => {
        if (p2p.role === "host") broadcastCurrentVideo();
        else {
          remoteCodeInput = "";
          roomWasMuted = muted;
          muted = true;
          pause();
        }
      },
      () => {
        pause();
        muted = roomWasMuted;
      },
    );

    const media = [video, audio];
    const tracks = video.textTracks;
    tracks.addEventListener("addtrack", refreshCue);
    tracks.addEventListener("removetrack", refreshCue);
    refreshCue();

    if (pref.normalize) {
      ctx = new AudioContext();
      const compressor = ctx.createDynamicsCompressor();
      ctx.createMediaElementSource(video).connect(compressor);
      ctx.createMediaElementSource(audio).connect(compressor);
      compressor.connect(ctx.destination);
    }

    void load();
    controls();

    return () => {
      document.removeEventListener("fullscreenchange", onFs);
      void unlistenStt.then((f) => f());
      unsubP2P();
      disposed = true;
      if (!acceptingInvite && p2p.status !== "idle") disconnectP2P();
      clearTimeout(undoTimer);
      tracks.removeEventListener("addtrack", refreshCue);
      tracks.removeEventListener("removetrack", refreshCue);
      ui.cue = "";
      if (localSub) URL.revokeObjectURL(localSub);
      clearTimeout(hideTimer);
      record(video?.ended);
      hls?.destroy();
      // Svelte may clear bind:this before this cleanup runs.
      for (const element of media) {
        element.pause();
        element.removeAttribute("src");
        element.load();
      }
      ctx?.close();
      invoke("release");
    };
  });

  const progressPct = $derived(
    duration > 0 ? Math.min(100, (time / duration) * 100) : 0,
  );
</script>

<div class="watch" class:mini={miniActive} class:strip-mode={miniActive && !miniVideo}>
  {#if v.platform === "Аниме" && ((data.dub_switches && data.dub_switches.length > 0) || (data.seasons && data.seasons.length > 1))}
    <div class="player-top-bar">
      {#if data.dub_switches && data.dub_switches.length > 0}
        <label class="top-picker">
          <Mic size={15} />
          <span>Озвучка</span>
          <select
            aria-label="Выбор озвучки"
            value={data.dub_switches.find((d) => d.dub === data.active_dub)?.id ?? v.id}
            onchange={(e) => switchPlayerDub(e.currentTarget.value)}
          >
            {#each data.dub_switches as ds (ds.id)}
              <option value={ds.id}>{ds.dub}</option>
            {/each}
          </select>
        </label>
      {/if}
      {#if data.seasons && data.seasons.length > 1}
        <label class="top-picker">
          <span>Сезон</span>
          <select
            aria-label="Выбор сезона"
            value={v.channel_id || v.id.split("_")[0]}
            onchange={(e) => {
              const s = data.seasons?.find((x) => x.id === e.currentTarget.value);
              if (!s) return;
              const isYani = s.id.startsWith("y");
              const url = isYani
                ? `https://site.yummyani.me/catalog/item/${s.id.slice(1)}`
                : `https://aniliberty.top/anime/releases/release/${s.id}`;
              next({
                platform: "Аниме",
                id: `${s.id}_0`,
                url,
                title: s.name,
                channel: s.name,
                channel_id: s.id,
                channel_url: url,
                thumbnail: v.thumbnail,
                duration: 0,
              });
            }}
          >
            {#each data.seasons as s, idx (s.id)}
              <option value={s.id}
                >{idx + 1}. {s.name}{s.year ? ` (${s.year})` : ""}</option
              >
            {/each}
          </select>
        </label>
      {/if}
    </div>
  {/if}

  {#if useVkFallback}
    <VkPlayer
      bind:this={vk}
      {offset}
      {v}
      ended={() => {
        if (pref.next && following) next(following);
      }}
    />
  {:else}
    <div
      class="frame"
      class:hidden={!visible && !paused}
      bind:this={frame}
      role="group"
      onpointermove={onFramePointerMove}
      onpointerleave={onFramePointerLeave}
      style:--aspect={aspect}
      style:--caption={pref.subSize + "px"}
    >
      {#if isFull && v.thumbnail}
        <img class="screen-backdrop" src={v.thumbnail} alt="" />
      {/if}
      <video
        bind:this={video}
        crossorigin="anonymous"
        poster={v.thumbnail}
        onloadedmetadata={ready}
        onloadeddata={readAspect}
        onresize={readAspect}
        ontimeupdate={progress}
        onwaiting={() => audio?.pause()}
        onplay={() => {
          paused = false;
          controls();
        }}
        onplaying={() => {
          if (disposed || !video || !audio || video.paused) return;
          paused = false;
          controls();
          if (split) {
            if (Math.abs(audio.currentTime - video.currentTime) > 0.1)
              audio.currentTime = video.currentTime;
            audio.play().catch(() => notify("Аудиопоток недоступен", true));
          }
        }}
        onpause={() => {
          if (disposed) return;
          paused = true;
          audio.pause();
        }}
        onended={() => {
          record(true);
          if (pref.next && following && p2p.role !== "guest") next(following);
        }}
        onerror={() => {
          if (!disposed && !loading) {
            if (v.platform === "VK Видео" && p2p.role !== "guest") {
              if (p2p.status !== "idle") disconnectP2P();
              useVkFallback = true;
            } else {
              error = "Формат недоступен в WebView2";
            }
          }
        }}
      >
        {#if localSub || data.subtitle}
          {#key localSub || data.subtitle}
            <track
              default
              kind="captions"
              label={localSub ? "Файл" : "Субтитры"}
              src={localSub || data.subtitle}
              srclang={pref.subLang}
              onload={refreshCue}
              oncuechange={refreshCue}
            />
          {/key}
        {:else}
          <track kind="captions" label="Нет дорожки" srclang={pref.subLang} />
        {/if}
      </video>

      {#if ui.cue && pref.subs}
        <div class="caption" class:upper={pref.subPosition === "Сверху"}>
          {ui.cue}
        </div>
      {:else if sttBadge && pref.subs}
        <div class="caption stt-status" class:upper={pref.subPosition === "Сверху"}>
          {sttBadge}
        </div>
      {/if}

      <audio bind:this={audio} preload="auto" crossorigin="anonymous"></audio>

      <button
        class="hit"
        aria-label="Воспроизведение"
        onclick={toggle}
        ondblclick={full}
      ></button>

      {#if loading}
        <div class="message">
          <div class="loader-bar"></div>
          <span>Загружаем поток…</span>
        </div>
      {:else if error}
        <div class="message">
          <span>{error}</span>
          <div class="row">
            <button class="primary" onclick={load}>Повторить</button>
            {#if error.includes("yt-dlp")}
              <button onclick={() => update()}>Обновить yt-dlp</button>
            {/if}
            {#if openAccounts && (error.includes("cookies") || error.includes("Аккаунты") || error.includes("возраст") || error.includes("вход"))}
              <button onclick={openAccounts}>
                <KeyRound size={15} />
                Настроить cookies
              </button>
            {/if}
            <button onclick={() => original(v)}>Открыть в источнике</button>
          </div>
        </div>
      {:else}
        {#if ask}
          <button
            class="skip primary"
            onclick={() => {
              if (ask) seekTo(ask.end, true);
              ask = null;
            }}
          >
            Пропустить ({ask.label})
          </button>
        {/if}
        {#if undoSkip}
          <div class="skip-toast">
            <span>Пропущено: {undoSkip.label}</span>
            <button
              onclick={() => {
                if (undoSkip) seekTo(undoSkip.from, true);
                undoSkip = null;
              }}
            >
              <RotateCcw size={13} />
              Вернуться
            </button>
          </div>
        {/if}
        {#if paused}
          <button class="big primary" title="Смотреть" onclick={toggle}>
            <Play size={22} fill="currentColor" />
          </button>
        {/if}

        <div
          class="bar"
          role="group"
          aria-label="Управление плеером"
          bind:this={barEl}
          onfocusin={controls}
        >
          <div
            class="scrub"
            class:hot={scrubHover || scrubDragging}
            bind:this={scrubEl}
            role="slider"
            tabindex="0"
            aria-label="Позиция воспроизведения"
            aria-valuemin="0"
            aria-valuemax={Math.round(duration)}
            aria-valuenow={Math.round(time)}
            onpointerenter={() => (scrubHover = true)}
            onpointerleave={() => {
              if (!scrubDragging) scrubHover = false;
            }}
            onpointermove={onScrubMove}
            onpointerdown={onScrubDown}
            onpointerup={onScrubUp}
            onpointercancel={onScrubUp}
            onkeydown={(e) => {
              if (e.key === "ArrowLeft") seekTo(time - pref.skip);
              if (e.key === "ArrowRight") seekTo(time + pref.skip);
            }}
          >
            {#if (scrubHover || scrubDragging) && duration > 0}
              <div
                class="scrub-tip"
                style:left={`clamp(26px, ${hoverPct}%, calc(100% - 26px))`}
              >
                {clock(hoverTime)}
              </div>
            {/if}
            <div class="scrub-track">
              <div class="scrub-fill" style:width={`${progressPct}%`}></div>
              {#if pref.sponsor && duration > 0}
                {#each segments as seg}
                  <div
                    class="scrub-seg"
                    class:ad={seg.category === "sponsor" ||
                      seg.category === "selfpromo"}
                    style:left={`${Math.min(100, (seg.segment[0] / duration) * 100)}%`}
                    style:width={`${Math.max(0.6, ((seg.segment[1] - seg.segment[0]) / duration) * 100)}%`}
                  ></div>
                {/each}
              {/if}
            </div>
            <div class="scrub-thumb" style:left={`${progressPct}%`}></div>
          </div>

          <div class="row controls-row">
            <button class="icon" title="Пауза / запуск" onclick={toggle}>
              {#if paused}<Play />{:else}<Pause />{/if}
            </button>
            {#if following}
              <button
                class="icon"
                title="Следующее видео"
                onclick={() => next(following)}><SkipForward /></button
              >
            {/if}
            <button class="icon" title="Звук" onclick={() => (muted = !muted)}>
              {#if muted || pref.volume === 0}<VolumeX />{:else}<Volume2 />{/if}
            </button>
            <input
              class="vol-slider"
              aria-label="Громкость"
              type="range"
              min="0"
              max="1"
              step="0.01"
              bind:value={pref.volume}
              style:--pct={`${(muted ? 0 : pref.volume) * 100}%`}
            />
            <small class="time-readout"
              >{clock(time)} / {clock(duration)}</small
            >
            <div class="spacer"></div>
            <button
              class="icon"
              class:on={pref.subs}
              aria-pressed={pref.subs}
              title={pref.subs ? "Выключить субтитры" : "Включить автосубтитры"}
              onclick={() => {
                pref.subs = !pref.subs;
                refreshCue();
                if (pref.subs && pref.autoSubs && !hasNonAiSubtitles()) {
                  sttErrors = 0;
                  void pumpAutoSubs();
                }
              }}><Subtitles /></button
            >
            <button
              class="icon"
              class:on={subsOpen}
              title="Настройки и поиск субтитров"
              onclick={openSubsPanel}><FilePlus2 /></button
            >
            <input
              type="file"
              hidden
              accept=".srt,.vtt"
              bind:this={localFile}
              onchange={addSubtitles}
            />
            <select
              aria-label="Скорость"
              bind:value={rate}
              onpointerdown={() => {
                selectActive = true;
                controls();
              }}
              onblur={() => {
                selectActive = false;
                controls();
              }}
              onkeydown={(e) => {
                if (e.key === "Escape" || e.key === "Enter") {
                  selectActive = false;
                  e.currentTarget.blur();
                  controls();
                }
              }}
              onchange={(e) => {
                selectActive = false;
                e.currentTarget.blur();
                controls();
                if (p2p.status === "connected") {
                  sendP2P({ type: "rate", rate });
                }
              }}
            >
              {#each [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2] as r}
                <option value={r}>{r}×</option>
              {/each}
            </select>
            <select
              aria-label="Качество"
              bind:value={quality}
              onpointerdown={() => {
                selectActive = true;
                controls();
              }}
              onblur={() => {
                selectActive = false;
                controls();
              }}
              onkeydown={(e) => {
                if (e.key === "Escape" || e.key === "Enter") {
                  selectActive = false;
                  e.currentTarget.blur();
                  controls();
                }
              }}
              onchange={(e) => {
                selectActive = false;
                quality = e.currentTarget.value;
                e.currentTarget.blur();
                controls();
                applyQuality();
              }}
            >
              <option>Авто</option>
              {#each heights as h}
                <option>{h}p</option>
              {/each}
            </select>
            <button class="icon" title="Полный экран" onclick={full}>
              {#if isFull}<Minimize />{:else}<Maximize />{/if}
            </button>
          </div>
        </div>
      {/if}
    </div>
  {/if}

  {#if miniActive}
    <Mini {v} aspect={videoAspect()} {liked} {muted} {duration} {time} {restore} {dismiss}
      bind:videoMode={miniVideo}
      paused={ui.playerPaused} {error} fallback={useVkFallback}
      toggle={() => shortcut(6)} mute={() => shortcut(8)}
      seek={seekTo} previous={previousMini} next={nextMini} />
  {/if}

  {#key v.platform + v.id}
    <div class="meta-block">
      <h2 class="video-title">{v.title}</h2>
      <div class="row details">
        <button
          type="button"
          class="channel-link"
          title="Открыть канал / все серии"
          onclick={(e) => openChannel?.(v, e.ctrlKey)}
          onauxclick={(e) => {
            if (e.button === 1) openChannel?.(v, true);
          }}
        >
          <span class="ch-avatar">
            {#if v.channel_avatar && !avatarBroken}
              <img
                src={v.channel_avatar}
                alt=""
                onerror={() => (avatarBroken = true)}
              />
            {:else}
              {(v.channel || v.platform)[0]?.toUpperCase() || "L"}
            {/if}
          </span>
          <span class="ch-text">
            <b>{v.channel || "Перейти на канал"}</b>
            <small
              >{v.platform} · {v.platform === "Аниме"
                ? "все серии"
                : "все видео"}</small
            >
          </span>
          <ChevronRight size={16} class="ch-arrow" />
        </button>

        <button
          class:subscribed
          title={subscribed ? "Отписаться" : "Подписаться"}
          onclick={() => follow(channelRef)}
        >
          {#if subscribed}
            <UserCheck size={15} />
            В подписках
          {:else}
            <UserPlus size={15} />
            Подписаться
          {/if}
        </button>

        <div class="spacer"></div>

        <button
          class:p2p-active={subsOpen || (pref.subs && parsedCues.length > 0)}
          title="Бесплатные субтитры (YouTube / OpenSubtitles / файл)"
          onclick={openSubsPanel}
        >
          <Subtitles size={16} />
          Субтитры
        </button>

        <button
          class:p2p-active={p2p.status === "connected"}
          title="Совместный просмотр по коду"
          disabled={useVkFallback || !!error}
          onclick={() => (p2pOpen = !p2pOpen)}
        >
          <Users size={16} />
          {#if p2p.status === "connected"}
            P2P · {p2p.rtt || "…"} мс
          {:else}
            Вместе (P2P)
          {/if}
        </button>

        <button class="icon" title="Мини-плеер · Alt+Shift+O" onclick={minimize}>
          <PictureInPicture2 />
        </button>
        <button
          class="icon"
          class:liked
          title="Нравится"
          onclick={() => like(v)}
        >
          <Heart fill={liked ? "currentColor" : "none"} />
        </button>
        <button class="primary" onclick={() => add(v)}>
          <ListPlus size={17} />
          В плейлист
        </button>
        <button onclick={() => original(v)}>
          <ArrowUpRight size={16} />
          Открыть в источнике
        </button>
      </div>

      {#if subsOpen}
        <div class="p2p-panel">
          <div class="p2p-head">
            <div>
              <strong>Субтитры</strong>
              <small>
                {activeSubLabel
                  ? `Активны: ${activeSubLabel}`
                  : "Бесплатный поиск на OpenSubtitles, встроенные дорожки или свой файл"}
              </small>
            </div>
            <div class="row">
              <button
                class:primary={sttUsingAi && pref.subs}
                onclick={startAutoSubsNow}
              >
                Автосубтитры (AI)
              </button>
              {#if parsedCues.length > 0}
                <button
                  onclick={() => {
                    pref.subs = !pref.subs;
                    refreshCue();
                  }}
                >
                  {pref.subs ? "Скрыть" : "Показать"}
                </button>
              {/if}
              <button onclick={() => localFile.click()}>
                <FilePlus2 size={15} />
                Свой файл SRT/VTT
              </button>
            </div>
          </div>

          {#if data.subtitles_list && data.subtitles_list.length}
            <div class="sub-tracks">
              {#each data.subtitles_list as tr (tr.url)}
                <button
                  class="sub-track-btn"
                  class:current={activeSubLabel === tr.label}
                  onclick={() => selectBuiltinSub(tr)}>{tr.label}</button
                >
              {/each}
            </div>
          {/if}

          <form
            class="chat-form"
            onsubmit={(e) => {
              e.preventDefault();
              void searchFreeSubtitles();
            }}
          >
            <input
              bind:value={subQuery}
              placeholder="Название фильма, сериала или аниме для поиска субтитров…"
            />
            <button
              class="primary"
              class:loading={subSearching}
              disabled={subSearching}
              type="submit"
            >
              <span class="btn-label">
                <Search size={15} />
                Найти бесплатно
              </span>
            </button>
          </form>

          {#if subResults.length}
            <div class="sub-results">
              {#each subResults as hit (hit.id)}
                <button
                  class="sub-hit"
                  class:loading={subLoadingId === hit.id}
                  disabled={subLoadingId === hit.id}
                  onclick={() => applyFreeSubtitle(hit)}
                >
                  <span class="btn-label sub-hit-inner">
                    <Download size={14} />
                    <span class="sub-hit-name">{hit.name}</span>
                    <small>{hit.lang} · {hit.format.toUpperCase()}</small>
                  </span>
                </button>
              {/each}
            </div>
          {/if}
        </div>
      {/if}

      {#if p2pOpen}
        <div class="p2p-panel">
          <div class="p2p-head">
            <div>
              <strong>Совместный просмотр</strong>
              <small>Комната для одного видео. Звук каждый настраивает у себя.</small>
            </div>
            {#if p2p.status !== "idle"}
              <button
                class="danger-btn"
                onclick={() => disconnectP2P()}
              >
                <Unplug size={15} />
                {p2p.status === "connected" ? "Отключиться" : "Отменить"}
              </button>
            {/if}
          </div>

          {#if p2p.status === "connected"}
            <div class="p2p-connected-bar">
              <span class="p2p-dot"></span>
              <span>Синхронизация активна · пинг {p2p.rtt || "…"} мс</span>
              <div class="spacer"></div>
              {#if p2p.role === "guest"}
                <button class:primary={muted} onclick={() => { muted = !muted; }}>
                  {#if muted}<VolumeX size={15}/> Включить звук{:else}<Volume2 size={15}/> Выключить звук{/if}
                </button>
              {/if}
              <button onclick={broadcastCurrentVideo}>Синхронизировать</button>
            </div>
            <div class="p2p-chat">
              {#if p2p.messages.length}
                <div class="chat-log">
                  {#each p2p.messages as m (m.id)}
                    <div class="chat-msg {m.from}">
                      <span class="chat-time">{m.time}</span>
                      <span>{m.text}</span>
                    </div>
                  {/each}
                </div>
              {/if}
              <form
                class="chat-form"
                onsubmit={(e) => {
                  e.preventDefault();
                  sendChat(chatInput);
                  chatInput = "";
                }}
              >
                <input
                  bind:value={chatInput}
                  placeholder="Написать в P2P-чат…"
                  maxlength="400"
                />
                <button class="primary" type="submit" disabled={!chatInput.trim()}>
                  <Send size={15} />
                </button>
              </form>
            </div>
          {:else if p2p.status === "waiting"}
            <div class="code-row">
              <input class="invite" readonly aria-label="Код комнаты" value={p2p.inviteCode} onclick={e=>e.currentTarget.select()}/>
              <button class="primary" onclick={copyInvitation}><Copy size={15}/> Копировать код</button>
            </div>
            <small>Отправьте код другу. Он действует 5 минут и только для одного подключения.</small>
          {:else if p2p.status !== "idle"}
            <div class="room-progress" role="status"><span class="p2p-dot"></span>
              {p2p.status === "creating" ? "Создаём комнату…" : "Подключаемся к другу…"}
            </div>
          {:else}
            <div class="p2p-tabs">
              <button class:selected={p2pMode === "host"} onclick={() => { p2pMode = "host"; p2p.error = ""; }}>Создать комнату</button>
              <button class:selected={p2pMode === "guest"} onclick={() => { p2pMode = "guest"; p2p.error = ""; }}>По коду</button>
            </div>
            {#if p2pMode === "host"}
              <div class="p2p-step">
                <button class="primary" disabled={loading} onclick={() => void createRoom()}>
                  <Users size={16}/> Получить код
                </button>
              </div>
            {:else}
              <form class="code-row" onsubmit={(e)=>{e.preventDefault(); void joinRoom(remoteCodeInput);}}>
                <input class="invite" aria-label="Код комнаты" bind:value={remoteCodeInput}
                  autocomplete="off" maxlength="24" placeholder="ABCDE-23456" spellcheck="false"/>
                <button class="primary" disabled={!remoteCodeInput.trim()} type="submit">Подключиться</button>
              </form>
              <small>Откроется видео друга. При входе звук выключен.</small>
            {/if}
            <small>Для соединения используется PeerJS Cloud. Linky не передаёт микрофон и экран.</small>
            {#if p2p.error}
              <small class="p2p-err">{p2p.error}</small>
            {/if}
          {/if}
        </div>
      {/if}

      {#if data.description}
        <p class="description">{data.description}</p>
      {/if}
    </div>
  {/key}

  {#if (data.seasons && data.seasons.length > 1) || queueItems.length > 1}
    <div class="queue">
      {#if data.seasons && data.seasons.length > 1}
        <div class="queue-head">
          <span>Сезоны</span>
          <small>{data.seasons.length}</small>
        </div>
        <div class="season-pills">
          {#each data.seasons as s, idx (s.id)}
            <button
              class="season-pill"
              class:current={s.id === (v.channel_id || v.id.split("_")[0])}
              onclick={() => {
                const isYani = s.id.startsWith("y");
                const url = isYani
                  ? `https://site.yummyani.me/catalog/item/${s.id.slice(1)}`
                  : `https://aniliberty.top/anime/releases/release/${s.id}`;
                next({
                  platform: "Аниме",
                  id: `${s.id}_0`,
                  url,
                  title: s.name,
                  channel: s.name,
                  channel_id: s.id,
                  channel_url: url,
                  thumbnail: v.thumbnail,
                  duration: 0,
                });
              }}
            >
              {idx + 1}. {s.name}{s.year ? ` (${s.year})` : ""}
            </button>
          {/each}
        </div>
      {/if}

      {#if queueItems.length > 1}
        <div class="queue-head">
          <span>{queueTitle}</span>
          <small
            >{currentIdx >= 0
              ? `${currentIdx + 1} / ${queueItems.length}`
              : `${queueItems.length} видео`}</small
          >
        </div>
        {#if v.platform === "Аниме"}
          <div class="ep-grid">
            {#each queueItems as item, idx (key(item))}
              <button
                class="ep-btn"
                class:current={key(item) === key(v)}
                title={item.title}
                onclick={() => next(item)}
              >
                {episodeLabel(item, idx)}
              </button>
            {/each}
          </div>
        {:else}
          <div class="queue-list">
            {#each queueItems as item, idx}
              <button
                class="queue-item"
                class:current={key(item) === key(v)}
                onclick={() => next(item)}
              >
                <span class="q-idx">{idx + 1}</span>
                <span class="q-title">{item.title}</span>
                <small>{item.duration ? clock(item.duration) : item.platform}</small
                >
              </button>
            {/each}
          </div>
        {/if}
      {/if}
    </div>
  {/if}
</div>

<style>
  .watch {
    max-width: 1240px;
    margin: 0 auto;
  }

  .watch.mini {
    position: fixed;
    inset: 0;
    max-width: none;
    overflow: hidden;
    background: #000;
  }
  .mini > :global(*:not(.frame, .vk, .mini-panel)) { display: none; }
  .mini .frame {
    width: 100%; height: 100%; max-height: none;
    aspect-ratio: auto; border-radius: 0;
  }
  .mini .frame video {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .mini .frame > :global(*:not(video, .message)) { display: none; }
  .mini .frame .message { font-size: 12px; }
  .mini :global(.vk) {
    position: absolute;
    inset: 0;
    aspect-ratio: auto;
    max-height: none;
  }
  .mini.strip-mode .frame, .mini.strip-mode :global(.vk) {
    visibility: hidden;
    height: 0; width: 0;
  }

  .player-top-bar {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 10px;
    margin-bottom: 12px;
  }

  .top-picker {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    padding: 4px 6px 4px 12px;
    background: var(--panel);
    border-radius: 9px;
    color: var(--mint);
    font-size: 12px;
    font-weight: 700;
  }

  .top-picker span {
    color: var(--dim);
    font-weight: 600;
  }

  .top-picker select {
    height: 28px;
    background: var(--pop);
    color: var(--text);
    font-size: 13px;
    font-weight: 600;
    max-width: 260px;
  }

  .frame {
    position: relative;
    background: #000000;
    border-radius: 10px;
    overflow: hidden;
    container-type: inline-size;
    width: min(100%, calc(70vh * var(--aspect)));
    aspect-ratio: var(--aspect);
    max-height: 70vh;
    margin: 0 auto;
    display: grid;
    place-items: center;
  }

  .frame:not(:fullscreen) video { object-fit: cover; }

  .screen-backdrop {
    position: absolute;
    inset: -10%;
    width: 120%;
    height: 120%;
    object-fit: cover;
    filter: blur(40px) brightness(0.35);
    pointer-events: none;
  }

  .frame:fullscreen {
    width: 100%;
    height: 100%;
    border-radius: 0;
    max-height: 100vh;
  }

  video,
  .hit {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    background: transparent;
    object-fit: contain;
  }

  .hit:hover,
  .hit:active {
    background: transparent;
    transform: none;
  }

  .caption {
    position: absolute;
    bottom: 6%;
    z-index: 1;
    pointer-events: none;
    max-width: 90%;
    text-align: center;
    white-space: pre-line;
    font-size: var(--caption);
    font-weight: 700;
    background: rgba(11, 11, 11, 0.86);
    color: var(--text);
    padding: 5px 12px;
    border-radius: 6px;
    line-height: 1.35;
  }

  .frame:not(.hidden) .caption:not(.upper) {
    bottom: 88px;
  }

  .caption.upper {
    top: 6%;
    bottom: auto;
  }

  .caption.stt-status {
    font-size: 13px;
    font-weight: 600;
    color: var(--mint);
  }

  .on {
    color: var(--mint);
    background: var(--control);
  }

  .hidden,
  .hidden .hit {
    cursor: none;
  }

  .hidden .bar {
    opacity: 0;
    pointer-events: none;
  }

  .bar {
    z-index: 2;
    position: absolute;
    inset: auto 0 0;
    padding: 28px 16px 12px;
    background: linear-gradient(transparent, rgba(0, 0, 0, 0.88));
    transition: opacity 150ms var(--ease-out);
  }

  .scrub {
    position: relative;
    height: 18px;
    display: flex;
    align-items: center;
    cursor: pointer;
    margin-bottom: 6px;
    touch-action: none;
  }

  .scrub-track {
    position: relative;
    width: 100%;
    height: 4px;
    border-radius: 4px;
    background: rgba(255, 255, 255, 0.22);
    overflow: hidden;
    transform-origin: center;
    transition: transform var(--dur-fast) var(--ease-out);
  }

  .scrub.hot .scrub-track {
    transform: scaleY(1.75);
  }

  .scrub-fill {
    position: relative;
    z-index: 1;
    height: 100%;
    background: var(--mint);
  }

  .scrub-seg {
    position: absolute;
    top: 0;
    bottom: 0;
    z-index: 2;
    background: #67d8b4;
    opacity: 0.85;
    pointer-events: none;
  }

  .scrub-seg.ad {
    background: #e6b85c;
  }

  .scrub-thumb {
    position: absolute;
    width: 12px;
    height: 12px;
    border-radius: 50%;
    background: var(--mint);
    transform: translateX(-50%) scale(0);
    transition: transform var(--dur-fast) var(--ease-out);
    pointer-events: none;
  }

  .scrub.hot .scrub-thumb {
    transform: translateX(-50%) scale(1);
  }

  .scrub-tip {
    position: absolute;
    bottom: 24px;
    transform: translateX(-50%);
    background: var(--pop);
    color: var(--text);
    padding: 3px 8px;
    border-radius: 6px;
    font-size: 12px;
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    pointer-events: none;
    white-space: nowrap;
  }

  .controls-row {
    gap: 6px;
  }

  @container (max-width: 650px) {
    .bar { padding: 28px 8px 8px; }
    .controls-row { gap: 4px; flex-wrap: wrap; justify-content: center; }
    .controls-row .icon { width: 30px; height: 30px; }
    .controls-row select { height: 30px; padding: 0 4px; font-size: 12px; }
    .controls-row .vol-slider { width: 52px; }
    .controls-row .time-readout { margin: 0; font-size: 11px; }
    .frame:not(.hidden) .caption:not(.upper) { bottom: 115px; }
  }

  @container (max-width: 460px) {
    .controls-row .spacer { flex-basis: 100%; height: 0; }
  }

  .vol-slider {
    appearance: none;
    width: 78px;
    height: 4px;
    padding: 0;
    border-radius: 4px;
    background: linear-gradient(
      to right,
      var(--mint) 0%,
      var(--mint) var(--pct, 80%),
      rgba(255, 255, 255, 0.24) var(--pct, 80%),
      rgba(255, 255, 255, 0.24) 100%
    );
    cursor: pointer;
  }

  .vol-slider::-webkit-slider-thumb {
    appearance: none;
    width: 12px;
    height: 12px;
    border-radius: 50%;
    background: var(--mint);
  }

  .time-readout {
    font-size: 12px;
    font-weight: 600;
    color: var(--text);
    font-variant-numeric: tabular-nums;
    margin-left: 6px;
  }

  .big,
  .message,
  .skip,
  .skip-toast {
    position: relative;
    z-index: 2;
  }

  .big {
    height: 52px;
    width: 60px;
    border-radius: 10px;
  }

  .skip,
  .skip-toast {
    position: absolute;
    bottom: 92px;
    right: 16px;
  }

  .skip-toast {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 6px 8px 6px 12px;
    border-radius: 9px;
    background: rgba(25, 25, 25, 0.92);
    font-size: 12px;
    font-weight: 600;
    color: var(--text);
  }

  .skip-toast button {
    height: 26px;
    padding: 0 10px;
    font-size: 12px;
  }

  .message {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 12px;
    padding: 20px 24px;
    border-radius: 12px;
    background: rgba(17, 17, 17, 0.94);
    text-align: center;
    max-width: 88%;
    font-size: 14px;
    color: var(--text);
  }

  .loader-bar {
    width: 48px;
    height: 4px;
    border-radius: 2px;
    background: var(--mint);
    animation: pulse 1s var(--ease-inout) infinite alternate;
  }

  .message .row {
    justify-content: center;
    flex-wrap: wrap;
  }

  .meta-block {
    animation: fadeOnly 200ms var(--ease-out);
  }

  .video-title {
    margin: 20px 0 14px;
    font-family: "Manrope Variable", sans-serif;
    font-size: clamp(20px, 2vw, 24px);
    font-weight: 750;
    letter-spacing: -0.025em;
    line-height: 1.3;
  }

  .details {
    flex-wrap: wrap;
    gap: 10px;
    padding-bottom: 20px;
    border-bottom: 1px solid var(--line);
  }

  .channel-link {
    height: auto;
    padding: 6px 10px 6px 6px;
    border-radius: 10px;
    background: var(--panel);
    gap: 10px;
    text-align: left;
  }

  .channel-link:hover:not(:disabled) {
    background: var(--control);
  }

  .channel-link:hover :global(.ch-arrow) {
    transform: translateX(3px);
    color: var(--mint);
  }

  .ch-avatar {
    width: 34px;
    height: 34px;
    border-radius: 8px;
    overflow: hidden;
    background: #1a2d28;
    color: var(--mint);
    font-family: "Unbounded Variable", sans-serif;
    font-size: 14px;
    font-weight: 700;
    display: grid;
    place-items: center;
    flex: none;
  }

  .ch-avatar img {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }

  .ch-text {
    display: flex;
    flex-direction: column;
    gap: 1px;
    min-width: 0;
  }

  .ch-text b {
    font-size: 14px;
    font-weight: 700;
    color: var(--text);
    line-height: 1.25;
  }

  .ch-text small {
    font-size: 11px;
    color: var(--soft);
    line-height: 1.2;
  }

  .channel-link :global(.ch-arrow) {
    color: var(--muted);
    transition:
      transform var(--dur-fast) var(--ease-out),
      color var(--dur-fast) var(--ease-out);
  }

  .subscribed,
  .p2p-active {
    color: var(--mint);
    background: var(--panel);
  }

  .liked {
    color: var(--mint);
  }

  /* P2P Watch Together panel */
  .p2p-panel {
    margin-top: 16px;
    padding: 18px 20px;
    background: var(--panel);
    border-radius: 12px;
    display: flex;
    flex-direction: column;
    gap: 14px;
  }

  .p2p-head {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 12px;
    flex-wrap: wrap;
  }

  .p2p-head strong {
    display: block;
    font-size: 15px;
    color: var(--text);
    margin-bottom: 2px;
  }

  .p2p-tabs {
    display: inline-flex;
    align-self: flex-start;
    background: var(--base);
    padding: 3px;
    border-radius: 8px;
    gap: 2px;
  }

  .p2p-tabs button {
    height: 30px;
    padding: 0 12px;
    font-size: 13px;
    background: transparent;
    color: var(--dim);
  }

  .p2p-tabs button.selected {
    background: var(--control);
    color: var(--mint);
  }

  .p2p-step {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 10px;
  }

  .code-row {
    display: flex;
    align-items: center;
    gap: 8px;
    width: 100%;
  }

  .code-row input.invite {
    min-width: 0;
    max-width: 260px;
    flex: 1;
    text-transform: uppercase;
    letter-spacing: .12em;
    font-weight: 700;
    color: var(--mint);
    user-select: text;
    font-family: ui-monospace, "Cascadia Mono", Consolas, monospace;
    font-size: 17px;
  }

  .room-progress { display:flex; gap:10px; align-items:center; color:var(--mint); }
  .p2p-connected-bar {
    flex-wrap:wrap;
    display: flex;
    align-items: center;
    gap: 10px;
    font-size: 13px;
    font-weight: 600;
    color: var(--mint);
  }

  .p2p-dot {
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: var(--mint);
  }

  .p2p-chat {
    display: flex;
    flex-direction: column;
    gap: 8px;
  }

  .chat-log {
    max-height: 180px;
    overflow-y: auto;
    display: flex;
    flex-direction: column;
    gap: 6px;
    padding: 10px 12px;
    background: var(--base);
    border-radius: 8px;
  }

  .chat-msg {
    font-size: 13px;
    display: flex;
    gap: 8px;
    line-height: 1.45;
  }

  .chat-msg.me {
    color: var(--mint);
  }

  .chat-msg.peer {
    color: var(--text);
  }

  .chat-msg.system {
    color: var(--muted);
    font-size: 12px;
  }

  .chat-time {
    color: var(--muted);
    font-size: 11px;
    font-variant-numeric: tabular-nums;
    flex: none;
    padding-top: 2px;
  }

  .chat-form {
    display: flex;
    gap: 8px;
  }

  .chat-form input {
    flex: 1;
  }

  .danger-btn {
    background: var(--pop);
    color: #f08a8a;
  }

  .danger-btn:hover:not(:disabled) {
    background: #361d1d;
    color: #ffb3b3;
  }

  .p2p-err {
    color: #f08a8a;
  }

  .description {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
    line-height: 1.65;
    font-size: 14px;
    color: var(--dim);
    max-width: 78ch;
  }

  select {
    width: auto;
    height: 30px;
    padding: 0 10px;
    font-size: 12px;
    background: rgba(25, 25, 25, 0.9);
  }

  .queue {
    margin-top: 28px;
    padding-top: 20px;
    border-top: 1px solid var(--line);
  }

  .queue-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 12px;
    font-size: 13px;
    font-weight: 700;
    color: var(--dim);
  }

  .queue-list {
    display: flex;
    flex-direction: column;
    gap: 4px;
    max-height: 360px;
    overflow-y: auto;
  }

  .queue-item {
    justify-content: flex-start;
    width: 100%;
    height: 40px;
    padding: 0 12px;
    background: transparent;
    color: var(--dim);
    font-weight: 500;
  }

  .queue-item:hover:not(:disabled) {
    background: var(--panel);
    color: var(--text);
  }

  .queue-item.current {
    background: var(--panel);
    color: var(--mint);
    font-weight: 700;
  }

  .q-idx {
    width: 28px;
    text-align: left;
    font-size: 12px;
    color: var(--muted);
    font-variant-numeric: tabular-nums;
  }

  .q-title {
    flex: 1;
    text-align: left;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .season-pills {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-bottom: 20px;
  }

  .season-pill {
    height: 32px;
    padding: 0 12px;
    font-size: 12px;
    background: var(--panel);
    color: var(--dim);
  }

  .season-pill.current {
    background: var(--control);
    color: var(--mint);
    box-shadow: inset 0 0 0 1px var(--mint);
  }

  .ep-grid {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }

  .ep-btn {
    min-width: 44px;
    height: 34px;
    padding: 0 10px;
    background: var(--panel);
    color: var(--dim);
    font-size: 13px;
    font-weight: 650;
    font-variant-numeric: tabular-nums;
  }

  .ep-btn:hover:not(:disabled) {
    background: var(--control);
    color: var(--text);
  }

  .ep-btn.current {
    background: var(--mint);
    color: #0b0b0b;
    font-weight: 750;
  }

  .sub-tracks {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }

  .sub-track-btn {
    height: 30px;
    padding: 0 12px;
    font-size: 12px;
    background: var(--base);
    color: var(--dim);
  }

  .sub-track-btn.current {
    background: var(--control);
    color: var(--mint);
    box-shadow: inset 0 0 0 1px var(--mint);
  }

  .sub-results {
    display: flex;
    flex-direction: column;
    gap: 4px;
    max-height: 210px;
    overflow-y: auto;
  }

  .sub-hit {
    width: 100%;
    justify-content: flex-start;
    height: 36px;
    padding: 0 10px;
    background: var(--base);
    color: var(--text);
  }

  .sub-hit:hover:not(:disabled) {
    background: var(--control);
  }

  .sub-hit-inner {
    width: 100%;
    min-width: 0;
  }

  .sub-hit-name {
    flex: 1;
    text-align: left;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    font-size: 13px;
  }
</style>
