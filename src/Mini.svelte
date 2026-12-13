<script lang="ts">
  import { invoke } from "@tauri-apps/api/core";
  import { db, ui, like, notify, type Video } from "./state.svelte";
  import {
    Heart,
    Pause,
    Play,
    SkipBack,
    SkipForward,
    Subtitles,
    Maximize2,
    PictureInPicture2,
    Minimize2,
    Volume2,
    VolumeX,
    X,
  } from "@lucide/svelte";
  import logo from "../Linky.png";

  let {
    v,
    paused,
    muted,
    liked,
    time,
    duration,
    error,
    fallback,
    toggle,
    mute,
    seek,
    previous,
    next,
    restore,
    dismiss,
    aspect,
    videoMode = $bindable(true),
  }: {
    v: Video;
    paused: boolean;
    muted: boolean;
    liked: boolean;
    time: number;
    duration: number;
    error: string;
    fallback: boolean;
    toggle: () => void;
    mute: () => void;
    seek: (time: number) => void;
    previous?: () => void;
    next?: () => void;
    restore: () => void;
    dismiss: () => void;
    aspect: number;
    videoMode: boolean;
  } = $props();

  const pref = $derived(db.prefs);
  const top = $derived(pref.miniSubPosition === "Сверху");
  const pct = $derived(
    duration > 0 ? Math.min(100, (100 * time) / duration) : 0,
  );
  const edges = [
    "North",
    "South",
    "West",
    "East",
    "NorthWest",
    "NorthEast",
    "SouthWest",
    "SouthEast",
  ];
  let origin: [number, number] | undefined;
  let dragged = false;

  function dragStart(e: PointerEvent) {
    if (e.button !== 0) return;
    origin = [e.screenX, e.screenY];
    dragged = false;
    (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
  }
  function dragMove(e: PointerEvent) {
    if (
      !origin ||
      !(e.buttons & 1) ||
      Math.hypot(e.screenX - origin[0], e.screenY - origin[1]) < 4
    )
      return;
    origin = undefined;
    dragged = true;
    (e.currentTarget as HTMLElement).releasePointerCapture(e.pointerId);
    void invoke("plugin:window|start_dragging", { label: "mini" }).catch(() =>
      notify("Не удалось переместить окно", true),
    );
  }
  function resize(e: PointerEvent, direction: string) {
    if (e.button !== 0) return;
    e.preventDefault();
    void invoke("plugin:window|start_resize_dragging", {
      label: "mini",
      value: direction,
    }).catch(() => notify("Не удалось изменить размер окна", true));
  }
  async function toggleMode() {
    try {
      await invoke("mini_window", {
        action: "resize",
        corner: pref.miniCorner,
        videoMode: !videoMode,
        aspect,
      });
      videoMode = !videoMode;
    } catch {
      notify("Не удалось переключить вид плеера", true);
    }
  }
</script>

<section
  class="mini-panel"
  class:video-mode={videoMode}
  class:top
  class:fallback
  role="group"
  aria-label="Мини-плеер"
>
  {#if videoMode}
    <div class="stage">
      <button
        class="stage-hit"
        aria-label={paused ? "Воспроизвести" : "Пауза"}
        onpointerdown={dragStart}
        onpointermove={dragMove}
        onpointerup={() => (origin = undefined)}
        onclick={() => {
          if (!dragged) toggle();
        }}
        ondblclick={restore}
      ></button>
      <div class="drag-bar">
        <button
          class="drag-title"
          onpointerdown={dragStart}
          onpointermove={dragMove}
          onpointerup={() => (origin = undefined)}
          ondblclick={restore}>{v.title}</button
        >
        <button class="mini-btn" title="Компактная полоска" onclick={toggleMode}
          ><Minimize2 size={14} /></button
        >
        <button class="mini-btn" title="Развернуть Linky" onclick={restore}
          ><Maximize2 size={14} /></button
        >
        <button class="mini-btn" title="Скрыть мини-плеер" onclick={dismiss}
          ><X size={14} /></button
        >
      </div>
      {#if pref.miniSubs && ui.cue}<div class="video-sub" class:upper={top}>
          {ui.cue}
        </div>{/if}
    </div>
  {/if}
  {#if !fallback && duration > 0}
    <input
      class="mini-scrub"
      type="range"
      aria-label="Позиция"
      min="0"
      max={duration}
      step="0.2"
      value={time}
      style:--pct={`${pct}%`}
      oninput={(e) => seek(Number(e.currentTarget.value))}
    />
  {/if}
  <div class="strip">
    {#if !videoMode}
      <button class="cover" title="Развернуть Linky" onclick={restore}>
        <img
          src={v.thumbnail || logo}
          alt=""
          draggable="false"
          onerror={(e) => ((e.currentTarget as HTMLImageElement).src = logo)}
        />
        <Maximize2 size={15} />
      </button>
    {/if}
    <button
      class="name"
      title={v.title}
      onpointerdown={dragStart}
      onpointermove={dragMove}
      onpointerup={() => (origin = undefined)}
      onclick={() => {
        if (!dragged) restore();
      }}
    >
      <strong>{v.title}</strong><small
        >{error ? "Открыть в Linky" : v.channel || v.platform}</small
      >
    </button>
    <button title="Нравится" class:active={liked} onclick={() => like(v)}
      ><Heart size={16} fill={liked ? "currentColor" : "none"} /></button
    >
    <button title="Предыдущее видео" disabled={!previous} onclick={previous}
      ><SkipBack size={16} fill="currentColor" /></button
    >
    <button
      class="play"
      title={paused ? "Смотреть" : "Пауза"}
      onclick={error ? restore : toggle}
    >
      {#if paused}<Play size={20} fill="currentColor" />{:else}<Pause
          size={20}
          fill="currentColor"
        />{/if}
    </button>
    <button title="Следующее видео" disabled={!next} onclick={next}
      ><SkipForward size={16} fill="currentColor" /></button
    >
    {#if !fallback}
      <button title={muted ? "Включить звук" : "Выключить звук"} onclick={mute}>
        {#if muted}<VolumeX size={16} />{:else}<Volume2 size={16} />{/if}
      </button>
    {/if}
    <button
      class:active={pref.miniSubs}
      title="Субтитры мини-плеера"
      onclick={() => (pref.miniSubs = !pref.miniSubs)}
      ><Subtitles size={16} /></button
    >
    {#if !videoMode}
      <button title="Показать видео" onclick={toggleMode}
        ><PictureInPicture2 size={16} /></button
      >
      <button title="Скрыть мини-плеер" onclick={dismiss}
        ><X size={14} /></button
      >
    {/if}
  </div>
  {#if !videoMode && pref.miniSubs && ui.cue}<div class="text">
      {ui.cue}
    </div>{/if}
  {#each edges as edge}
    <div
      class="edge {edge}"
      role="presentation"
      onpointerdown={(e) => resize(e, edge)}
    ></div>
  {/each}
</section>

<style>
  .edge {
    position: absolute;
    z-index: 20;
    touch-action: none;
  }
  .North,
  .South {
    height: 6px;
    left: 12px;
    right: 12px;
    cursor: ns-resize;
  }
  .West,
  .East {
    width: 6px;
    top: 12px;
    bottom: 12px;
    cursor: ew-resize;
  }
  .NorthWest,
  .NorthEast,
  .SouthEast,
  .SouthWest {
    width: 12px;
    height: 12px;
  }
  .NorthWest,
  .SouthEast {
    cursor: nwse-resize;
  }
  .NorthEast,
  .SouthWest {
    cursor: nesw-resize;
  }
  .North,
  .NorthWest,
  .NorthEast {
    top: 0;
  }
  .South,
  .SouthWest,
  .SouthEast {
    bottom: 0;
  }
  .West,
  .NorthWest,
  .SouthWest {
    left: 0;
  }
  .East,
  .NorthEast,
  .SouthEast {
    right: 0;
  }
  section:not(.video-mode) {
    background: var(--pop);
    justify-content: center;
    padding: 8px;
  }
  section:not(.video-mode) .mini-scrub {
    margin: 0;
  }
  section:not(.video-mode) .strip {
    padding: 0;
    border: 0;
    flex-shrink: 1;
    min-height: 40px;
  }
  section:not(.video-mode) .text {
    flex-shrink: 1;
    min-height: 0;
  }
  section .drag-title,
  section .name {
    cursor: grab;
    touch-action: none;
  }
  section .name:active,
  section .stage-hit:active {
    cursor: grabbing;
  }
  section .drag-title {
    display: block;
    text-align: left;
    height: 30px;
    min-width: 0;
  }
  section.fallback .drag-bar,
  section.fallback .strip {
    opacity: 1;
    pointer-events: auto;
  }
  @media (max-width: 385px) {
    .strip button:not(.name, .cover) {
      width: 25px;
    }
    .strip {
      gap: 0;
    }
    .cover {
      width: 32px;
      height: 32px;
    }
  }
  section {
    z-index: 10;
    position: absolute;
    inset: 0;
    display: flex;
    flex-direction: column;
    justify-content: flex-start;
    gap: 4px;
    padding: 4px;
  }

  section.video-mode {
    padding: 0;
    gap: 0;
    border-radius: 0;
    overflow: hidden;
  }

  section.top:not(.video-mode) {
    flex-direction: column-reverse;
  }

  .stage {
    position: relative;
    flex: 1;
    min-height: 0;
    border-radius: 0;
    overflow: hidden;
  }

  section .stage-hit {
    position: absolute;
    inset: 32px 0 0;
    width: 100%;
    height: calc(100% - 32px);
    background: transparent !important;
    border-radius: 0;
    z-index: 2;
    cursor: grab;
    touch-action: none;
  }

  .stage-hit:hover,
  .stage-hit:hover:not(:disabled),
  .stage-hit:active,
  .stage-hit:focus-visible {
    background: transparent !important;
    transform: none !important;
    outline: none;
  }

  .drag-bar {
    position: absolute;
    inset: 0 0 auto;
    height: 32px;
    z-index: 4;
    display: flex;
    align-items: center;
    gap: 4px;
    padding: 0 6px 0 10px;
    background: linear-gradient(rgba(0, 0, 0, 0.78), transparent);
    opacity: 0;
    pointer-events: none;
    transition: opacity 150ms var(--ease-out);
  }

  section.video-mode:hover .drag-bar {
    opacity: 1;
    pointer-events: auto;
  }

  .drag-title {
    flex: 1;
    font-size: 11px;
    font-weight: 700;
    color: rgba(245, 245, 245, 0.86);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .mini-btn {
    width: 24px;
    height: 24px;
    border-radius: 6px;
    background: rgba(11, 11, 11, 0.55);
    color: var(--text);
  }

  .mini-btn:hover:not(:disabled) {
    background: var(--control);
    color: var(--mint);
  }

  .video-sub {
    position: absolute;
    left: 10px;
    right: 10px;
    bottom: 8px;
    z-index: 3;
    pointer-events: none;
    text-align: center;
    white-space: pre-line;
    font-size: 13px;
    font-weight: 750;
    line-height: 1.32;
    color: #ffffff;
    background: rgba(11, 11, 11, 0.84);
    padding: 4px 8px;
    border-radius: 6px;
    margin: 0 auto;
    width: fit-content;
    max-width: calc(100% - 20px);
  }

  .video-sub.upper {
    top: 34px;
    bottom: auto;
  }

  .mini-scrub {
    appearance: none;
    width: 100%;
    height: 4px;
    padding: 0;
    margin: -4px 0 -4px;
    border-radius: 0;
    z-index: 5;
    cursor: pointer;
    background: linear-gradient(
      to right,
      var(--mint) 0%,
      var(--mint) var(--pct, 0%),
      #2a2a2a var(--pct, 0%),
      #2a2a2a 100%
    );
  }

  .mini-scrub::-webkit-slider-thumb {
    appearance: none;
    width: 10px;
    height: 10px;
    border-radius: 50%;
    background: var(--mint);
  }

  section.video-mode .mini-scrub {
    position: absolute;
    left: 0;
    right: 0;
    bottom: 52px;
    margin: 0;
    z-index: 6;
    opacity: 0;
    pointer-events: none;
    transition: opacity 150ms var(--ease-out);
  }

  section.video-mode .strip {
    position: absolute;
    left: 0;
    right: 0;
    bottom: 0;
    height: 52px;
    border-radius: 0;
    border: 0;
    background: linear-gradient(transparent, rgba(0, 0, 0, 0.92));
    z-index: 5;
    opacity: 0;
    pointer-events: none;
    transition: opacity 150ms var(--ease-out);
  }

  section.video-mode:hover .mini-scrub,
  section.video-mode:hover .strip {
    opacity: 1;
    pointer-events: auto;
  }

  section.video-mode:hover .video-sub:not(.upper) {
    bottom: 62px;
  }

  .strip {
    height: 56px;
    flex: none;
    border-radius: 12px;
    background: var(--pop);
    display: flex;
    align-items: center;
    padding: 6px;
    gap: 2px;
    overflow: hidden;
    position: relative;
    border: 1px solid var(--line);
  }

  button {
    color: var(--text);
    width: 30px;
    height: 34px;
    background: transparent;
    padding: 0;
    flex: none;
    border-radius: 7px;
  }

  button:hover:not(:disabled) {
    background: var(--control);
    color: #ffffff;
  }

  .cover {
    width: 42px;
    height: 42px;
    position: relative;
    overflow: hidden;
    border-radius: 9px;
  }

  .cover img {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }

  .cover :global(svg) {
    display: none;
    position: absolute;
  }

  .cover:hover img {
    opacity: 0.3;
  }

  .cover:hover :global(svg) {
    display: block;
  }

  .play {
    width: 34px;
    height: 34px;
    background: var(--mint);
    color: #0b0b0b;
    border-radius: 8px;
  }

  .play:hover:not(:disabled) {
    background: var(--soft);
    color: #050505;
  }

  .active {
    color: var(--mint);
  }

  .name {
    flex: 1;
    display: block;
    text-align: left;
    width: 0;
    padding: 0 8px;
    height: 40px;
  }

  .name strong,
  .name small {
    display: block;
    text-overflow: ellipsis;
    overflow: hidden;
    white-space: nowrap;
    line-height: 1.45;
  }

  strong {
    font-size: 13px;
    font-weight: 750;
  }

  small {
    font-size: 11px;
    color: var(--dim);
  }

  .text {
    text-align: center;
    font-weight: 750;
    font-size: 14px;
    line-height: 1.35;
    align-self: center;
    background: rgba(11, 11, 11, 0.92);
    color: #ffffff;
    border: 1px solid var(--line);
    border-radius: 9px;
    padding: 5px 10px;
    display: -webkit-box;
    line-clamp: 2;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
    max-height: 52px;
    max-width: 100%;
  }
</style>
