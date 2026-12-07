/*
 * protocol-http.js - Protocol A: JSON over HTTP with long polling.
 *
 *   send:    POST /api/send  {"token","id","to","text"}   -> {"seq","ts"}   (the reply is the ACK)
 *   receive: GET  /api/poll?token=T&after=SEQ              -> {"messages":[...]}
 *
 * The server holds each poll open (up to 6 s) until there is a message for us,
 * then we immediately poll again. So messages still arrive instantly.
 */
let httpAbort = null;
const POLL_CLIENT_TIMEOUT_MS = 12000;            // server answers within 6 s; give up on a hung request after 12 s

/** Long-poll loop. Runs until stopTransport() increases S.gen. */
async function httpStart(gen) {
  let first = true;
  while (gen === S.gen) {
    const ctrl = new AbortController();
    httpAbort = ctrl;
    const timer = setTimeout(() => ctrl.abort(), POLL_CLIENT_TIMEOUT_MS);
    try {
      const url = `/api/poll?token=${encodeURIComponent(S.token)}&after=${S.lastSeq}${first ? '&wait=0' : ''}`;
      const r = await fetch(url, { signal: ctrl.signal });
      if (gen !== S.gen) return;
      if (r.status === 401) return logout();
      const data = await r.json();
      data.messages.forEach(onMessage);
      if (!S.online) {                            // (re)connected: resend anything pending
        setOnline(true); flushOutbox(true);
        comms.show('tcp', 'TCP handshake complete', `${location.host} · HTTP long-poll link up`, ['SYN', 'SYN-ACK', 'ACK', 'GET']);
      }
      first = false;
    } catch (e) {
      if (gen !== S.gen) return;
      setOnline(false);                          // server unreachable: try again in a second
      await sleep(1000);
    } finally {
      clearTimeout(timer);
    }
  }
}

function httpStop() {
  if (httpAbort) { httpAbort.abort(); httpAbort = null; }
}

async function httpSend(item) {
  try {
    const r = await api('/api/send', { token: S.token, id: item.id, to: item.to, text: item.text });
    if (r.status === 200) onAck(item.id, r.data.seq);
    else if (r.status === 401) logout();
    else onReject(item.id, r.data.error);
  } catch (e) { /* offline: the item stays in the outbox and is retried */ }
}
