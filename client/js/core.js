/*
 * core.js - shared state, reliable sending and receiving.
 *
 * The client is split into four files, loaded in this order by index.html:
 *   core.js            state, the outbox (no loss), receiving (no duplicates), starting/stopping a protocol
 *   protocol-http.js   protocol A: JSON over HTTP long polling
 *   protocol-lcp.js    protocol B: LCP lines over a WebSocket
 *   ui.js              login, contacts, groups, drawing the screen, buttons
 *
 * Both protocol files call the same two functions here: onMessage() and onAck().
 * So the rest of the app never needs to know which protocol is active.
 */
const $ = id => document.getElementById(id);
const sleep = ms => new Promise(r => setTimeout(r, ms));

// ---------------------------------------------------------------- state
const S = {
  token: localStorage.getItem('chat.token'),
  me: localStorage.getItem('chat.user'),
  proto: localStorage.getItem('chat.proto') || 'ws',
  wsPort: 8081,
  lastSeq: 0,            // highest seq received so far -> "give me everything after this"
  seen: new Set(),       // seq numbers already shown  -> never show a message twice
  convs: new Map(),      // conversation name -> array of messages
  unread: new Map(),     // conversation name -> unread count
  users: [], groups: [], // from /api/contacts
  current: null,         // open conversation
  outbox: [],            // messages typed but not yet confirmed by the server
  online: false,
  gen: 0,                // increases whenever the protocol is restarted; old callbacks check it
  rtts: [],              // recent send->ack times in ms
};

/** POST JSON to the server. Returns {status, data}. */
async function api(path, body) {
  const r = await fetch(path, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
  });
  return { status: r.status, data: await r.json() };
}

/** crypto.randomUUID() needs HTTPS, which we do not have on a LAN, so build an id ourselves. */
const newId = () => Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10);

// ---------------------------------------------------------------- reliable sending (no loss)
/*
 * A typed message goes into the outbox (saved in localStorage) and stays there
 * until the server confirms it. If the phone is offline, it is sent on reconnect.
 * Retrying is safe: the id stays the same, and the server ignores ids it has seen.
 */
function saveOutbox() {
  localStorage.setItem('chat.outbox.' + S.me, JSON.stringify(S.outbox));
}

function queueMessage(to, text) {
  const item = { id: newId(), to, text, ts: Date.now(), tried: 0 };
  S.outbox.push(item); saveOutbox(); render();
  if (S.online && (S.proto === 'ws' || S.outbox.length === 1)) transmit(item);   // HTTP: only if nothing is waiting
}

function transmit(item) {
  item.tried = Date.now();
  item.t0 = performance.now();
  if (S.proto === 'ws') lcpSend(item); else httpSend(item);
}

/*
 * Keeping the order:
 *  - Protocol B: everything travels down ONE TCP connection, which keeps the order, so we send all at once.
 *  - Protocol A: every message is its own HTTP request, and parallel requests can overtake each other.
 *    So we send ONE at a time ("stop-and-wait"): the next message leaves as soon as the previous one is ACKed.
 */
/** Sends what is waiting. force = ignore the 3-second retry spacing (used right after reconnecting). */
function flushOutbox(force) {
  const waiting = S.proto === 'ws' ? S.outbox : S.outbox.slice(0, 1);
  for (const item of waiting)
    if (force || Date.now() - item.tried > 3000) transmit(item);
}

/** Protocol A: the previous message is done, so send the next one in line. */
function sendNext() {
  if (S.proto === 'http' && S.online && S.outbox.length) transmit(S.outbox[0]);
}

/** The server stored our message (or it came back to us as a MSG). seq is optional. */
function onAck(id, seq) {
  const item = S.outbox.find(o => o.id === id);
  if (!item) return;
  if (item.t0) comms.show('ack', 'Delivered to server', `ACK${seq ? ' · seq #' + seq : ''} · ${(performance.now() - item.t0).toFixed(1)} ms round trip`);
  if (item.t0) {
    S.rtts.push(performance.now() - item.t0);
    if (S.rtts.length > 20) S.rtts.shift();
    const avg = S.rtts.reduce((a, b) => a + b, 0) / S.rtts.length;
    $('rtt').textContent = `Send→ack: last ${S.rtts.at(-1).toFixed(1)} ms, avg ${avg.toFixed(1)} ms`;
  }
  dropFromOutbox(id);
  sendNext();
}

/** The server refused the message (e.g. unknown user): stop retrying. */
function onReject(id, reason) {
  dropFromOutbox(id);
  sendNext();
  alert('Message not sent: ' + reason);  
}

function dropFromOutbox(id) {
  S.outbox = S.outbox.filter(o => o.id !== id);
  saveOutbox(); render();
}

// ---------------------------------------------------------------- receiving (no duplicates)
/** Name of the conversation a message belongs to, from my point of view. */
const convOf = m => m.to.startsWith('#') ? m.to : (m.from === S.me ? m.to : m.from);

function onMessage(m) {
  if (S.seen.has(m.seq)) return;                 // already shown -> ignore the duplicate
  S.seen.add(m.seq);
  S.lastSeq = Math.max(S.lastSeq, m.seq);
  if (m.from === S.me) onAck(m.id, m.seq);       // our own message came back: it is confirmed
  else comms.show('msg', 'Message received', `${m.from} → ${m.to.startsWith('#') ? m.to : 'you'} · seq #${m.seq}`);
  const c = convOf(m);
  if (!S.convs.has(c)) S.convs.set(c, []);
  S.convs.get(c).push(m);
  if (c !== S.current && m.from !== S.me) S.unread.set(c, (S.unread.get(c) || 0) + 1);
  render();
}

function setOnline(on) {
  if (S.online && !on) comms.show('down', 'Connection lost', 'Link dropped · reconnecting automatically');
  S.online = on;
  $('status').textContent = on ? 'online' : 'reconnecting…';
  $('status').className = 'status ' + (on ? 'on' : 'off');
}

// ---------------------------------------------------------------- starting / stopping a protocol
function startTransport() {
  const gen = ++S.gen;
  if (S.lastProto && S.lastProto !== S.proto)    // the user picked the other protocol in the drop-down
    comms.show('sync', 'Switched protocol', S.proto === 'ws' ? 'Now on B: LCP over WebSocket' : 'Now on A: JSON over HTTP');
  S.lastProto = S.proto;
  if (S.proto === 'ws') lcpStart(gen); else httpStart(gen);
}

function stopTransport() {
  S.gen++;                                       // makes every callback of the old connection a no-op
  lcpStop(); httpStop();
  S.online = false;                              // closed on purpose: no "Connection lost" pop-up
  setOnline(false);
}

/** Drop the current connection and open a fresh one right away (keeps lastSeq, so nothing is missed). */
function reconnectNow() {
  if (!S.token) return;
  if (S.online) comms.show('down', 'Connection lost', 'Link dropped · reconnecting automatically');   // a real drop
  stopTransport();
  startTransport();
}

// The phone got its network back (e.g. airplane mode off): reconnect immediately
// instead of waiting for the old, dead connection to time out.
window.addEventListener('online', reconnectNow);
