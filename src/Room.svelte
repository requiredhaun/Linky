<script lang="ts">
  import { tick, onMount } from "svelte";
  import { Users, Copy, Send } from "@lucide/svelte";
  import { p2p, createRoom, disconnectP2P, sendChat } from "./p2p.svelte";
  import { notify } from "./state.svelte";
  let { close, muted }: {close: () => void; muted: boolean} = $props();
  let draft = $state("");
  let panel: HTMLElement;
  let log = $state<HTMLDivElement>();

  onMount(() => panel.scrollIntoView({block:"nearest"}));
  $effect(() => {
    void p2p.messages.at(-1)?.id;
    p2p.unread = 0;
    if (log) void tick().then(() => { if (log) log.scrollTop = log.scrollHeight; });
  });
  async function copy() {
    try {
      await navigator.clipboard.writeText(p2p.inviteCode);
      notify("Код скопирован");
    } catch { notify("Выделите код и нажмите Ctrl+C"); }
  }
</script>

<section class="room" aria-label="Совместный просмотр" bind:this={panel}>
  <div class="row heading">
    <strong><Users size={18}/>{p2p.status === "connected" ? "Смотрим вместе" : "Совместный просмотр"}</strong>
    {#if p2p.status !== "idle"}
      <button class="leave" onclick={() => { disconnectP2P(); close(); }}>
        {p2p.status === "connected" ? "Отключиться" : "Отменить"}
      </button>
    {/if}
  </div>
  {#if p2p.status === "waiting"}
    <p>Другу нужно нажать «Войти по коду» на главной. Код действует 5 минут для одного подключения.</p>
    <div class="row invite">
      <input readonly value={p2p.inviteCode} aria-label="Код приглашения" onclick={e => e.currentTarget.select()}/>
      <button class="primary" onclick={copy}><Copy size={15}/>Копировать</button>
    </div>
  {:else if p2p.status === "connected"}
    <p>Серию выбирает ведущий. Пауза и перемотка общие, звук у каждого свой.</p>
    <div class="messages" role="log" bind:this={log}>
      {#each p2p.messages as message (message.id)}
        <div><small>{message.time}</small>
          {#if message.from !== "system"}<b>{message.from === "me" ? "Вы" : "Друг"}</b>{/if}
          <span>{message.text}</span>
        </div>
      {/each}
    </div>
    <form onsubmit={e => {e.preventDefault(); sendChat(draft); draft = "";}}>
      <input maxlength="400" aria-label="Сообщение" bind:value={draft} placeholder="Сообщение другу…" />
      <button class="primary" disabled={!draft.trim()} aria-label="Отправить"><Send size={16}/></button>
    </form>
  {:else if p2p.status === "idle"}
    <p role="status">{p2p.error || "Комната закрыта"}</p>
    <button class="primary" onclick={() => createRoom(muted)}>Создать новую комнату</button>
  {:else}
    <p role="status">{p2p.status === "creating" ? "Создаём приглашение…" : "Подключаемся…"}</p>
  {/if}
</section>

<style>
  .room { margin: 14px 0; padding: 18px; border-radius: 14px; background:var(--panel); }
  .heading { justify-content:space-between; margin:0; }
  strong,form,.invite,.messages div { display:flex; align-items:center; gap:10px; }
  strong,b { color:var(--mint); }
  .room p,small { color:var(--dim); }
  input { flex:1; min-width:0; }
  .invite input { max-width:225px; color:var(--mint); font:700 20px Consolas, monospace; letter-spacing:.12em; }
  .messages { max-height:160px; overflow:auto; margin:12px 0; }
  .messages div { align-items:baseline; margin:6px 0; overflow-wrap:anywhere; }
  .leave { color:#ffb6b0; }
</style>
