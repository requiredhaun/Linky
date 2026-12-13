<script lang="ts">
  import { onMount } from "svelte";
  import { invoke } from "@tauri-apps/api/core";
  import { Search, ArrowRight, X, RefreshCw, ChevronDown } from "@lucide/svelte";
  import Card from "./Card.svelte";
  import { key, lookup, type Video } from "./state.svelte";

  let {
    open,
    add,
    openChannel,
  }: {
    open: (v: Video, tab?: boolean) => void;
    add: (v: Video) => void;
    openChannel: (v: Video, tab?: boolean) => void;
  } = $props();

  const categories = [
    { id: "top", label: "Топ рейтинга" },
    { id: "views", label: "Популярные" },
    { id: "ongoing", label: "Онгоинги" },
    { id: "year", label: "Новинки года" },
    { id: "aniliberty", label: "AniLiberty" },
  ] as const;

  let sort = $state<string>("top");
  let query = $state("");
  let activeQuery = $state("");
  let items = $state<Video[]>([]);
  let pageNum = $state(1);
  let hasMore = $state(true);
  let loading = $state(true);
  let loadingMore = $state(false);
  let error = $state("");
  let sentinel = $state<HTMLDivElement | null>(null);
  let runId = 0;

  async function load(p = 1, refresh = false) {
    const run = ++runId;
    if (p === 1) {
      loading = true;
      error = "";
      hasMore = true;
    } else {
      loadingMore = true;
    }
    try {
      const batch = activeQuery
        ? await lookup("Аниме", activeQuery, 24, refresh, false, p)
        : await invoke<Video[]>("anime_catalog", {
            sort,
            page: p,
            count: 24,
          });
      if (run !== runId) return;
      if (p === 1) {
        items = batch;
      } else {
        const seen = new Set(items.map(key));
        const fresh = batch.filter((v) => !seen.has(key(v)));
        if (!fresh.length) {
          hasMore = false;
        } else {
          items = [...items, ...fresh];
        }
      }
      if (!batch.length) hasMore = false;
      pageNum = p;
    } catch (e) {
      if (run === runId) error = String(e);
    } finally {
      if (run === runId) {
        loading = false;
        loadingMore = false;
      }
    }
  }

  function submitSearch(e: SubmitEvent) {
    e.preventDefault();
    activeQuery = query.trim();
    items = [];
    void load(1, true);
  }

  function clearSearch() {
    query = "";
    activeQuery = "";
    items = [];
    void load(1);
  }

  function switchSort(id: string) {
    if (sort === id && !activeQuery) return;
    sort = id;
    activeQuery = "";
    query = "";
    items = [];
    void load(1);
  }

  $effect(() => {
    const el = sentinel;
    if (!el || !hasMore) return;
    const root = el.closest("main");
    const obs = new IntersectionObserver(
      (entries) => {
        if (entries.some((e) => e.isIntersecting) && !loading && !loadingMore) {
          void load(pageNum + 1);
        }
      },
      { root, rootMargin: "700px" },
    );
    obs.observe(el);
    return () => obs.disconnect();
  });

  onMount(() => {
    void load(1);
    return () => {
      runId++;
    };
  });
</script>

<div class="anime-head">
  <span class="eyebrow">YUMMYANIME · ANILIBERTY · KODIK</span>
  <div class="row heading">
    <h1>Каталог <em>Аниме</em></h1>
    <button
      class="icon"
      class:loading={loading && items.length > 0}
      title="Обновить каталог"
      disabled={loading}
      onclick={() => load(1, true)}
    >
      <span class="btn-label"><RefreshCw size={17} /></span>
    </button>
  </div>
</div>

<form class="search" onsubmit={submitSearch}>
  <Search size={18} />
  <input
    bind:value={query}
    placeholder="Поиск среди 10 000+ аниме (рус. или англ.)…"
    aria-label="Поиск аниме"
  />
  {#if query || activeQuery}
    <button
      type="button"
      class="icon"
      title="Сбросить поиск"
      onclick={clearSearch}><X size={16} /></button
    >
  {/if}
  <button class="primary" aria-label="Найти аниме">
    <ArrowRight size={18} />
  </button>
</form>

<div class="row filters">
  {#each categories as c}
    <button
      class:primary={!activeQuery && sort === c.id}
      onclick={() => switchSort(c.id)}>{c.label}</button
    >
  {/each}
</div>

{#if error}
  <div class="notice-bar">
    <span>{error}</span>
    <button class="primary" onclick={() => load(1, true)}>Повторить</button>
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
{:else if items.length}
  <div class="grid">
    {#each items as v, i (key(v))}
      <div>
        <Card {v} index={i} {open} {add} {openChannel} />
      </div>
    {/each}
  </div>

  {#if loadingMore}
    <div class="grid">
      {#each Array(4) as _}
        <div class="skeleton-card">
          <div class="skeleton"></div>
          <div class="skeleton-line"></div>
          <div class="skeleton-line short"></div>
        </div>
      {/each}
    </div>
  {/if}

  {#if hasMore}
    <div class="more-wrap" bind:this={sentinel}>
      <button
        class:loading={loadingMore}
        disabled={loadingMore}
        onclick={() => load(pageNum + 1)}
      >
        <span class="btn-label">
          <ChevronDown size={16} />
          Загрузить ещё ({items.length})
        </span>
      </button>
    </div>
  {/if}
{:else if !error}
  <div class="empty-state">
    <p>
      {activeQuery
        ? `По запросу «${activeQuery}» аниме не найдено.`
        : "Каталог временно недоступен."}
    </p>
  </div>
{/if}

<style>
  .anime-head {
    margin-bottom: 18px;
  }
  .eyebrow {
    display: inline-block;
    font-size: 11px;
    font-weight: 700;
    letter-spacing: 0.14em;
    color: var(--muted);
    margin-bottom: 6px;
  }
  .more-wrap {
    margin-top: -16px;
    margin-bottom: 24px;
  }
</style>
