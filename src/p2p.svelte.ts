import type { Peer, DataConnection } from "peerjs";
import { notify, type Video } from "./state.svelte";

export type P2PStatus =
  "idle" | "creating" | "waiting" | "connecting" | "connected";

export type P2PChatMessage = {
  id: string;
  from: "me" | "peer" | "system";
  text: string;
  time: string;
};

export type P2PSyncPacket =
  | { type: "video"; video: Video; time: number; paused: boolean; rate: number }
  | { type: "control"; id: string; time: number; paused: boolean; rate: number }
  | { type: "chat"; text: string }
  | { type: "request" }
  | { type: "ping"; ts: number }
  | { type: "pong"; ts: number };

const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
const roomLifetime = 5 * 60_000;
const label = "linky-watch-anime-v3";

export const p2p = $state({
  status: "idle" as P2PStatus,
  role: "" as "" | "host" | "guest",
  inviteCode: "",
  guestMuted: true,
  hostMuted: false,
  unread: 0,
  rtt: 0,
  messages: [] as P2PChatMessage[],
  error: "",
  shared: null as Extract<P2PSyncPacket, { type: "video" }> | null,
});

let peer: Peer | null = null;
let channel: DataConnection | null = null;
let deadline: number | undefined;
let pingTimer: number | undefined;
let generation = 0;
let remoteHandler: ((msg: P2PSyncPacket) => void) | null = null;
let connectedCallback: (() => void) | null = null;
let onLeave: (() => void) | null = null;

function pushMessage(from: P2PChatMessage["from"], text: string) {
  p2p.messages.push({
    id: crypto.randomUUID(),
    from,
    text,
    time: new Date().toTimeString().slice(0, 5),
  });
  if (p2p.messages.length > 80) p2p.messages.shift();
}

function newCode() {
  const bytes = crypto.getRandomValues(new Uint8Array(10));
  return Array.from(bytes, (b) => alphabet[b & 31]).join("");
}

// Use distinct values for rendezvous and for the two proofs on the data
// channel. Neither the invitation code nor the proofs go into PeerJS metadata.
async function roomKeys(code: string) {
  const raw = new TextEncoder().encode(code);
  const key = await crypto.subtle.importKey("raw", raw, "PBKDF2", false, [
    "deriveBits",
  ]);
  const bits = await crypto.subtle.deriveBits(
    {
      name: "PBKDF2",
      salt: new TextEncoder().encode(label),
      hash: "SHA-512",
      iterations: 100_000,
    },
    key,
    384,
  );
  const hex = Array.from(new Uint8Array(bits), (b) =>
    b.toString(16).padStart(2, "0"),
  ).join("");
  return {
    id: "linky-" + hex.slice(0, 32),
    host: hex.slice(32, 64),
    guest: hex.slice(64),
  };
}

function end(message: string) {
  const established = p2p.status === "connected";
  disconnectP2P();
  p2p.error = message;
  if (established) notify(message, true);
}

function timeout(ms: number, message: string) {
  clearTimeout(deadline);
  deadline = window.setTimeout(() => end(message), ms);
}

// Construct links locally. A room never supplies a stream URL, thumbnail,
// arbitrary navigation target, cookies or playback credentials.
function checkedVideo(input: unknown): Video | null {
  if (!input || typeof input !== "object") return null;
  const { platform, id, title } = input as Video;
  if (typeof id !== "string" || id.length > 80) return null;
  if (platform !== "Аниме" || !/^(?:y[1-9]\d{0,14}_[1-9]\d{0,15}|[1-9]\d{0,14}_\d{1,7}(?:\.\d{1,5})?)$/.test(id) || id.endsWith("_0")) return null;
  const series = id.split("_")[0];
  const url = series.startsWith("y")
    ? "https://site.yummyani.me/catalog/item/" + series.slice(1)
    : "https://aniliberty.top/anime/releases/release/" + series;
  return {
    platform, id, url, channel_id: series, channel_url: url,
    title: typeof title === "string" ? title.slice(0, 240) : platform,
    channel: "",
    thumbnail: "",
    duration: 0,
  };
}

function receive(value: unknown) {
  if (!value || typeof value !== "object") return;
  const msg = value as P2PSyncPacket;
  if (msg.type === "ping" || msg.type === "pong") {
    if (!Number.isSafeInteger(msg.ts)) return;
    if (msg.type === "ping") sendP2P({ type: "pong", ts: msg.ts });
    else p2p.rtt = Math.max(1, Date.now() - msg.ts);
    return;
  }
  if (msg.type === "chat") {
    if (typeof msg.text === "string" && msg.text.trim() && msg.text.length <= 400) {
      pushMessage("peer", msg.text);
      p2p.unread++;
    }
    return;
  }
  if (msg.type === "request") {
    if (p2p.role === "host") remoteHandler?.(msg);
    return;
  }
  if (msg.type !== "video" && msg.type !== "control") return;
  if (!Number.isFinite(msg.time) || msg.time < 0 || msg.time > 604800 ||
      !Number.isFinite(msg.rate) || msg.rate < 0.5 || msg.rate > 2 ||
      typeof msg.paused !== "boolean") return;
  if (msg.type === "control") {
    if (p2p.role === "host" && typeof msg.id === "string") remoteHandler?.(msg);
    return;
  }
  if (p2p.role !== "guest") return;
  const video = checkedVideo(msg.video);
  if (!video) return;
  clearTimeout(deadline);
  p2p.shared = {type:"video",video,time:msg.time,rate:msg.rate,paused:msg.paused};
  remoteHandler?.(p2p.shared);
}

function wire(
  owner: Peer,
  link: DataConnection,
  keys: Awaited<ReturnType<typeof roomKeys>>,
) {
  if (
    owner !== peer ||
    channel ||
    link.label !== label ||
    link.serialization !== "json"
  ) {
    link.close();
    return;
  }
  channel = link;
  p2p.status = "connecting";
  timeout(
    30_000,
    "Не удалось установить связь. Проверьте сеть и создайте новую комнату.",
  );
  const current = () => owner === peer && channel === link;
  link.on("open", () => {
    if (current())
      void Promise.resolve(link.send({
        type: "hello",
        proof: p2p.role === "host" ? keys.host : keys.guest,
      })).catch(() => { if (current()) end("Не удалось подтвердить подключение."); });
  });
  link.on("data", (value) => {
    if (!current()) return;
    if (p2p.status === "connected") {
      receive(value);
      return;
    }
    const hello = value as { type?: string; proof?: string } | null;
    if (
      hello?.type !== "hello" ||
      hello.proof !== (p2p.role === "host" ? keys.guest : keys.host)
    ) {
      end("Не удалось подтвердить код. Создайте новую комнату.");
      return;
    }
    clearTimeout(deadline);
    p2p.status = "connected";
    p2p.inviteCode = "";
    // Both peers now have a working data channel. Retire the one-use ID.
    owner.disconnect();
    if (p2p.role === "guest")
      timeout(
        20_000,
        "Не удалось получить видео комнаты. Попросите новый код.",
      );
    pushMessage("system", "Друг подключён");
    notify("Совместный просмотр подключён");
    let lastSeen = Date.now();
    link.on("data", () => {
      lastSeen = Date.now();
    });
    const tick = () => {
      if (!current()) return;
      if (Date.now() - lastSeen > 30_000) end("Связь с другом потеряна");
      else sendP2P({ type: "ping", ts: Date.now() });
    };
    pingTimer = window.setInterval(tick, 4000);
    tick();
    connectedCallback?.();
  });
  link.on("close", () => {
    if (current()) end("Друг отключился");
  });
  link.on("error", () => {
    if (current()) end("Связь прервалась. Создайте новую комнату.");
  });
}

async function start(role: "host" | "guest", code: string) {
  if (p2p.status !== "idle") return;
  const ticket = ++generation;
  p2p.role = role;
  p2p.status = role === "host" ? "creating" : "connecting";
  p2p.error = "";
  timeout(
    18_000,
    "Сервис подключения не отвечает. Проверьте интернет и повторите попытку.",
  );
  try {
    const [keys, { Peer }] = await Promise.all([
      roomKeys(code),
      import("peerjs"),
    ]);
    if (ticket !== generation) return;
    const owner = new Peer(
      role === "host" ? keys.id : "linky-guest-" + crypto.randomUUID(),
      { host: "0.peerjs.com", port: 443, secure: true, debug: 0 },
    );
    peer = owner;
    owner.on("call", (call) => call.close());
    owner.on("open", () => {
      if (owner !== peer) return;
      if (role === "host") {
        p2p.inviteCode = code.slice(0, 5) + "-" + code.slice(5);
        p2p.status = "waiting";
        timeout(roomLifetime, "Время приглашения истекло. Создайте новый код.");
      } else {
        const link = owner.connect(keys.id, {
          label,
          serialization: "json",
          reliable: true,
        });
        if (link) wire(owner, link, keys);
        else end("Комната недоступна. Проверьте код.");
      }
    });
    owner.on("connection", (link) => {
      if (role === "host" && p2p.status === "waiting") wire(owner, link, keys);
      else link.close();
    });
    owner.on("error", (error) => {
      if (owner !== peer || p2p.status === "connected") return;
      if (error.type === "peer-unavailable")
        end("Комната не найдена. Проверьте код или попросите новый.");
      else if (error.type === "unavailable-id")
        end("Код уже занят. Создайте новый.");
      else
        end(
          "Не удалось подключиться к комнате. Проверьте сеть и повторите попытку.",
        );
    });
    owner.on("disconnected", () => {
      if (owner === peer && p2p.status !== "connected")
        end("Сервис комнат отключился. Попробуйте ещё раз.");
    });
  } catch {
    if (ticket === generation)
      end("Не удалось запустить совместный просмотр. Обновите WebView2.");
  }
}

export function createRoom(muted = false) {
  if (p2p.status !== "idle") return;
  p2p.hostMuted = muted;
  return start("host", newCode());
}

export function joinRoom(input: string) {
  const code = input.toUpperCase().replace(/[\s-]/g, "");
  if (code.length !== 10 || [...code].some((c) => !alphabet.includes(c))) {
    p2p.error =
      "Введите 10 символов из приглашения. Обоим участникам нужна версия 0.5.2 или новее.";
    return;
  }
  return start("guest", code);
}

export function onP2PMessage(
  handler: (msg: P2PSyncPacket) => void,
  connected: () => void,
  leave: () => void,
) {
  remoteHandler = handler;
  connectedCallback = connected;
  onLeave = leave;
  return () => {
    if (remoteHandler !== handler) return;
    remoteHandler = null;
    connectedCallback = null;
    onLeave = null;
  };
}

export function sendP2P(packet: P2PSyncPacket) {
  if (!channel?.open || p2p.status !== "connected") return;
  const link = channel;
  const failed = () => {
    if (link === channel) end("Не удалось отправить данные");
  };
  try {
    const payload =
      packet.type === "video"
        ? {
            ...packet,
            video: {
              id: packet.video.id,
              platform: packet.video.platform,
              title: packet.video.title.slice(0, 240),
            },
          }
        : packet;
    void Promise.resolve(link.send(payload)).catch(failed);
  } catch {
    failed();
  }
}

export function sendChat(text: string) {
  const clean = text.trim().slice(0, 400);
  if (!clean || p2p.status !== "connected") return;
  pushMessage("me", clean);
  sendP2P({ type: "chat", text: clean });
}

export function disconnectP2P() {
  generation++;
  const active = peer;
  const link = channel;
  const pauseGuest = p2p.role === "guest" && p2p.status === "connected";
  peer = channel = null;
  clearTimeout(deadline);
  clearInterval(pingTimer);
  Object.assign(p2p, {
    status: "idle",
    role: "",
    inviteCode: "",
    guestMuted: true,
    hostMuted: false,
    unread: 0,
    shared: null,
    rtt: 0,
    messages: [],
    error: "",
  });
  if (pauseGuest) onLeave?.();
  try {
    link?.close();
  } finally {
    active?.destroy();
  }
}
