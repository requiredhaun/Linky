<script lang="ts">
  import { onMount } from "svelte";
  import { Shuffle } from "@lucide/svelte";
  let { choose }: { choose: () => void } = $props();
  let hover = $state(false);
  import { db } from "./state.svelte";
  let canvas: HTMLCanvasElement;
  let focused = $state(document.hasFocus());
  let visible = $state(false);
  const reduced = matchMedia("(prefers-reduced-motion: reduce)");
  let system = $state(reduced.matches);
  onMount(() => {
    const change = () => (system = reduced.matches);
    const observer = new IntersectionObserver(([entry]) => visible = entry.isIntersecting);
    observer.observe(canvas);
    reduced.addEventListener("change", change);
    return () => { observer.disconnect(); reduced.removeEventListener("change", change); };
  });
  $effect(() => {
    const animate =
      visible && focused &&
      db.prefs.dots &&
      !db.prefs.eco &&
      (db.prefs.motion === "Выключено" ||
        (db.prefs.motion === "Системное" && !system));
    const intensity = hover && animate ? 1.35 : 1;
    const ctx = canvas.getContext("2d")!;
    const { sin, cos, hypot, exp } = Math;
    // Sample a twisted ribbon on a fixed dot grid, fading its edges into the glow.
    function paint(t: number) {
      ctx.clearRect(0, 0, 1200, 600);
      ctx.fillStyle = "#c2fae7";
      for (let x = -54; x <= 54; x++) {
        const u = x / 53;
        const fold = sin(u * 3.65 + t * 0.3);
        const center = -fold * 9 + u * 2 + sin(u * 6 + t) * 1.6;
        const width =
          3 +
          15 *
            Math.sqrt(Math.max(0, 1 - u * u)) *
            (0.36 + 0.64 * Math.abs(fold));
        const reach = width / 0.76;
        const twist = 0.52 * cos(4 * u + t);
        for (let y = Math.max(-26, Math.ceil(center - reach)); y <= Math.min(26, center + reach); y++) {
          const a = (y - center) / width;
          const edge = Math.max(
            0,
            Math.min(1, (1 - hypot(u * 0.82, a * 0.76)) * 4),
          );
          const spec =
            0.34 + 0.66 * exp(-Math.pow((a + twist) * 2.45, 2));
          const phase = sin(x * 17 + y * 23 + t * 5);
          const strength =
            (0.24 + spec * 0.83) * edge * Math.min(1, (1 - Math.abs(u)) * 6);
          const light =
            Math.round(
              Math.max(0, strength + phase * 0.11 * Math.sqrt(strength)) * 12,
            ) / 12;
          if (light < 0.04) continue;
          ctx.globalAlpha = Math.min(1, light * 1.35);
          ctx.beginPath();
          ctx.arc(
            600 + x * 10.8,
            300 + y * 10.8,
            Math.min(4.65, light * 4.8),
            0,
            Math.PI * 2,
          );
          ctx.fill();
        }
      }
    }
    const draw = () =>
      paint(animate ? Math.sin(performance.now() / 2050) * intensity : 0);
    draw();
    if (animate) {
      const id = setInterval(draw, hover ? 90 : 175);
      return () => clearInterval(id);
    }
  });
</script>

<svelte:window
  onfocus={() => (focused = true)}
  onblur={() => (focused = false)}
/>
<button
  class="wave"
  aria-label="Случайное аниме"
  onclick={choose}
  onpointerenter={() => (hover = true)}
  onpointerleave={() => (hover = false)}
>
  <canvas bind:this={canvas} width="1200" height="600" aria-hidden="true"
  ></canvas>
  <span><Shuffle size={16} />Случайное аниме</span>
</button>

<style>
  .wave {
    position: absolute;
    width: 49%;
    height: 96%;
    right: 0;
    top: 2%;
    padding: 0;
    background: transparent !important;
    color: var(--mint);
    z-index: 1;
  }
  span {
    position: absolute;
    bottom: 7%;
    display: flex;
    align-items: center;
    gap: 8px;
    background: #101a18e8;
    color: var(--mint);
    padding: 8px 14px;
    border-radius: 9px;
    font-weight: 700;
    transition:
      background 0.15s,
      color 0.15s;
  }
  .wave:is(:hover, :focus-visible) span {
    background: var(--mint);
    color: #121b17;
  }
  canvas {
    position: absolute;
    width: 100%;
    height: 90%;
    object-fit: contain;
    right: 0;
    top: 0;
    pointer-events: none;
  }
  @container (max-width: 850px) {
    .wave {
      width: 39%;
    }
    span {
      font-size: 12px;
      padding: 7px 10px;
    }
  }
</style>
