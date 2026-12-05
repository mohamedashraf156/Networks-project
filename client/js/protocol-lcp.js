/*
 * protocol-lcp.js - Protocol B: LCP/1 (Line Chat Protocol) over a WebSocket.
 *
 * One line per WebSocket frame:  VERB|field|field|...   (every field percent-encoded)
 *   we send:     AUTH|token|lastSeq    SEND|id|to|text    PING
 *   we receive:  OK|user   MSG|seq|id|from|to|ts|text   ACK|id|seq|ts   ERR|code|id|reason   PONG
 *
 * Heartbeat: we send PING every 4 s and expect PONG. If nothing arrives for 10 s the
 * connection is dead (e.g. Wi-Fi dropped) and we open a new one. The server uses the
 * same 10 s rule to remove us from its list of active connections.
 */
let lcpSocket = null;
let lcpLastHeard = 0;                            // time we last received anything on the socket
const LCP_PING_MS = 4000, LCP_DEAD_MS = 10000;

/** Builds one LCP line: each field is percent-encoded so '|' or a newline can never break the framing. */
const lcp = (...fields) => fields.map(f => encodeURIComponent(f)).join('|');

function lcpStart(gen) {
  const ws = new WebSocket(`ws://${location.hostname}:${S.wsPort}/`);
  lcpSocket = ws;
  lcpLastHeard = Date.now();
  ws.onopen = () => {
    // The socket is open, so the TCP 3-way handshake and the WebSocket upgrade (HTTP 101) are done.
    comms.show('tcp', 'TCP handshake complete', `${location.hostname}:${S.wsPort} · WebSocket upgraded (101)`,
               ['SYN', 'SYN-ACK', 'ACK', '101']);
    ws.send(lcp('AUTH', S.token, S.lastSeq));    // server replies OK, then every missed MSG
  };
  ws.onmessage = e => {
    if (gen !== S.gen) return;
    lcpLastHeard = Date.now();
    const f = e.data.split('|').map(decodeURIComponent);
    switch (f[0]) {
      case 'OK':  setOnline(true); flushOutbox(true);
                  comms.show('sync', 'Session authenticated', `AUTH ok · syncing everything after seq #${S.lastSeq}`); break;
      case 'MSG': onMessage({ seq: +f[1], id: f[2], from: f[3], to: f[4], ts: +f[5], text: f[6] }); break;
      case 'ACK': onAck(f[1], f[2]); break;
      case 'ERR': if (f[1] === 'auth') logout(); else onReject(f[2], f[3]); break;
      case 'PONG': break;                         // heartbeat answer: lcpLastHeard was updated above
    }
  };
  ws.onclose = () => {
    if (gen !== S.gen) return;
    setOnline(false);
    setTimeout(() => gen === S.gen && lcpStart(gen), 1000);    // automatic reconnect
  };
}

function lcpStop() {
  if (lcpSocket) { lcpSocket.onclose = null; lcpSocket.close(); lcpSocket = null; }
}

function lcpSend(item) {
  if (lcpSocket && lcpSocket.readyState === WebSocket.OPEN) lcpSocket.send(lcp('SEND', item.id, item.to, item.text));
}

// Heartbeat + dead-connection detection.
setInterval(() => {
  if (S.proto !== 'ws' || !lcpSocket) return;
  if (lcpSocket.readyState === WebSocket.OPEN) lcpSocket.send('PING');
  if (S.online && Date.now() - lcpLastHeard > LCP_DEAD_MS) reconnectNow();   // silent for 10 s: dead
}, LCP_PING_MS);
