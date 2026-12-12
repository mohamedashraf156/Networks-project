<div align="center">

# 💬 WE CHAT

### Real-time client–server messaging over a local Wi-Fi network

**CSEN 503 — Introduction to Communication Networks · German University in Cairo · Winter 2026**


</div>

---

## OUR WORK SPLIT

| Member | ID | Tutorial | Role | Files |
|---|---|---|---|---|
| **Mohamed** | 64-1136 | T-6 | Server core, reliability, registration & storage | `ChatStore.java` · `Message.java` · `Main.java` · `ChatServer.java` · `core.js` |
| **Maryam** | 64-6808 | T-6 | Protocol A (JSON over HTTP), JSON helper, performance tests | `dashboard.html` ·`HttpApi.java` · `protocol-http.js` · `Json.java` ·  `Metrics.java` |
| **Nada** | 64-1505 | T-33 | Protocol B (LCP over WebSocket), chat screen, group chat | `WsServer.java` · `TextProtocol.java` · `protocol-lcp.js` · `ui.js` |
| **Mariam** | 64-17857 | T-33 | Design, live metrics dashboard, network pop-ups |  `index.html` · `style.css` ·`LoadTest.java` · `toast.js` |
### Mohamed's files explained

| File | What it does |
|---|---|
| `server/src/chat/Main.java` | Starts the server on ports 8080 and 8081 and prints the laptop's Wi-Fi addresses for the phones to open. |
| `server/src/chat/ChatServer.java` | Connects the message store, the live metrics and both protocols so they all share the same data. |
| `server/src/chat/core/ChatStore.java` | Keeps every user, group and message, gives each message its number (`seq`), ignores duplicate retries, and saves everything to disk so nothing is lost on restart. |
| `server/src/chat/core/Message.java` | Describes one chat message (seq, id, sender, recipient, time, text) and how to write it as JSON (protocol A) or as an LCP line (protocol B). |
| `client/js/core.js` | The phone's reliability layer: it keeps unsent messages in an outbox until the server confirms them, ignores messages already shown, sends them in order, and reconnects automatically. |
| `run.bat` / `run.sh` | Compile and start the server with one double-click (Windows) or one command (macOS / Linux). |
| `.gitignore` | Keeps the compiled files (`out/`) and the saved chats (`data/`) out of the repository. |
| `README.md` | This page: what the project is, how to run it, and how the work is split. |

### Maryam's files explained

| File | What it does |
|---|---|
| `server/src/chat/protocols/http/HttpApi.java` | Protocol A on the server: receives messages with `POST /api/send`, delivers them through long-polling `GET /api/poll` (held open up to 6 s), and also handles register, log-in, groups and the web page. |
| `client/js/protocol-http.js` | Protocol A on the phone: keeps asking the server for "everything after my last message", sends messages with POST, and reconnects by itself after the network drops. |
| `server/src/chat/util/Json.java` | A small JSON reader and writer that safely escapes quotes, backslashes and new lines, so the project needs no external library. |
| `server/src/chat/metrics/Metrics.java` | Counts connections, messages and bytes, works out the per-second rates, and tracks which phones are connected on which protocol. |
| `client/dashboard.html` | The live metrics page on the laptop, which refreshes every second from the server's `/metrics`. |


### Nada's files explained

| File | What it does |
|---|---|
| `server/src/chat/protocols/lcp/WsServer.java` | Protocol B on the server: opens the TCP socket, does the WebSocket handshake and framing by hand, gives each phone its own thread, and drops a phone that stays silent for 10 s. |
| `server/src/chat/protocols/lcp/TextProtocol.java` | Defines our own LCP/1 line format (`VERB\|field\|field`) and percent-encodes every field, so a `\|` or a new line inside a message can never break it. |
| `client/js/protocol-lcp.js` | Protocol B on the phone: connects, logs in with `AUTH` and its last `seq`, receives pushed messages, sends a `PING` every 4 s, and reconnects automatically. |
| `client/js/ui.js` | Everything the user sees and taps: log-in, the contact list, creating groups, drawing each chat, and the message box. |

### Mariam's files explained

| File | What it does |
|---|---|
| `client/index.html` | The app's screens (log-in, chat list, chat, new-group dialog), including the multi-line message box. |
| `client/style.css` | The look of the app: cream, navy and green colours, phone and laptop layouts, and the animations. |
| `server/src/chat/perf/LoadTest.java` | Measures the three performance metrics in the report (latency of A vs B, group delivery to 2–50 members, and the cost of saving to disk) using scripted test clients. |
| `client/js/toast.js` | The live network pop-ups in the corner: TCP handshake, delivered with round-trip time, message received, and connection lost. |
| `client/img/` | The GUC logos and the illustration behind the log-in screen. |
| `docs/REPORT.pdf` | The 3-page design report, with screenshots of every part. |
---

## ✨ What it does

One laptop runs a **Java** server. Every phone on the same Wi-Fi opens a **JavaScript** web app in its browser (nothing to install) and chats in real time: privately or in groups, on either of two application-layer protocols.

Screenshots of every part (login, both protocols, the live pop-ups, group chat, offline sync and the metrics dashboard) are in the [design report](docs/REPORT.pdf).

---

## ✅ Requirements checklist

| Requirement | How we meet it | Where in the code |
|---|---|---|
| Many simultaneous clients, bi-directional | One thread per WebSocket client and per HTTP request | `WsServer`, `HttpApi` |
| No message loss | Client outbox until ACK · server writes to disk before ACK | `client/js/core.js`, `ChatStore.send()` |
| No duplication | Server ignores a repeated `(sender, id)` · client ignores a `seq` it already shows | `ChatStore.send()`, `core.js onMessage()` |
| Instant sync after being offline | Every reconnect sends `lastSeq`, receives everything after it | `ChatStore.after()`, `protocol-*.js` |
| Two application-layer protocols | **A:** JSON over HTTP long polling · **B:** LCP/1, our own, over WebSocket | `protocols/http`, `protocols/lcp` |
| Exact message encapsulation | Percent-encoded LCP fields · JSON escaping · multi-line message box | `TextProtocol`, `Json`, `index.html` |
| Real-time server metrics | Dashboard refreshed every second | `Metrics`, `client/dashboard.html` |
| Closed sockets handled gracefully | Phones PING every 4 s; a socket silent for 10 s is dropped alone | `WsServer.Connection` |
| ⭐ Extra 1: registration + persistent storage | Salted SHA-256 passwords · history survives restarts, shows on any device | `ChatStore`, `data/` |
| ⭐ Extra 2: group chat | One stored copy per group message · `canSee()` decides who receives it | `ChatStore.createGroup()` |

---

## 🚀 Run it

**You need:** a JDK 17 or newer on the laptop (`java -version`, `javac -version`) and a browser on each phone.

```bash
git clone https://github.com/mohamedashraf156/Networks-project.git
cd Networks-project
```

1. Put the laptop and all phones on the **same Wi-Fi** (a phone hotspot works best).
2. Start the server:
   - **Windows:** double-click `run.bat`
   - **macOS / Linux:** `./run.sh`
3. The server prints addresses such as `http://192.168.1.10:8080`. Open that address in each phone's browser.
4. On each phone: enter a user name and password → **Create account** (later: **Log in**).
5. On the laptop, open **`http://localhost:8080/dashboard.html`** for the live metrics.

<details>
<summary><b>Options and troubleshooting</b></summary>

- `run.bat 9000 9001` (or `./run.sh 9000 9001`) changes the ports (HTTP, WebSocket). `--no-persist` keeps everything in RAM only.
- To wipe all accounts and messages, stop the server and delete the `data/` folder.
- **A phone cannot connect?**
  - Windows firewall: when Java first starts, click **Allow access** (Private and Public). TCP ports 8080 and 8081 must be open.
  - Use the Wi-Fi adapter's address, not a VirtualBox / VMware / WSL one.
  - University and guest networks often block device-to-device traffic ("client isolation"). Use a phone hotspot.
  - Open the page with `http://`, not `https://`.

</details>

---

## 🔌 The two protocols

Both protocols feed the same message store, so a phone on protocol A can chat with a phone on protocol B. Switch live with the **Protocol** drop-down in the app.

| | **A — JSON over HTTP** | **B — LCP/1 over WebSocket** (our own) |
|---|---|---|
| Send | `POST /api/send {"token","id","to","text"}` → `{"seq","ts"}` | `SEND\|id\|to\|text` → `ACK\|id\|seq\|ts` |
| Receive | `GET /api/poll?token=…&after=SEQ` (held up to 6 s) | server pushes `MSG\|seq\|id\|from\|to\|ts\|text` |
| Connection | new request per send and per poll | one persistent socket, `AUTH\|token\|lastSeq` once |
| Bytes per delivered message | 116 + ≈ 290 of HTTP headers | 91 |
| Latency (avg, measured) | 2.13 ms | 0.38 ms (≈ 5.6× faster) |

Full field meanings and rules: [design report, section 3](docs/REPORT.pdf) and the top comment of `server/src/chat/protocols/lcp/TextProtocol.java`.

---

## 🗂️ Project structure

```
server/src/chat/                    Java server (package = folder)
├── Main.java                       entry point, prints the LAN addresses
├── ChatServer.java                 wires store + metrics + both protocols
├── core/ChatStore.java             users, groups, messages: order, no duplicates, saving to disk
├── core/Message.java               one message and its two encodings
├── protocols/http/HttpApi.java     protocol A (+ accounts, web page, /metrics)
├── protocols/lcp/WsServer.java     protocol B: TCP sockets, WebSocket handshake + framing
├── protocols/lcp/TextProtocol.java protocol B line format
├── metrics/Metrics.java            live counters and per-second rates
├── util/Json.java                  minimal JSON reader / writer
└── perf/LoadTest.java              performance measurements
client/                             JavaScript web app (served to the phones)
├── index.html · style.css          screens and design
├── js/core.js                      state, outbox (no loss), receiving (no duplicates)
├── js/protocol-http.js             protocol A, phone side
├── js/protocol-lcp.js              protocol B, phone side
├── js/ui.js                        login, contacts, groups, chat screen
├── js/toast.js                     live network pop-ups (TCP handshake, ACK, …)
├── dashboard.html                  live server metrics
└── img/                            GUC logos and the login illustration
docs/                               design report (PDF) and its images
run.bat · run.sh                    compile and start the server
```

---

## 📊 Performance

Measured with `perf/LoadTest.java` (≈ 20-character messages, one laptop, loopback):

| Metric | Result |
|---|---|
| Latency, protocol A vs B (300 messages) | 2.13 ms vs **0.38 ms** average |
| Group delivery to 2 / 10 / 25 / 50 members | 0.33 / 0.41 / 0.75 / 0.81 ms |
| Persistence on vs off (5000 messages) | 49 751 vs 74 481 messages/s |

Re-run it yourself:

```bash
javac -d out -sourcepath server/src server/src/chat/perf/LoadTest.java
java -cp out chat.perf.LoadTest                 # all tests, private local server
java -cp out chat.perf.LoadTest 192.168.1.10    # against a running server, over Wi-Fi
```

---

## ⚠️ Known limitations

- Plain HTTP / WebSocket on the LAN (no TLS); passwords are stored as salted SHA-256 hashes.
- Storage is append-only text files loaded into memory at start-up: fine for a class demo, not for millions of messages.
- Group members are fixed when the group is created.

<div align="center"><sub>Made by Team WE CHAT · Mohamed · Maryam · Nada · Mariam</sub></div>
