# WE CHAT · LAN Chat — Real-Time Client-Server Messaging (CSEN 503)
Our TA: Hana Aly

Course : Networks CSEN 503


Mohamed Ashraf   T-6


Maryam Mohamed   T-6


Nada Hesham      T-33


Mariam el gazzaz T-33
<img width="1049" height="741" alt="image" src="https://github.com/user-attachments/assets/f0c74656-d7ce-428b-aa96-bc9fa899011e" />


<img width="500" height="500" alt="image" src="https://github.com/user-attachments/assets/f0c74656-d7ce-428b-aa96-bc9fa899011e" />

**WE CHAT** is the app's name; *LAN Chat* says what it is.

Repository: <https://github.com/mohamedashraf156/Networks-project>

```
git clone https://github.com/mohamedashraf156/Networks-project.git
```

One laptop runs a **Java** server; every phone on the same Wi-Fi opens a **JavaScript** web app (HTML/CSS/JS) and chats in real time.
Server: Java (JDK 17 or newer). Client: plain JavaScript in the browser. **No external libraries, no build tool**; phones need no install.

- Design report: [`docs/REPORT.md`](docs/REPORT.md) / [`docs/REPORT.pdf`](docs/REPORT.pdf)
- Team: Mohamed, Maryam, Nada, Mariam

## Features

| Requirement | Where |
|---|---|
| Many simultaneous clients, bi-directional chat | thread per client in `WsServer`, thread per request in `HttpApi` |
| Instant sync after being offline, no loss, no duplicates | `core/ChatStore.java` (seq numbers + message ids) and the outbox in `client/js/core.js` |
| Two application-layer protocols | **A:** JSON over HTTP long polling (`protocols/http`, `client/js/protocol-http.js`) · **B:** our LCP over WebSocket (`protocols/lcp`, `client/js/protocol-lcp.js`) |
| Exact message encapsulation (multi-line, any character) | percent-encoded LCP fields / JSON escaping; multi-line message box in `client/index.html` |
| Live server metrics | `metrics/Metrics.java`, `GET /metrics`, `client/dashboard.html` |
| Closed / vanished sockets never disturb others | `WsServer` `Connection.run()` / `close()`, 10 s heartbeat timeout |
| Extra 1: registration + persistent storage, full history on any device | `core/ChatStore.java` → `data/` |
| Extra 2: group chat | `ChatStore.createGroup`, recipients starting with `#` |
| Performance measurements | `perf/LoadTest.java` |

## Run it

1. Install a JDK (17+). Check with `java -version` and `javac -version`.
2. Connect the laptop and all phones to the **same Wi-Fi** (a phone hotspot works well).
3. Start the server from the project folder:
   - Windows: double-click `run.bat` (or run it in a terminal)
   - macOS / Linux: `./run.sh`
4. The server prints addresses such as `http://192.168.1.10:8080`. Type that address into each phone's browser.
5. On each phone: enter a user name and password, press **Create account**. Later visits use **Log in**.
6. Open `http://localhost:8080/dashboard.html` on the laptop for the live metrics.

Options: `run.sh 9000 9001` changes the ports (HTTP, WebSocket). `run.sh --no-persist` keeps everything in RAM only.
To wipe all accounts and messages, stop the server and delete the `data/` folder.

### If a phone cannot connect

- Windows firewall: when Java first starts, click **Allow access** (tick *Private* and *Public*). Ports 8080 and 8081 (TCP) must be open.
- Use the address of the Wi-Fi adapter, not a VirtualBox/VMware/WSL one.
- University and guest networks often block device-to-device traffic ("client isolation"). Use a phone hotspot instead.
- The page must be opened with `http://`, not `https://`.

## Project structure

```
server/src/chat/                       the Java server (package = folder)
  Main.java                            entry point: reads arguments, prints the LAN addresses
  ChatServer.java                      wires store + metrics + both protocols together
  core/ChatStore.java                  users, groups, messages: ordering, no duplicates, saving to disk
  core/Message.java                    one chat message and its two encodings
  protocols/http/HttpApi.java          protocol A: JSON over HTTP long polling (+ accounts, page, /metrics)
  protocols/lcp/WsServer.java          protocol B transport: TCP sockets, WebSocket handshake + framing
  protocols/lcp/TextProtocol.java      protocol B format: LCP lines and field encoding
  metrics/Metrics.java                 live counters and per-second rates
  util/Json.java                       minimal JSON reader / writer
  perf/LoadTest.java                   performance measurements for the report
client/                                the phone web app in JavaScript + HTML/CSS (sent to the browser by the server)
  index.html, style.css                screens and look
  js/core.js                           shared state, outbox (no loss), receiving (no duplicates)
  js/protocol-http.js                  protocol A, client side
  js/protocol-lcp.js                   protocol B, client side
  js/ui.js                             login, contacts, groups, drawing the chat
  js/toast.js                          live network pop-ups (TCP handshake, ACK, message, connection lost)
  dashboard.html                       live server metrics page
  img/                                 GUC logos and the login illustration (phone + laptop sizes)
docs/REPORT.md, REPORT.pdf             3-page design report
run.bat, run.sh                        compile + start the server
```

## How it works (short version)

- **One store, two doors.** `ChatStore.send()` is the only way a message enters the system. `HttpApi` and `WsServer` are two different "doors" to it, so a user on protocol A can chat with a user on protocol B.
- **Sequence numbers.** The server numbers messages 1, 2, 3… Each client remembers the highest number it has (`lastSeq`). On every (re)connect it asks for "everything after `lastSeq`" — that is the offline sync.
- **No loss.** A typed message waits in the phone's *outbox* (localStorage) until the server confirms it; it is re-sent after reconnecting. The server writes the message to disk before confirming.
- **No duplicates.** Each message carries a random id chosen by the sender. The server remembers `(sender, id)` and ignores repeats; the client also ignores any `seq` it has already shown.
- **Protocol A** — `POST /api/send` to send, `GET /api/poll?after=N` to receive. The poll request is held open by the server (up to 6 s) until a message arrives (long polling).
- **Protocol B (LCP)** — one text line per message inside a WebSocket frame: `SEND|id|to|text`, `MSG|seq|id|from|to|ts|text`, `ACK|id|seq|ts`, `AUTH|token|lastSeq`. Fields are percent-encoded so `|` can never appear inside a field. Full grammar: top of `protocols/lcp/TextProtocol.java`.
- **Closed sockets.** Each WebSocket client has its own thread. Any I/O error or 10 s of silence (phones PING every 4 s) ends only that thread; `close()` removes the client from the list.

## Before the evaluation (from the rubric)

- Set every phone's **auto-lock to 10 minutes**. A locked phone drops its connection.
- Do one full test run with the **same laptop, phones and hotspot** you will use on the day.
- Start fresh: stop the server and delete `data/`, then each member registers again.

## Demo script (under 5 minutes, follows the rubric order)

1. Start the server, open the dashboard on the laptop. All four phones open the address → *Active connections* = 4. One phone closes the tab and reopens it: it rejoins without logging in again.
2. Circle: Mohamed → Maryam → Nada → Mariam → Mohamed. Then a short back-and-forth between two phones; the other phones' chats stay empty.
3. Encapsulation: paste a message with Arabic, quotes, `{}`, `|`, `\`, a typed `\n` and several lines (Shift+Enter on a laptop, Enter on a phone). It arrives exactly as typed.
4. Airplane mode on Nada. Mohamed sends 1, 2, 3. Airplane mode off without touching the app: 1, 2, 3 appear in about a second, no gaps, no repeats.
5. Switch a phone to **A: JSON over HTTP** in the drop-down and repeat send / receive / airplane mode.
6. Group with everyone; put one member in airplane mode, send, bring it back.
7. Close one phone's tab: the dashboard drops by 1 (airplane mode: within 10 s). The others keep chatting.
8. Restart the server: phones reconnect by themselves and all history is still there. Log in as the same user on another device: same history.

## Performance tests

```
javac -d out -sourcepath server/src server/src/chat/perf/LoadTest.java
java -cp out chat.perf.LoadTest                 # everything, on a private local server
java -cp out chat.perf.LoadTest 192.168.1.10    # latency + scalability against the running server, over Wi-Fi
```

The phone client also shows the live send→ack time next to the protocol selector; use it for near/far Wi-Fi comparisons.

## Rebuilding the report PDF

```
pandoc docs/REPORT.md -s --metadata title=" " -c report.css -o docs/REPORT.html
```

Then open `docs/REPORT.html` in Chrome → Print → Save as PDF (A4, default margins).

## Known limitations

- Traffic is plain HTTP/WebSocket (no TLS); passwords are stored as salted SHA-256 hashes.
- Storage is append-only text files, loaded fully into memory at start-up — fine for a class demo, not for millions of messages.
