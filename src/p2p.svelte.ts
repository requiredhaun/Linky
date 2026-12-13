import { notify, type Video } from "./state.svelte";

export type P2PStatus =
  | "idle"
  | "creating"
  | "waiting"
  | "connecting"
  | "connected";

export type P2PChatMessage = {
  id: string;
  from: "me" | "peer" | "system";
  text: string;
  time: string;
};

export type P2PSyncPacket =
  | { type: "video"; video: Video; time: number; paused: boolean; rate: number }
  | { type: "play"; time: number }
  | { type: "pause"; time: number }
  | { type: "seek"; time: number }
  | { type: "rate"; rate: number }
  | { type: "heartbeat"; time: number; paused: boolean; rate: number }
  | { type: "chat"; text: string }
  | { type: "ping"; ts: number }
  | { type: "pong"; ts: number };

const ICE_SERVERS: RTCIceServer[] = [
  { urls: "stun:stun.l.google.com:19302" },
  { urls: "stun:stun1.l.google.com:19302" },
  { urls: "stun:stun.cloudflare.com:3478" },
];

export const p2p = $state({
  status: "idle" as P2PStatus,
  role: "" as "" | "host" | "guest",
  inviteCode: "",
  answerCode: "",
  rtt: 0,
  messages: [] as P2PChatMessage[],
  error: "",
});

let pc: RTCPeerConnection | null = null;
let dc: RTCDataChannel | null = null;
let pingTimer: number | undefined;
let remoteHandler: ((msg: P2PSyncPacket) => void) | null = null;
let connectedCallback: (() => void) | null = null;

function nowClock() {
  return new Date().toTimeString().slice(0, 5);
}

function pushMessage(from: "me" | "peer" | "system", text: string) {
  p2p.messages.push({
    id: crypto.randomUUID(),
    from,
    text,
    time: nowClock(),
  });
  if (p2p.messages.length > 80) p2p.messages.shift();
}

function toBase64Url(bytes: Uint8Array): string {
  let bin = "";
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function fromBase64Url(str: string): Uint8Array {
  const pad = str.length % 4 === 0 ? "" : "=".repeat(4 - (str.length % 4));
  const b64 = str.replace(/-/g, "+").replace(/_/g, "/") + pad;
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

async function encodeSignal(prefix: "LINKY1" | "LINKY2", desc: RTCSessionDescriptionInit): Promise<string> {
  const json = JSON.stringify({ t: desc.type, s: desc.sdp });
  const raw = new TextEncoder().encode(json);
  try {
    if (typeof CompressionStream !== "undefined") {
      const cs = new CompressionStream("deflate-raw");
      const readPromise = new Response(cs.readable).arrayBuffer();
      const writer = cs.writable.getWriter();
      await writer.write(raw);
      await writer.close();
      const buf = await readPromise;
      return `${prefix}-Z-${toBase64Url(new Uint8Array(buf))}`;
    }
  } catch {}
  return `${prefix}-R-${toBase64Url(raw)}`;
}

async function decodeSignal(code: string): Promise<RTCSessionDescriptionInit> {
  const cleaned = code.trim().replace(/\s+/g, "");
  const m = /^LINKY[12]-([ZR])-(.+)$/.exec(cleaned);
  if (!m) throw new Error("Некорректный код комнаты Linky P2P");
  const mode = m[1];
  const bytes = fromBase64Url(m[2]);
  let text: string;
  if (mode === "Z") {
    const ds = new DecompressionStream("deflate-raw");
    const readPromise = new Response(ds.readable).arrayBuffer();
    const writer = ds.writable.getWriter();
    await writer.write(new Uint8Array(bytes));
    await writer.close();
    const buf = await readPromise;
    text = new TextDecoder().decode(buf);
  } else {
    text = new TextDecoder().decode(bytes);
  }
  const parsed = JSON.parse(text);
  if (!parsed?.t || !parsed?.s) throw new Error("Повреждённый код комнаты");
  return { type: parsed.t, sdp: parsed.s };
}

function waitIce(conn: RTCPeerConnection): Promise<void> {
  if (conn.iceGatheringState === "complete") return Promise.resolve();
  return new Promise((resolve) => {
    const done = () => {
      clearTimeout(timer);
      conn.removeEventListener("icegatheringstatechange", check);
      resolve();
    };
    const check = () => {
      if (conn.iceGatheringState === "complete") done();
    };
    const timer = window.setTimeout(done, 2600);
    conn.addEventListener("icegatheringstatechange", check);
  });
}

function wireChannel(channel: RTCDataChannel) {
  dc = channel;
  channel.onopen = () => {
    p2p.status = "connected";
    p2p.error = "";
    pushMessage("system", "Прямое P2P-соединение установлено (без серверов)");
    notify("P2P: совместный просмотр подключён");
    clearInterval(pingTimer);
    pingTimer = window.setInterval(() => {
      sendP2P({ type: "ping", ts: Date.now() });
    }, 3500);
    connectedCallback?.();
  };
  channel.onclose = () => {
    if (p2p.status !== "idle") {
      pushMessage("system", "Собеседник отключился");
      notify("P2P-соединение завершено");
      disconnectP2P(false);
    }
  };
  channel.onerror = () => {
    p2p.error = "Ошибка P2P-канала";
  };
  channel.onmessage = (ev) => {
    try {
      const msg = JSON.parse(String(ev.data)) as P2PSyncPacket;
      if (msg.type === "ping") {
        sendP2P({ type: "pong", ts: msg.ts });
        return;
      }
      if (msg.type === "pong") {
        p2p.rtt = Math.max(1, Date.now() - msg.ts);
        return;
      }
      if (msg.type === "chat") {
        pushMessage("peer", msg.text);
        return;
      }
      remoteHandler?.(msg);
    } catch {}
  };
}

function createPeer(): RTCPeerConnection {
  disconnectP2P(false);
  const conn = new RTCPeerConnection({ iceServers: ICE_SERVERS });
  pc = conn;
  conn.onconnectionstatechange = () => {
    if (conn.connectionState === "failed" || conn.connectionState === "disconnected") {
      p2p.error = "Соединение потеряно (NAT/сеть)";
      if (p2p.status === "connected") {
        pushMessage("system", "Соединение потеряно");
        disconnectP2P(false);
      }
    }
  };
  return conn;
}

export function onP2PMessage(
  handler: (msg: P2PSyncPacket) => void,
  onConnected?: () => void,
) {
  remoteHandler = handler;
  connectedCallback = onConnected ?? null;
  return () => {
    if (remoteHandler === handler) remoteHandler = null;
    if (connectedCallback === onConnected) connectedCallback = null;
  };
}

export function sendP2P(packet: P2PSyncPacket) {
  if (dc && dc.readyState === "open") {
    try {
      dc.send(JSON.stringify(packet));
    } catch {}
  }
}

export function sendChat(text: string) {
  const clean = text.trim();
  if (!clean || p2p.status !== "connected") return;
  pushMessage("me", clean);
  sendP2P({ type: "chat", text: clean });
}

export async function createRoom(): Promise<string> {
  const conn = createPeer();
  p2p.error = "";
  p2p.role = "host";
  p2p.status = "creating";
  p2p.inviteCode = "";
  p2p.answerCode = "";
  try {
    const channel = conn.createDataChannel("linky-sync", { ordered: true });
    wireChannel(channel);
    const offer = await conn.createOffer();
    await conn.setLocalDescription(offer);
    await waitIce(conn);
    const code = await encodeSignal("LINKY1", conn.localDescription!);
    p2p.inviteCode = code;
    p2p.status = "waiting";
    return code;
  } catch (e) {
    p2p.error = String(e);
    p2p.status = "idle";
    throw e;
  }
}

export async function acceptAnswer(answerCode: string): Promise<void> {
  if (!pc) throw new Error("Сначала создайте комнату");
  p2p.error = "";
  p2p.status = "connecting";
  try {
    const desc = await decodeSignal(answerCode);
    await pc.setRemoteDescription(desc);
  } catch (e) {
    p2p.error = String(e);
    p2p.status = "waiting";
    throw e;
  }
}

export async function joinRoom(inviteCode: string): Promise<string> {
  const offer = await decodeSignal(inviteCode);
  const conn = createPeer();
  p2p.error = "";
  p2p.role = "guest";
  p2p.status = "connecting";
  p2p.inviteCode = "";
  p2p.answerCode = "";
  try {
    conn.ondatachannel = (ev) => wireChannel(ev.channel);
    await conn.setRemoteDescription(offer);
    const answer = await conn.createAnswer();
    await conn.setLocalDescription(answer);
    await waitIce(conn);
    const code = await encodeSignal("LINKY2", conn.localDescription!);
    p2p.answerCode = code;
    p2p.status = "waiting";
    return code;
  } catch (e) {
    p2p.error = String(e);
    p2p.status = "idle";
    throw e;
  }
}

export function disconnectP2P(clearChat = true) {
  clearInterval(pingTimer);
  pingTimer = undefined;
  try {
    dc?.close();
  } catch {}
  try {
    pc?.close();
  } catch {}
  dc = null;
  pc = null;
  p2p.status = "idle";
  p2p.role = "";
  p2p.inviteCode = "";
  p2p.answerCode = "";
  p2p.rtt = 0;
  p2p.error = "";
  if (clearChat) p2p.messages = [];
}
