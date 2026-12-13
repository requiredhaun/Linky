<script lang="ts">
  import { onMount } from "svelte";
  import { invoke } from "@tauri-apps/api/core";
  import {
    ui,
    db,
    key,
    position,
    trimHistory,
    type Video,
  } from "./state.svelte";
  let { v, ended, offset }: { v: Video; offset?: number; ended: () => void } =
    $props();
  let frame: HTMLDivElement;
  let message = $state("Загружаем VK Видео…");
  function bounds() {
    const box = frame.getBoundingClientRect();
    const scale = devicePixelRatio;
    return {
      x: Math.round(box.x * scale),
      y: Math.round(box.y * scale),
      width: Math.round(box.width * scale),
      height: Math.round(box.height * scale),
    };
  }
  let label = "";
  export function toggle() {
    if (label) invoke("vk_toggle", { label });
  }
  onMount(() => {
    ui.playerError = false;
    ui.playerPaused = true;
    let disposed = false,
      finished = false;
    let timer: number, raf: number;
    const section = frame.closest("main")!;
    const resize = new ResizeObserver(layout);
    const observer = new MutationObserver(layout);
    function layout() {
      cancelAnimationFrame(raf);
      raf = requestAnimationFrame(() => {
        if (!label || disposed) return;
        const visible =
          !document.querySelector("dialog[open]") &&
          frame.getBoundingClientRect().top >=
            section.getBoundingClientRect().top - 1;
        invoke("vk_position", { label, area: visible ? bounds() : null });
      });
    }
    async function poll() {
      if (disposed || !label) return;
      const state = await invoke<{
        title?: string;
        time?: number;
        duration?: number;
        ended?: boolean;
        paused?: boolean;
        caption?: string;
      } | null>("vk_status", { label }).catch(() => null);
      if (disposed) return;
      ui.playerPaused = state?.paused ?? true;
      ui.cue = state?.caption ?? "";
      if (state?.time && state.duration) {
        if (
          (v.title === "Видео VK" || v.title === "Видео · VK Видео") &&
          state.title &&
          state.title !== "VK"
        )
          v.title = state.title;
        const i = db.history.findIndex((e) => key(e.video) === key(v));
        if (i >= 0) db.history.splice(i, 1);
        db.history.unshift({
          video: { ...v, duration: state.duration },
          time: Date.now(),
          position: db.prefs.remember && !state.ended ? state.time : 0,
        });
        trimHistory();
        if (state.ended && !finished) ended();
        finished = !!state.ended;
      }
      timer = setTimeout(poll, ui.cue ? 500 : 1200);
    }
    async function start() {
      try {
        label = await invoke<string>("vk_open", {
          id: v.id,
          area: bounds(),
          start: offset ?? (db.prefs.remember ? Math.floor(position(v)) : 0),
        });
        if (disposed) {
          await invoke("vk_close", { label });
          return;
        }
        message = "";
        resize.observe(frame);
        section.addEventListener("scroll", layout);
        observer.observe(document.body, {
          attributes: true,
          attributeFilter: ["open"],
          subtree: true,
        });
        layout();
        void poll();
      } catch {
        ui.playerError = true;
        message = "Не удалось открыть встроенный плеер VK Видео.";
      }
    }
    timer = setTimeout(start, 220);
    return () => {
      disposed = true;
      ui.cue = "";
      clearTimeout(timer);
      cancelAnimationFrame(raf);
      observer.disconnect();
      resize.disconnect();
      section.removeEventListener("scroll", layout);
      if (label) invoke("vk_close", { label });
    };
  });
</script>

<div bind:this={frame} class="vk">{message}</div>

<style>
  .vk {
    display: grid;
    place-items: center;
    aspect-ratio: 16 / 9;
    max-height: 70vh;
    margin: auto;
    border-radius: 10px;
    overflow: hidden;
    background: #000000;
    color: var(--dim);
    position: sticky;
    top: 0;
    z-index: 2;
  }
</style>
