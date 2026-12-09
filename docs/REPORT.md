# WE CHAT · LAN Chat — Design Report (CSEN 503, Winter 2026)

**Team WE CHAT:** Mohamed (T-6) · Maryam (T-6) · Nada (T-33) · Mariam (T-33)  **Repo:** [github.com/mohamedashraf156/Networks-project](https://github.com/mohamedashraf156/Networks-project)

## 1. Architecture

<div class="figrow">
<figure style="flex:1.45"><img src="img/overview.jpg" alt="System overview"><figcaption>Fig. 1 — One laptop server, phones on the same Wi-Fi</figcaption></figure>
<figure style="flex:1"><img src="img/dashboard.jpg" alt="Live metrics dashboard"><figcaption>Fig. 2 — Live metrics: 3 phones on B, 1 on A</figcaption></figure>
</div>

- **Languages:** the server is **Java** (JDK only); the phone client is **JavaScript** with HTML/CSS, because a phone browser can only run JavaScript. No libraries on either side. The server runs on one laptop; phones open the web app it serves. Folders follow the parts: `server/src/chat/core`, `protocols/http` (A), `protocols/lcp` (B), `metrics`, `client/js`.
- Both protocols feed one `ChatStore`, so a phone on A chats with a phone on B (Fig. 2). The dashboard refreshes every second: connections per protocol, messages/s, bytes/s, sockets opened/closed.

## 2. Network, link and transport layers

- **Link/network:** all devices on one Wi-Fi /24 subnet; the server prints its private IPv4 and phones open `http://<laptop-ip>:8080`. TCP 8080/8081 must be allowed; hotspots with client isolation cannot be used.
- **Transport:** both protocols use TCP (browsers cannot open UDP). One thread per WebSocket client and per HTTP request, so a silent phone blocks only itself. `TCP_NODELAY` is on (Nagle + delayed ACK added ~40 ms per HTTP reply).
- **Dead phones:** clients `PING` every 4 s; a socket silent for 10 s is closed. Measured: a vanished phone leaves the metrics after 9.6 s (B) / 8.6 s (A); other connections are untouched.
- **Reliability on top of TCP:** *no loss* — each message waits in a client outbox until ACKed, and the server writes it to disk before ACKing; *no duplication* — the server keeps `(sender, id)` and ignores retries, the client ignores a `seq` it already shows; *offline sync* — every reconnect sends `lastSeq` and receives everything after it (≈ 1 s after the network returns, Fig. 8).

## 3. Application-layer protocols

| Field | Meaning (both protocols) |
|---|---|
| `token` | login session id from `/api/login`; identifies the user |
| `id` | random id chosen by the sender; the same id on every retry |
| `seq` | number given by the server (1, 2, 3 …): global order, sync and de-duplication |
| `from` / `to` | sender / recipient; a `to` starting with `#` is a group |
| `ts` / `text` | server time (ms) / message body, UTF-8, exactly as typed |
| `lastSeq` / `after` | highest `seq` the client has: "send me everything after this" |

**Protocol A — JSON over HTTP with long polling** (`HttpApi.java`, `protocol-http.js`)

| Message | Format |
|---|---|
| SEND → / ACK ← | `POST /api/send {"token","id","to","text"}` → `200 {"seq","ts"}` |
| POLL → / DELIVER ← | `GET /api/poll?token=…&after=SEQ` → `{"messages":[{"seq","id","from","to","ts","text"}…]}` |
| ERROR ← | `400 {"error"}` bad input · `401` not logged in |

- Rules: the server holds a POLL open up to 6 s until a message exists, then the client polls again. Stateless (token in every request); framing by `Content-Length`; strings JSON-escaped.

**Protocol B — LCP/1 "Line Chat Protocol", our own, over WebSocket** (`WsServer.java`, `TextProtocol.java`, `protocol-lcp.js`)

| Message | Format | Meaning |
|---|---|---|
| AUTH → / OK ← | `AUTH|token|lastSeq` / `OK|user` | log in this socket; missed `MSG` lines follow |
| SEND → / ACK ← | `SEND|id|to|text` / `ACK|id|seq|ts` | send a message / it is stored |
| MSG ← / ERR ← | `MSG|seq|id|from|to|ts|text` / `ERR|code|id|reason` | a message for you / refused |
| PING → / PONG ← | `PING` / `PONG` | heartbeat every 4 s |

- Rules: one line = one WebSocket text frame (the frame header carries the length, so messages never merge or split); each field is percent-encoded, so `|`, newlines and quotes in a text cannot break parsing (Fig. 5). AUTH comes first; the server pushes `MSG` the moment it is stored. Handshake and framing are written by hand.

<div class="figrow">
<figure><img src="img/protoB.jpg" alt="Protocol B chat"><figcaption>Fig. 3 — B: handshake, AUTH, ACK pop-ups</figcaption></figure>
<figure><img src="img/protoA.jpg" alt="Protocol A"><figcaption>Fig. 4 — A selected: HTTP link up, ACK</figcaption></figure>
<figure><img src="img/encap.jpg" alt="Special characters"><figcaption>Fig. 5 — Arabic, quotes, | \ and new lines intact</figcaption></figure>
</div>

| How they differ | A: JSON / HTTP | B: LCP / WebSocket |
|---|---|---|
| Connection · delivery | request per send and per poll · client pulls | one persistent socket · server pushes |
| State · format | stateless, token each time · labelled JSON | stateful, AUTH once · positional fields |
| Bytes per delivered message | 116 body + ≈ 290 HTTP headers | 91 |

## 4. Additional functionality

<div class="figrow">
<figure><img src="img/login.jpg" alt="Login and registration"><figcaption>Fig. 6 — Register / log in</figcaption></figure>
<figure><img src="img/group.jpg" alt="Group chat"><figcaption>Fig. 7 — Group chat with 4 members</figcaption></figure>
<figure><img src="img/sync.jpg" alt="Offline sync"><figcaption>Fig. 8 — Back online: 3 missed messages, once each</figcaption></figure>
</div>

**Registration and persistent storage** (Fig. 6)

- *What:* accounts with log-in; messages, groups and logins survive a server restart; a second device shows the full history.
- *How:* passwords stored as `salt|SHA-256(salt+password)`, never plain text. Design decision: **write before ACK** — each message is appended to `data/messages.log` and flushed before the sender's ACK, so an acknowledged message is never lost. A new device syncs from `lastSeq = 0`.
- *Limits:* text files loaded into RAM (fine for a class, not millions of messages); SHA-256 is fast (bcrypt would resist guessing better); no TLS on the LAN.

**Group chat** (Fig. 7, 8)

- *What:* any user creates a group; a message to `#name` reaches every member, including members who were offline.
- *How:* design decision: **one stored copy per group message**, not one per member. One rule, `canSee(user, msg)`, drives live push, offline sync and history, so groups keep the no-loss / no-duplicate guarantees and never leak into one-to-one chats.
- *Limits:* members fixed at creation (no add/leave); no admin; members are written to one after another (metric 2).

## 5. Performance evaluation

Tool: `perf/LoadTest.java`. Setup for all: ≈ 20-character text (91 B LCP / 116 B JSON), clients and server on one laptop over loopback (no Wi-Fi distance, so only protocol and server cost is measured), warm-up messages discarded.

| Metric 1 — latency, 2 clients, 300 msgs | avg ms | median | p95 |
|---|---|---|---|
| A: JSON / HTTP long-poll | 2.13 | 1.58 | 4.87 |
| B: LCP / WebSocket | 0.38 | 0.33 | 0.52 |

- B is ≈ 5.6× faster: A opens a request, parses headers and re-arms the poll per message; B writes one small frame on an open socket.

| Metric 2 — group delivery, B, 100 msgs | 2 members | 10 | 25 | 50 |
|---|---|---|---|---|
| avg ms until the last member has it | 0.33 | 0.41 | 0.75 | 0.81 |

- Grows slowly because members are written to one after another; still under 1 ms at 50 members.

| Metric 3 — feature cost, B, 5000 msgs, best of 3 | messages / s | ms per message |
|---|---|---|
| Persistence ON (append + flush) / OFF (RAM only) | 49 751 / 74 481 | 0.020 / 0.013 |

- Durable storage costs about a third of peak throughput (0.007 ms per message), negligible next to Wi-Fi latency, so it stays on.
