<script lang="ts">
  import { preview } from "./preview";
  import { Play, ListPlus, X } from "@lucide/svelte";
  import { clock, position, type Video } from "./state.svelte";

  let {
    v,
    open,
    add,
    remove,
    openChannel,
    index = 0,
  }: {
    v: Video;
    open: (v: Video, tab?: boolean) => void;
    add: (v: Video) => void;
    remove?: (v: Video) => void;
    openChannel?: (v: Video, tab?: boolean) => void;
    index?: number;
  } = $props();

  let loaded = $state(false);
</script>

<article style:animation-delay={index < 12 ? index * 26 + "ms" : "0ms"}>
  <button
    class="card"
    onclick={(e) => open(v, e.ctrlKey)}
    onauxclick={(e) => {
      if (e.button === 1) open(v, true);
    }}
  >
    <span class="thumb">
      {#if v.thumbnail}
        <img
          class:loaded
          alt=""
          loading={index < 4 ? "eager" : "lazy"}
          fetchpriority={index < 4 ? "high" : "auto"}
          decoding="async"
          use:preview={v}
          src={v.thumbnail}
          onload={() => (loaded = true)}
        />
      {/if}
      <span class="play" aria-hidden="true">
        <Play size={20} fill="currentColor" />
      </span>
      {#if v.duration}
        <small class="dur">{clock(v.duration)}</small>
        {#if position(v) > 2}
          <i
            class="progress-line"
            style:width={Math.min(100, (position(v) / v.duration) * 100) + "%"}
          ></i>
        {/if}
      {/if}
    </span>
    <strong>{v.title}</strong>
  </button>

  <div class="meta">
    <span class="platform-tag">{v.platform}</span>
    {#if v.channel || openChannel}
      <span class="sep">·</span>
      {#if openChannel}
        <button
          type="button"
          class="channel-btn"
          title="Перейти на канал автора"
          onclick={(e) => openChannel(v, e.ctrlKey)}
          onauxclick={(e) => {
            if (e.button === 1) openChannel(v, true);
          }}
        >
          {v.channel || "Канал автора"}
        </button>
      {:else}
        <span class="channel">{v.channel}</span>
      {/if}
    {/if}
  </div>

  <div class="quick">
    <button class="icon" title="В плейлист" onclick={() => add(v)}>
      <ListPlus size={16} />
    </button>
    {#if remove}
      <button class="icon" title="Убрать" onclick={() => remove?.(v)}>
        <X size={16} />
      </button>
    {/if}
  </div>
</article>

<style>
  article {
    min-width: 0;
    position: relative;
    animation: enter 240ms var(--ease-out) backwards;
  }

  .card {
    padding: 0;
    background: none;
    text-align: left;
    display: block;
    width: 100%;
    height: auto;
    white-space: normal;
    border-radius: 8px;
  }

  .card:hover:not(:disabled) {
    background: none;
  }

  .card:active:not(:disabled) {
    transform: none;
  }

  .thumb {
    display: grid;
    place-items: center;
    position: relative;
    aspect-ratio: 16 / 9;
    overflow: hidden;
    border-radius: 8px;
    background: var(--panel);
  }

  img {
    width: 100%;
    height: 100%;
    position: absolute;
    inset: 0;
    object-fit: cover;
    opacity: 0;
    transition:
      opacity 200ms var(--ease-out),
      transform 150ms var(--ease-out),
      filter 150ms var(--ease-out);
  }

  img.loaded {
    opacity: 1;
  }

  article:hover img {
    transform: scale(1.015);
    filter: brightness(1.06);
  }

  .quick,
  .play {
    opacity: 0;
    transition: opacity var(--dur-fast) var(--ease-out);
  }

  .quick {
    position: absolute;
    top: 8px;
    right: 8px;
    display: flex;
    gap: 4px;
  }

  .play {
    position: relative;
    z-index: 1;
    display: grid;
    place-items: center;
    width: 44px;
    height: 38px;
    background: var(--mint);
    color: #0b0b0b;
    border-radius: 8px;
  }

  article:is(:hover, :focus-within) :is(.quick, .play) {
    opacity: 1;
  }

  .quick button {
    width: 32px;
    height: 32px;
    background: rgba(11, 11, 11, 0.86);
    color: var(--text);
    border-radius: 7px;
  }

  .quick button:hover:not(:disabled) {
    background: var(--pop);
    color: var(--mint);
  }

  .dur {
    position: absolute;
    right: 8px;
    bottom: 8px;
    z-index: 1;
    background: rgba(11, 11, 11, 0.86);
    color: var(--text);
    border-radius: 5px;
    padding: 2px 6px;
    font-size: 11px;
    font-weight: 600;
    font-variant-numeric: tabular-nums;
  }

  .progress-line {
    position: absolute;
    height: 3px;
    bottom: 0;
    left: 0;
    z-index: 1;
    background: var(--mint);
  }

  strong {
    display: -webkit-box;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
    font-size: 15px;
    font-weight: 650;
    line-height: 1.36;
    color: var(--text);
    margin: 10px 0 4px;
  }

  .meta {
    display: flex;
    align-items: center;
    gap: 6px;
    color: var(--dim);
    font-size: 12px;
    font-weight: 500;
    min-width: 0;
  }

  .platform-tag {
    color: var(--soft);
    font-weight: 600;
    flex: none;
  }

  .sep {
    color: var(--muted);
    flex: none;
  }

  .channel,
  .channel-btn {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .channel-btn {
    background: transparent;
    color: var(--dim);
    height: auto;
    padding: 1px 0;
    font-size: 12px;
    font-weight: 500;
    justify-content: flex-start;
    flex: 0 1 auto;
    border-radius: 4px;
  }

  .channel-btn:hover:not(:disabled) {
    background: transparent;
    color: var(--mint);
  }

  .channel-btn:active:not(:disabled) {
    transform: none;
  }

  :global(.reduced-motion) article {
    animation: fadeOnly 100ms ease-out !important;
  }

  :global(.reduced-motion) article:hover img {
    transform: none;
  }
</style>
