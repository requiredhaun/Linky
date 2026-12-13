<script lang="ts">
  import { onMount } from "svelte";
  import {
    UserPlus,
    UserCheck,
    ArrowUpRight,
    RefreshCw,
    Play,
    Search,
    X,
    KeyRound,
    ChevronDown,
    Mic,
  } from "@lucide/svelte";
  import Card from "./Card.svelte";
  import {
    db,
    key,
    position,
    channelKey,
    channelFeed,
    fetchChannel,
    follow,
    isFollowed,
    openExternal,
    type ChannelRef,
    type ChannelData,
    type SeasonInfo,
    type Video,
  } from "./state.svelte";

  let {
    channel,
    open,
    add,
    openAccounts,
  }: {
    channel: ChannelRef;
    open: (v: Video, tab?: boolean) => void;
    add: (v: Video) => void;
    openAccounts: () => void;
  } = $props();

  let info = $state<ChannelData | null>(null);
  let items = $state<Video[]>([]);
  let pageNum = $state(1);
  let tab = $state("videos");
  let loading = $state(true);
  let loadingMore = $state(false);
  let error = $state("");
  let filterText = $state("");
  let descExpanded = $state(false);
  let avatarBroken = $state(false);
  let activeSeasonId = $state("");
  let moreSentinel = $state<HTMLDivElement | null>(null);
  let runId = 0;

  const resolvedRef = $derived<ChannelRef>({
    platform: info?.platform || channel.platform,
    id: activeSeasonId || info?.id || channel.id,
    name: info?.name || channel.name,
    url: info?.url || channel.url || "",
    avatar: info?.avatar || channel.avatar || "",
    videoId: channel.videoId,
  });

  const isAnime = $derived(resolvedRef.platform === "Аниме");
  const followed = $derived(isFollowed(resolvedRef));
  const seasons = $derived(info?.seasons ?? []);
  const dubs = $derived(info?.dubs ?? []);
  const activeDub = $derived(info?.active_dub || "");

  const resumeItem = $derived.by(() => {
    if (!items.length) return null;
    for (const h of db.history) {
      const found = items.find((v) => key(v) === key(h.video));
      if (found) return found;
    }
    return null;
  });

  const tabs = $derived.by(() => {
    if (resolvedRef.platform === "YouTube") {
      return [
        { id: "videos", label: "Видео" },
        { id: "streams", label: "Эфиры" },
        { id: "shorts", label: "Shorts" },
      ];
    }
    if (resolvedRef.platform === "Rutube") {
      return [
        { id: "videos", label: "Свежие" },
        { id: "popular", label: "Популярные" },
      ];
    }
    return [];
  });

  const visibleItems = $derived.by(() => {
    const q = filterText.trim().toLowerCase();
    if (!q) return items;
    return items.filter(
      (v) =>
        v.title.toLowerCase().includes(q) ||
        v.id.toLowerCase().includes("_" + q),
    );
  });

  function episodeNumber(v: Video, idx: number) {
    const m = /Серия\s+([\d.]+)/i.exec(v.title);
    if (m) return m[1];
    const part = v.id.split("_")[1];
    if (part && part !== "0" && part.length <= 4) return part;
    return String(idx + 1);
  }

  function formatCount(
    n: number | null | undefined,
    one: string,
    few: string,
    many: string,
  ) {
    if (n == null || n < 0) return "";
    if (n >= 1_000_000)
      return `${(n / 1_000_000).toFixed(1).replace(/\.0$/, "")} млн ${many}`;
    if (n >= 10_000) return `${Math.round(n / 1000)} тыс. ${many}`;
    if (n >= 1_000)
      return `${(n / 1000).toFixed(1).replace(/\.0$/, "")} тыс. ${many}`;
    const m10 = n % 10;
    const m100 = n % 100;
    const word =
      m10 === 1 && m100 !== 11
        ? one
        : m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)
          ? few
          : many;
    return `${n} ${word}`;
  }

  function syncSubscription(data: ChannelData) {
    const k = channelKey({
      platform: data.platform,
      id: data.id,
      url: data.url,
      name: data.name,
    });
    const idx = db.channels.findIndex((c) => channelKey(c) === k);
    if (idx >= 0) {
      db.channels[idx] = {
        ...db.channels[idx],
        id: data.id || db.channels[idx].id,
        name: data.name || db.channels[idx].name,
        url: data.url || db.channels[idx].url,
        avatar: data.avatar || db.channels[idx].avatar,
      };
    }
  }

  async function loadPage(p = 1, refresh = false, overrideId?: string) {
    const run = ++runId;
    const targetId = overrideId ?? activeSeasonId ?? info?.id ?? channel.id ?? "";
    const snapshot: ChannelRef = {
      platform: info?.platform || channel.platform,
      id: targetId,
      name: overrideId ? "" : info?.name || channel.name || "",
      url: overrideId ? "" : info?.url || channel.url || "",
      avatar: overrideId ? "" : info?.avatar || channel.avatar || "",
      videoId: overrideId ? "" : channel.videoId,
    };
    const activeTab = tab;

    if (p === 1) {
      loading = true;
      error = "";
    } else {
      loadingMore = true;
    }

    try {
      const data = await fetchChannel(snapshot, p, activeTab, refresh);
      if (run !== runId) return;
      if (p === 1) {
        info = data;
        items = data.videos;
        activeSeasonId = data.id || targetId;
        avatarBroken = false;
        if (data.id && channel.id !== data.id) channel.id = data.id;
        if (data.name && channel.name !== data.name) channel.name = data.name;
        if (data.url && channel.url !== data.url) channel.url = data.url;
        if (data.avatar && channel.avatar !== data.avatar)
          channel.avatar = data.avatar;
        syncSubscription(data);
      } else {
        const seen = new Set(items.map(key));
        const fresh = data.videos.filter((v) => !seen.has(key(v)));
        items = [...items, ...fresh];
        info = { ...data, videos: items };
      }
      pageNum = p;
      channelFeed[
        channelKey({
          platform: data.platform || snapshot.platform,
          id: data.id || snapshot.id,
          url: data.url || snapshot.url,
          name: data.name || snapshot.name,
        })
      ] = items;
    } catch (e) {
      if (run === runId) {
        error = String(e);
      }
    } finally {
      if (run === runId) {
        loading = false;
        loadingMore = false;
      }
    }
  }

  function switchTab(nextTab: string) {
    if (tab === nextTab) return;
    tab = nextTab;
    items = [];
    void loadPage(1);
  }

  function switchSeason(s: SeasonInfo) {
    if (s.id === activeSeasonId && !loading) return;
    activeSeasonId = s.id;
    tab = "videos";
    filterText = "";
    items = [];
    void loadPage(1, false, s.id);
  }

  function switchDub(dub: string) {
    if (dub === activeDub && !loading) return;
    tab = dub;
    items = [];
    void loadPage(1);
  }

  $effect(() => {
    const el = moreSentinel;
    if (!el || !info?.has_more || filterText.trim()) return;
    const root = el.closest("main");
    const obs = new IntersectionObserver(
      (entries) => {
        if (
          entries.some((e) => e.isIntersecting) &&
          !loading &&
          !loadingMore &&
          info?.has_more
        ) {
          void loadPage(pageNum + 1);
        }
      },
      { root, rootMargin: "500px" },
    );
    obs.observe(el);
    return () => obs.disconnect();
  });

  onMount(() => {
    activeSeasonId = channel.id || "";
    void loadPage(1);
    return () => {
      runId++;
    };
  });
</script>

<div class="channel-page">
  {#if isAnime && (dubs.length > 0 || seasons.length > 1)}
    <div class="anime-top-bar">
      {#if dubs.length > 0}
        <label class="dub-picker">
          <Mic size={15} />
          <span>Озвучка</span>
          <select
            aria-label="Выбор озвучки"
            value={activeDub}
            onchange={(e) => switchDub(e.currentTarget.value)}
          >
            {#each dubs as d (d)}
              <option value={d}>{d}</option>
            {/each}
          </select>
        </label>
      {/if}
      {#if seasons.length > 1}
        <label class="dub-picker">
          <span>Сезон</span>
          <select
            aria-label="Выбор сезона"
            value={activeSeasonId}
            onchange={(e) => {
              const target = seasons.find((s) => s.id === e.currentTarget.value);
              if (target) switchSeason(target);
            }}
          >
            {#each seasons as s, idx (s.id)}
              <option value={s.id}
                >{idx + 1}. {s.name}{s.year ? ` (${s.year})` : ""}</option
              >
            {/each}
          </select>
        </label>
      {/if}
    </div>
  {/if}

  <div class="channel-header">
    <div class="avatar-box" class:poster={isAnime}>
      {#if resolvedRef.avatar && !avatarBroken}
        <img
          src={resolvedRef.avatar}
          alt={resolvedRef.name}
          onerror={() => (avatarBroken = true)}
        />
      {:else}
        <span class="monogram"
          >{(resolvedRef.name || resolvedRef.platform)[0]?.toUpperCase() ||
            "L"}</span
        >
      {/if}
    </div>

    <div class="channel-meta">
      <span class="eyebrow"
        >{isAnime ? "Аниме · выбор сезона и серии" : resolvedRef.platform}</span
      >
      <h1>{resolvedRef.name || "Канал"}</h1>

      <div class="stats">
        {#if info?.subscribers != null}
          <span
            >{formatCount(
              info.subscribers,
              isAnime ? "в избранном" : "подписчик",
              isAnime ? "в избранном" : "подписчика",
              isAnime ? "в избранном" : "подписчиков",
            )}</span
          >
        {/if}
        {#if info?.total_videos != null}
          <span
            >{formatCount(
              info.total_videos,
              isAnime ? "серия" : "видео",
              isAnime ? "серии" : "видео",
              isAnime ? "серий" : "видео",
            )}</span
          >
        {:else if items.length}
          <span>Загружено: {items.length}</span>
        {/if}
        {#if seasons.length > 1}
          <span>{formatCount(seasons.length, "сезон", "сезона", "сезонов")}</span>
        {/if}
      </div>

      {#if info?.description}
        <p class="bio" class:expanded={descExpanded}>{info.description}</p>
        {#if info.description.length > 160}
          <button
            class="bio-toggle"
            onclick={() => (descExpanded = !descExpanded)}
          >
            {descExpanded ? "Свернуть описание" : "Показать полностью"}
          </button>
        {/if}
      {/if}

      <div class="row header-actions">
        {#if resumeItem}
          <button class="primary" onclick={() => open(resumeItem)}>
            <Play size={15} fill="currentColor" />
            Продолжить · серия {episodeNumber(resumeItem, 0)}
          </button>
        {:else if visibleItems.length}
          <button class="primary" onclick={() => open(visibleItems[0])}>
            <Play size={15} fill="currentColor" />
            {isAnime ? "Смотреть с 1 серии" : "Смотреть с первого"}
          </button>
        {/if}

        <button
          class:subscribed={followed}
          onclick={() => follow(resolvedRef)}
        >
          {#if followed}
            <UserCheck size={16} />
            В подписках
          {:else}
            <UserPlus size={16} />
            Подписаться
          {/if}
        </button>

        {#if resolvedRef.url}
          <button onclick={() => openExternal(resolvedRef.url!)}>
            <ArrowUpRight size={16} />
            Открыть на платформе
          </button>
        {/if}

        <button
          class="icon"
          class:loading={loading && items.length > 0}
          title="Обновить"
          disabled={loading}
          onclick={() => loadPage(1, true)}
        >
          <span class="btn-label"><RefreshCw size={16} /></span>
        </button>
      </div>
    </div>
  </div>

  <!-- Season selector for anime franchises -->
  {#if seasons.length > 1}
    <div class="seasons-block">
      <div class="block-label">Выбор сезона</div>
      <div class="seasons-row">
        {#each seasons as s, idx (s.id)}
          <button
            class="season-btn"
            class:active={s.id === activeSeasonId}
            onclick={() => switchSeason(s)}
          >
            <span class="s-num">{idx + 1}</span>
            <span class="s-body">
              <b>{s.name}</b>
              <small>
                {[
                  s.year ? String(s.year) : "",
                  s.kind,
                  s.episodes ? `${s.episodes} сер.` : "",
                ]
                  .filter(Boolean)
                  .join(" · ")}
              </small>
            </span>
          </button>
        {/each}
      </div>
    </div>
  {/if}

  <div class="channel-toolbar">
    {#if tabs.length}
      <div class="segmented" role="tablist" aria-label="Раздел канала">
        {#each tabs as t}
          <button
            type="button"
            role="tab"
            aria-selected={tab === t.id}
            class:selected={tab === t.id}
            onclick={() => switchTab(t.id)}>{t.label}</button
          >
        {/each}
      </div>
    {:else if isAnime}
      <div class="block-label inline">
        Выбор серии {#if items.length}· {items.length}{/if}
      </div>
    {/if}

    <div class="channel-search">
      <Search size={16} />
      <input
        bind:value={filterText}
        placeholder={isAnime
          ? "Номер серии или название…"
          : "Найти серию или видео на канале…"}
        aria-label="Фильтр видео на канале"
      />
      {#if filterText}
        <button
          type="button"
          class="icon"
          title="Очистить фильтр"
          onclick={() => (filterText = "")}><X size={14} /></button
        >
      {/if}
    </div>
  </div>

  <!-- Quick episode number grid for Anime -->
  {#if isAnime && visibleItems.length > 1 && !loading}
    <div class="episode-pills" role="list" aria-label="Быстрый выбор серии">
      {#each visibleItems as ep, idx (key(ep))}
        {@const prog = ep.duration ? Math.min(100, (position(ep) / ep.duration) * 100) : 0}
        <button
          class="ep-pill"
          class:watched={prog > 4}
          title={ep.title}
          onclick={(e) => open(ep, e.ctrlKey)}
          onauxclick={(e) => {
            if (e.button === 1) open(ep, true);
          }}
        >
          {episodeNumber(ep, idx)}
          {#if prog > 4}
            <i style:width={`${prog}%`}></i>
          {/if}
        </button>
      {/each}
    </div>
  {/if}

  {#if error}
    <div class="notice-bar">
      <span>{error}</span>
      <div class="row">
        {#if error.includes("cookies") || error.includes("Аккаунты") || error.includes("вход")}
          <button onclick={openAccounts}>
            <KeyRound size={14} />
            Настроить cookies
          </button>
        {/if}
        <button class="primary" onclick={() => loadPage(1, true)}
          >Повторить</button
        >
        {#if resolvedRef.url}
          <button onclick={() => openExternal(resolvedRef.url!)}
            >Открыть на сайте</button
          >
        {/if}
      </div>
    </div>
  {/if}

  {#if loading && !items.length}
    <div class="grid">
      {#each Array(8) as _}
        <div class="skeleton-card">
          <div class="skeleton"></div>
          <div class="skeleton-line"></div>
          <div class="skeleton-line short"></div>
        </div>
      {/each}
    </div>
  {:else if visibleItems.length}
    <div class="grid">
      {#each visibleItems as v, i (key(v))}
        <div>
          <Card {v} index={i} {open} {add} />
        </div>
      {/each}
    </div>

    {#if info?.has_more && !filterText.trim()}
      <div class="more-wrap" bind:this={moreSentinel}>
        <button
          class="load-more"
          class:loading={loadingMore}
          disabled={loadingMore}
          onclick={() => loadPage(pageNum + 1)}
        >
          <span class="btn-label">
            <ChevronDown size={16} />
            Загрузить ещё видео
          </span>
        </button>
      </div>
    {/if}
  {:else if !error}
    <div class="empty-state">
      <p>
        {filterText.trim()
          ? `По запросу «${filterText.trim()}» среди загруженных видео ничего не найдено.`
          : "Пока нет доступных видео."}
      </p>
      {#if filterText.trim() && info?.has_more}
        <button onclick={() => loadPage(pageNum + 1)}>
          Загрузить ещё видео с канала
        </button>
      {/if}
    </div>
  {/if}
</div>

<style>
  .channel-page {
    display: flex;
    flex-direction: column;
  }

  .anime-top-bar {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 10px;
    margin-bottom: 18px;
  }

  .dub-picker {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    padding: 4px 6px 4px 12px;
    background: var(--panel);
    border-radius: 10px;
    color: var(--mint);
    font-size: 12px;
    font-weight: 700;
  }

  .dub-picker span {
    color: var(--dim);
    font-weight: 600;
  }

  .dub-picker select {
    height: 30px;
    background: var(--pop);
    color: var(--text);
    font-size: 13px;
    font-weight: 600;
    max-width: 280px;
  }

  .channel-header {
    display: flex;
    align-items: flex-start;
    gap: 24px;
    padding-bottom: 28px;
    margin-bottom: 24px;
    border-bottom: 1px solid var(--line);
  }

  .avatar-box {
    width: 84px;
    height: 84px;
    flex: none;
    border-radius: 16px;
    overflow: hidden;
    background: radial-gradient(ellipse at 70% 20%, #244038, #111816);
    display: grid;
    place-items: center;
    position: relative;
  }

  .avatar-box.poster {
    width: 118px;
    height: 168px;
    border-radius: 12px;
  }

  .avatar-box img {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }

  .monogram {
    font-family: "Unbounded Variable", sans-serif;
    font-size: 32px;
    font-weight: 800;
    color: var(--mint);
  }

  .channel-meta {
    flex: 1;
    min-width: 0;
  }

  .eyebrow {
    display: inline-block;
    font-size: 11px;
    font-weight: 700;
    letter-spacing: 0.14em;
    text-transform: uppercase;
    color: var(--soft);
    margin-bottom: 6px;
  }

  h1 {
    margin: 0 0 8px;
    font-size: clamp(28px, 3.2vw, 44px);
    line-height: 1.1;
  }

  .stats {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 14px;
    font-size: 13px;
    font-weight: 600;
    color: var(--dim);
    margin-bottom: 12px;
  }

  .bio {
    margin: 0 0 6px;
    font-size: 13px;
    color: var(--dim);
    max-width: 72ch;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
    white-space: pre-line;
  }

  .bio.expanded {
    display: block;
    -webkit-line-clamp: unset;
    line-clamp: unset;
  }

  .bio-toggle {
    background: transparent;
    color: var(--soft);
    height: auto;
    padding: 2px 0;
    font-size: 12px;
    margin-bottom: 12px;
  }

  .bio-toggle:hover:not(:disabled) {
    background: transparent;
    color: var(--mint);
  }

  .header-actions {
    margin-top: 14px;
    flex-wrap: wrap;
    gap: 10px;
  }

  .subscribed {
    background: var(--control);
    color: var(--mint);
  }

  .block-label {
    font-size: 11px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.12em;
    color: var(--muted);
    margin-bottom: 10px;
  }

  .block-label.inline {
    margin-bottom: 0;
  }

  .seasons-block {
    margin-bottom: 24px;
  }

  .seasons-row {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(230px, 1fr));
    gap: 10px;
  }

  .season-btn {
    height: auto;
    padding: 10px 12px;
    background: var(--panel);
    border-radius: 10px;
    justify-content: flex-start;
    text-align: left;
    gap: 12px;
    white-space: normal;
  }

  .season-btn:hover:not(:disabled) {
    background: var(--control);
  }

  .season-btn.active {
    background: var(--control);
    box-shadow: inset 0 0 0 1.5px var(--mint);
  }

  .s-num {
    width: 28px;
    height: 28px;
    flex: none;
    border-radius: 7px;
    background: var(--base);
    color: var(--dim);
    font-size: 12px;
    font-weight: 700;
    display: grid;
    place-items: center;
  }

  .season-btn.active .s-num {
    background: var(--mint);
    color: #0b0b0b;
  }

  .s-body {
    display: flex;
    flex-direction: column;
    gap: 2px;
    min-width: 0;
  }

  .s-body b {
    font-size: 13px;
    font-weight: 700;
    color: var(--text);
    display: -webkit-box;
    -webkit-line-clamp: 1;
    line-clamp: 1;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }

  .s-body small {
    font-size: 11px;
    color: var(--dim);
  }

  .episode-pills {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
    margin-bottom: 24px;
  }

  .ep-pill {
    position: relative;
    overflow: hidden;
    min-width: 44px;
    height: 34px;
    padding: 0 10px;
    background: var(--panel);
    color: var(--text);
    font-size: 13px;
    font-weight: 650;
    font-variant-numeric: tabular-nums;
    border-radius: 8px;
  }

  .ep-pill:hover:not(:disabled) {
    background: var(--mint);
    color: #0b0b0b;
  }

  .ep-pill.watched {
    color: var(--mint);
  }

  .ep-pill i {
    position: absolute;
    left: 0;
    bottom: 0;
    height: 2.5px;
    background: var(--mint);
  }

  .channel-toolbar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    flex-wrap: wrap;
    margin-bottom: 18px;
  }

  .segmented {
    display: inline-flex;
    align-items: center;
    background: var(--panel);
    padding: 3px;
    border-radius: 9px;
    gap: 2px;
  }

  .segmented button {
    height: 30px;
    padding: 0 12px;
    font-size: 13px;
    font-weight: 600;
    border-radius: 7px;
    background: transparent;
    color: var(--dim);
  }

  .segmented button:hover:not(:disabled) {
    background: var(--pop);
    color: var(--text);
  }

  .segmented button.selected {
    background: var(--control);
    color: var(--mint);
  }

  .channel-search {
    display: flex;
    align-items: center;
    gap: 8px;
    background: var(--pop);
    border-radius: 9px;
    padding: 0 6px 0 12px;
    height: 36px;
    width: min(100%, 340px);
    color: var(--muted);
    transition: box-shadow var(--dur-fast) var(--ease-out);
  }

  .channel-search:focus-within {
    box-shadow: inset 0 0 0 1.5px var(--mint);
    color: var(--text);
  }

  .channel-search input {
    background: transparent;
    box-shadow: none !important;
    outline: none;
    height: 100%;
    padding: 0;
    flex: 1;
    font-size: 13px;
    color: var(--text);
  }

  .channel-search .icon {
    width: 26px;
    height: 26px;
  }

  .more-wrap {
    display: flex;
    justify-content: flex-start;
    margin-top: -16px;
    margin-bottom: 24px;
  }

  .load-more {
    min-width: 200px;
  }

  @container (max-width: 720px) {
    .channel-header {
      flex-direction: column;
      gap: 16px;
    }
    .avatar-box {
      width: 68px;
      height: 68px;
    }
    .avatar-box.poster {
      width: 96px;
      height: 136px;
    }
    .channel-search {
      width: 100%;
    }
  }
</style>
