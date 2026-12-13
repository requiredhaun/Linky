<script lang="ts">
  import { onMount } from "svelte";
  import { invoke } from "@tauri-apps/api/core";
  import { listen } from "@tauri-apps/api/event";
  import { getCurrentWindow } from "@tauri-apps/api/window";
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
  import { channelName, type PanelState, type Control } from "./mini";
  import { cueAt, type Cue } from "./subtitles";
  import { preview } from "./preview";
  import logo from "../Linky.png";
  import type Hls from "hls.js";

  const win = getCurrentWindow();
  const channel = new BroadcastChannel(channelName);
  let model = $state<PanelState>();
  let videoMode = $state(true);
  let hovered = $state(false);
  let dragStart: { x: number; y: number } | null = null;
  let dragged = false;
  let videoEl = $state<HTMLVideoElement | null>(null);
  let audioEl = $state<HTMLAudioElement | null>(null);
  let localPaused = $state(true);
  let localMuted = $state(false);
  let localTime = $state(0);
  let localDuration = $state(0);
  let liveCue = $state("");
  let loadedKey = "";
  let hls: Hls | undefined;
  let splitAudio = false;
  let lastSyncSent = 0;
  let stopping = false;
  let liveCues = $state<Cue[]>([]);

  const hasDirectStream = $derived(
    !!(model?.stream?.hls || model?.stream?.url),
  );
  const effectivePaused = $derived(
    hasDirectStream ? localPaused : (model?.paused ?? true),
  );
  const displayCue = $derived(
    hasDirectStream ? liveCue || model?.subtitle || "" : model?.subtitle || "",
  );

  function send(control: Control) {
    channel.postMessage(control);
    void invoke("mini_emit", {
      target: "main",
      event: "mini-control",
      payload: control,
    }).catch(() => {});
  }

  function syncBack(ended = false) {
    if (!hasDirectStream || !videoEl) return;
    send({
      type: "sync",
      time: videoEl.currentTime || localTime,
      paused: videoEl.paused,
      ended,
    });
  }

  function stopMedia() {
    stopping = true;
    hls?.destroy();
    hls = undefined;
    if (videoEl) {
      videoEl.pause();
      videoEl.removeAttribute("src");
      videoEl.load();
    }
    if (audioEl) {
      audioEl.pause();
      audioEl.removeAttribute("src");
      audioEl.load();
    }
    loadedKey = "";
    splitAudio = false;
    queueMicrotask(() => {
      stopping = false;
    });
  }

  function doRestore() {
    syncBack(false);
    stopMedia();
    send("restore");
  }

  function onStagePointerDown(e: PointerEvent) {
    if (e.button !== 0) return;
    dragStart = { x: e.clientX, y: e.clientY };
    dragged = false;
  }

  function onStagePointerMove(e: PointerEvent) {
    if (!dragStart || dragged) return;
    if (
      Math.abs(e.clientX - dragStart.x) > 4 ||
      Math.abs(e.clientY - dragStart.y) > 4
    ) {
      dragged = true;
      dragStart = null;
      void win.startDragging().catch(() => {});
    }
  }

  function onStagePointerUp() {
    dragStart = null;
  }

  function onStageClick() {
    if (dragged) {
      dragged = false;
      return;
    }
    togglePlay();
  }

  function doDismiss() {
    if (hasDirectStream && videoEl) {
      send({
        type: "sync",
        time: videoEl.currentTime || localTime,
        paused: true,
        ended: false,
      });
    }
    stopMedia();
    send("dismiss");
  }

  async function toggleMode() {
    videoMode = !videoMode;
    try {
      await invoke("mini_window", {
        action: "resize",
        corner: model?.corner || "Слева снизу",
        videoMode,
      });
    } catch {}
  }

  function togglePlay() {
    if (!hasDirectStream || !videoEl) {
      send("toggle");
      return;
    }
    if (videoEl.paused) {
      videoEl
        .play()
        .then(() => {
          localPaused = false;
          if (splitAudio && audioEl) {
            audioEl.currentTime = videoEl!.currentTime;
            audioEl.play().catch(() => {});
          }
          syncBack(false);
        })
        .catch(() => {
          localPaused = true;
        });
    } else {
      videoEl.pause();
      audioEl?.pause();
      localPaused = true;
      syncBack(false);
    }
  }

  function seekTo(sec: number) {
    if (!videoEl || !hasDirectStream) return;
    videoEl.currentTime = sec;
    localTime = sec;
    if (splitAudio && audioEl) audioEl.currentTime = sec;
    liveCue = cueAt(liveCues.length ? liveCues : (model?.cues ?? []), sec);
    syncBack(false);
  }

  async function attachStream(state: PanelState) {
    if (!videoEl) return;
    const stream = state.stream;
    const streamId =
      state.video.platform +
      state.video.id +
      "|" +
      (stream?.hls || stream?.url || "") +
      "|" +
      (stream?.audio || "");
    if (!stream?.hls && !stream?.url) {
      stopMedia();
      return;
    }
    if (streamId === loadedKey) {
      if (state.cues?.length) {
        liveCues = state.cues;
        liveCue = cueAt(liveCues, videoEl.currentTime || localTime);
      }
      if (videoEl) {
        videoEl.volume = state.volume;
        videoEl.playbackRate = state.rate;
        if (state.paused && !videoEl.paused) {
          videoEl.pause();
          audioEl?.pause();
          localPaused = true;
        }
      }
      if (audioEl) {
        audioEl.volume = state.volume;
        audioEl.playbackRate = state.rate;
      }
      return;
    }

    stopMedia();
    loadedKey = streamId;
    localTime = state.time || 0;
    localDuration = state.duration || state.video.duration || 0;
    localPaused = state.paused;
    liveCues = state.cues ?? [];
    liveCue = cueAt(liveCues, localTime);

    videoEl.volume = state.volume;
    videoEl.muted = localMuted;
    videoEl.playbackRate = state.rate;

    if (stream.hls) {
      const { default: H } = await import("hls.js");
      if (loadedKey !== streamId || !videoEl) return;
      hls = new H({
        maxBufferLength: 15,
        backBufferLength: 10,
        startPosition: state.time > 0 ? state.time : -1,
      });
      hls.on(H.Events.MANIFEST_PARSED, () => {
        if (!videoEl || loadedKey !== streamId) return;
        videoEl.volume = state.volume;
        videoEl.playbackRate = state.rate;
        if (!state.paused) {
          videoEl
            .play()
            .then(() => (localPaused = false))
            .catch(() => (localPaused = true));
        }
      });
      hls.loadSource(stream.hls);
      hls.attachMedia(videoEl);
    } else if (stream.url) {
      splitAudio = !!stream.audio;
      if (stream.audio && audioEl) {
        audioEl.src = stream.audio;
        audioEl.volume = state.volume;
        audioEl.muted = localMuted;
        audioEl.playbackRate = state.rate;
      }
      videoEl.src = stream.url;
    }
  }

  function onIncoming(data: PanelState | null) {
    if (!data) {
      stopMedia();
      model = undefined;
      return;
    }
    model = data;
    if (hasDirectStream && videoEl) {
      void attachStream(data);
    }
  }

  $effect(() => {
    if (model && videoEl && hasDirectStream) {
      void attachStream(model);
    }
  });

  $effect(() => {
    if (videoEl) videoEl.muted = localMuted;
    if (audioEl) audioEl.muted = localMuted;
  });

  onMount(() => {
    channel.onmessage = ({ data }) => onIncoming(data);
    const unlistenState = listen<PanelState>("mini-state", ({ payload }) => {
      onIncoming(payload);
    });
    const unlistenStop = listen("mini-stop", () => {
      stopMedia();
    });
    const unlistenCmd = listen<"pause" | "play">("mini-command", ({ payload }) => {
      if (!videoEl || !hasDirectStream) return;
      if (payload === "pause" && !videoEl.paused) {
        videoEl.pause();
        audioEl?.pause();
        localPaused = true;
      } else if (payload === "play" && videoEl.paused) {
        videoEl
          .play()
          .then(() => {
            localPaused = false;
            if (splitAudio && audioEl) {
              audioEl.currentTime = videoEl!.currentTime;
              audioEl.play().catch(() => {});
            }
          })
          .catch(() => (localPaused = true));
      }
    });
    const unlistenCues = listen<Cue[]>("mini-cues", ({ payload }) => {
      if (Array.isArray(payload)) {
        liveCues = payload;
        liveCue = cueAt(liveCues, videoEl?.currentTime ?? localTime);
      }
    });
    const cueTick = window.setInterval(() => {
      if (hasDirectStream && videoEl && model) {
        const t = videoEl.currentTime;
        localTime = t;
        liveCue = cueAt(liveCues.length ? liveCues : (model.cues ?? []), t);
        if (!videoEl.paused && Date.now() - lastSyncSent > 1000) {
          lastSyncSent = Date.now();
          syncBack(false);
        }
      }
    }, 180);

    send("ready");

    return () => {
      clearInterval(cueTick);
      stopMedia();
      void unlistenState.then((f) => f());
      void unlistenStop.then((f) => f());
      void unlistenCmd.then((f) => f());
      void unlistenCues.then((f) => f());
      channel.close();
    };
  });

  const pct = $derived(
    localDuration > 0 ? Math.min(100, (localTime / localDuration) * 100) : 0,
  );
</script>

<svelte:window
  onkeydown={(e) => {
    if (e.code === "Escape") doDismiss();
    if (e.code === "Space") {
      e.preventDefault();
      togglePlay();
    }
    if (e.code === "ArrowRight" && hasDirectStream) {
      e.preventDefault();
      seekTo(Math.min(localDuration, localTime + 5));
    }
    if (e.code === "ArrowLeft" && hasDirectStream) {
      e.preventDefault();
      seekTo(Math.max(0, localTime - 5));
    }
  }}
/>

{#if model}
  {@const v = model.video}
  <section
    class:top={model.top}
    class:video-mode={videoMode}
    class:hovered
    role="group"
    onpointerenter={() => (hovered = true)}
    onpointerleave={() => {
      hovered = false;
      dragStart = null;
    }}
  >
    <!-- Live video stage (stays mounted even in compact mode so playback & subtitles never interrupt) -->
    <div class="stage" class:collapsed={!videoMode}>
      <video
        bind:this={videoEl}
        crossorigin="anonymous"
        poster={v.thumbnail}
        onloadedmetadata={() => {
          if (!videoEl || !model) return;
          localDuration = Number.isFinite(videoEl.duration)
            ? videoEl.duration
            : model.duration || v.duration;
          if (!model.stream?.hls && model.time > 0 && model.time < localDuration - 2) {
            videoEl.currentTime = model.time;
          }
          if (!model.paused) {
            videoEl
              .play()
              .then(() => {
                localPaused = false;
                if (splitAudio && audioEl) {
                  audioEl.currentTime = videoEl!.currentTime;
                  audioEl.play().catch(() => {});
                }
              })
              .catch(() => (localPaused = true));
          } else {
            videoEl.pause();
            audioEl?.pause();
            localPaused = true;
          }
        }}
        ontimeupdate={() => {
          if (!videoEl || !model) return;
          localTime = videoEl.currentTime;
          liveCue = cueAt(liveCues.length ? liveCues : (model.cues ?? []), localTime);
          if (
            splitAudio &&
            audioEl &&
            audioEl.readyState &&
            Math.abs(localTime - audioEl.currentTime) > 0.25
          ) {
            audioEl.currentTime = localTime;
          }
        }}
        onwaiting={() => audioEl?.pause()}
        onplaying={() => {
          localPaused = false;
          if (splitAudio && audioEl && videoEl) {
            audioEl.currentTime = videoEl.currentTime;
            audioEl.play().catch(() => {});
          }
          if (!stopping) syncBack(false);
        }}
        onpause={() => {
          localPaused = true;
          audioEl?.pause();
          if (!stopping) syncBack(false);
        }}
        onended={() => {
          localPaused = true;
          syncBack(true);
          if (model?.next) send("next");
        }}
      ></video>
      <audio bind:this={audioEl} crossorigin="anonymous"></audio>

      {#if videoMode}
        <!-- Drag handle bar on top of video -->
        <div class="drag-bar" data-tauri-drag-region>
          <span class="drag-title" data-tauri-drag-region>{v.title}</span>
          <button
            class="mini-btn"
            title="Компактная полоска"
            onclick={toggleMode}><Minimize2 size={14} /></button
          >
          <button
            class="mini-btn"
            title="Развернуть Linky"
            onclick={doRestore}><Maximize2 size={14} /></button
          >
          <button
            class="mini-btn"
            title="Скрыть мини-плеер · Alt+Shift+O"
            onclick={doDismiss}><X size={14} /></button
          >
        </div>

        {#if !hasDirectStream}
          <img class="fallback-poster" alt="" src={v.thumbnail || logo} />
        {/if}

        <button
          class="stage-hit"
          aria-label={effectivePaused ? "Воспроизвести" : "Пауза"}
          onpointerdown={onStagePointerDown}
          onpointermove={onStagePointerMove}
          onpointerup={onStagePointerUp}
          onclick={onStageClick}
          ondblclick={doRestore}
        ></button>

        {#if model.subtitles && displayCue}
          <div class="video-sub" class:upper={model.top}>
            {displayCue}
          </div>
        {/if}
      {/if}
    </div>

    {#if hasDirectStream && localDuration > 0}
      <input
        class="mini-scrub"
        type="range"
        aria-label="Позиция"
        min="0"
        max={localDuration}
        step="0.2"
        value={localTime}
        style:--pct={`${pct}%`}
        oninput={(e) => seekTo(Number(e.currentTarget.value))}
      />
    {/if}

    <div class="strip" data-tauri-drag-region>
      {#if !videoMode}
        {#key v.platform + v.id}
          <button
            class="cover"
            title="Развернуть Linky"
            onclick={doRestore}
          >
            <img
              use:preview={v}
              src={v.thumbnail || logo}
              alt=""
              onerror={(e) => {
                (e.currentTarget as HTMLImageElement).src = logo;
              }}
            />
            <Maximize2 size={15} />
          </button>
        {/key}
      {/if}

      <button class="name" onclick={doRestore} title={v.title}>
        <strong>{v.title}</strong>
        <small
          >{model.error ? "Открыть в Linky" : v.channel || v.platform}</small
        >
      </button>

      <button
        title="Нравится"
        class:active={model.liked}
        onclick={() => send("like")}
      >
        <Heart size={16} fill={model.liked ? "currentColor" : "none"} />
      </button>

      <button
        title="Предыдущее видео"
        disabled={!model.previous}
        onclick={() => {
          stopMedia();
          send("previous");
        }}
      >
        <SkipBack size={16} fill="currentColor" />
      </button>

      <button
        class="play"
        title={effectivePaused ? "Смотреть" : "Пауза"}
        onclick={togglePlay}
      >
        {#if effectivePaused}
          <Play size={20} fill="currentColor" />
        {:else}
          <Pause size={20} fill="currentColor" />
        {/if}
      </button>

      <button
        title="Следующее видео"
        disabled={!model.next}
        onclick={() => {
          stopMedia();
          send("next");
        }}
      >
        <SkipForward size={16} fill="currentColor" />
      </button>

      {#if hasDirectStream}
        <button
          title={localMuted ? "Включить звук" : "Выключить звук"}
          onclick={() => (localMuted = !localMuted)}
        >
          {#if localMuted}<VolumeX size={16} />{:else}<Volume2 size={16} />{/if}
        </button>
      {/if}

      <button
        class:active={model.subtitles}
        title="Субтитры мини-плеера"
        onclick={() => send("captions")}
      >
        <Subtitles size={16} />
      </button>

      {#if !videoMode}
        <button
          title="Показать видео мини-плеер"
          onclick={toggleMode}
        >
          <PictureInPicture2 size={16} />
        </button>
      {/if}
    </div>

    {#if !videoMode && model.subtitles && displayCue}
      <div class="text">{displayCue}</div>
    {/if}
  </section>
{/if}

<style>
  :global(html),
  :global(body),
  :global(#app) {
    background: transparent !important;
  }

  section {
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
    border-radius: 12px;
    overflow: hidden;
    background: #000000;
  }

  section.top:not(.video-mode) {
    flex-direction: column-reverse;
  }

  .stage {
    position: relative;
    flex: 1;
    min-height: 0;
    border-radius: 12px;
    overflow: hidden;
    background: #000000;
  }

  .stage.collapsed {
    position: absolute;
    width: 1px;
    height: 1px;
    opacity: 0;
    pointer-events: none;
    overflow: hidden;
    border: 0;
  }

  .stage video,
  .fallback-poster {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: contain;
  }

  .stage-hit {
    position: absolute;
    inset: 32px 0 0;
    width: 100%;
    height: calc(100% - 32px);
    background: transparent !important;
    border-radius: 0;
    z-index: 2;
    cursor: pointer;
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

  section.video-mode.hovered .drag-bar,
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

  section.video-mode.hovered .mini-scrub,
  section.video-mode:hover .mini-scrub,
  section.video-mode.hovered .strip,
  section.video-mode:hover .strip {
    opacity: 1;
    pointer-events: auto;
  }

  section.video-mode.hovered .video-sub:not(.upper),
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

  section.video-mode .strip {
    border-radius: 0 0 12px 12px;
    border-top: 0;
    height: 52px;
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
