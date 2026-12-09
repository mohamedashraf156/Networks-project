/*
 * toast.js - "live comms" pop-ups in the bottom-right corner.
 * Shows network events as they happen: the TCP handshake when a connection opens,
 * the server's ACK for each message you send, incoming messages, and connection loss.
 * Decoration / teaching aid only: nothing in the chat depends on it.
 *
 * A browser cannot see the raw TCP packets, but when a WebSocket opens (or an HTTP
 * request succeeds) the TCP 3-way handshake has necessarily completed, so we show it then.
 */
const comms = (() => {
  const box = document.createElement('div');
  box.id = 'comms';
  box.setAttribute('aria-live', 'polite');
  document.body.append(box);
  const LIFE_MS = 3600, MAX = 4;
  const recent = new Map();                     // kind+title -> {el, count, time}: merges bursts

  /**
   * kind: 'tcp' | 'ack' | 'msg' | 'sync' | 'down'
   * steps: optional list of handshake steps, revealed one after another (e.g. SYN, SYN-ACK, ACK)
   */
  function show(kind, title, detail, steps) {
    const key = kind + title;
    const prev = recent.get(key);
    if (prev && Date.now() - prev.time < 1200 && prev.el.isConnected) {   // same event again: "×3"
      prev.count++; prev.time = Date.now();
      prev.el.querySelector('.ct-count').textContent = '×' + prev.count;
      prev.el.querySelector('.ct-detail').textContent = detail;
      restartLife(prev.el);
      return;
    }
    const el = document.createElement('div');
    el.className = 'ct ct-' + kind;
    el.innerHTML = '<div class="ct-head"><span class="ct-tag"></span><span class="ct-title"></span><span class="ct-count"></span></div>'
                 + '<div class="ct-steps"></div><div class="ct-detail"></div><div class="ct-life"></div>';
    el.querySelector('.ct-tag').textContent = { tcp: 'TCP', ack: 'ACK', msg: 'MSG', sync: 'SYNC', down: 'FIN' }[kind];
    el.querySelector('.ct-title').textContent = title;
    el.querySelector('.ct-detail').textContent = detail;
    if (steps) {
      const s = el.querySelector('.ct-steps');
      steps.forEach((label, i) => {
        const step = document.createElement('span');
        step.textContent = label;
        step.style.animationDelay = (i * 0.22) + 's';           // SYN -> SYN-ACK -> ACK, one by one
        s.append(step);
      });
    }
    box.append(el);
    while (box.children.length > MAX) box.firstChild.remove();
    recent.set(key, { el, count: 1, time: Date.now() });
    restartLife(el);
  }

  function restartLife(el) {
    clearTimeout(el._timer);
    const bar = el.querySelector('.ct-life');
    bar.style.animation = 'none'; void bar.offsetWidth; bar.style.animation = '';
    el._timer = setTimeout(() => { el.classList.add('ct-out'); setTimeout(() => el.remove(), 350); }, LIFE_MS);
  }

  return { show };
})();
