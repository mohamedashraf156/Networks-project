/*
 * ui.js - everything the user sees and clicks: login, contacts, groups, chat screen.
 * It only talks to the network through core.js (queueMessage, startTransport, ...).
 */

// ---------------------------------------------------------------- login / register
// Log in, or create the account first when "register" is true
async function login(register) {
  // Read the name and password from the form
  const user = $('user').value.trim(), pass = $('pass').value;
  $('loginError').textContent = '';
  try {
    if (register) {
      // Create the account first, then log in with it
      const r = await api('/api/register', { user, pass });
      if (r.status !== 200) return $('loginError').textContent = r.data.error;
    }
    const r = await api('/api/login', { user, pass });
    if (r.status !== 200) return $('loginError').textContent = r.data.error;
    S.token = r.data.token; S.me = user;
    // Save in the browser so a page refresh stays logged in
    localStorage.setItem('chat.token', S.token);
    localStorage.setItem('chat.user', S.me);
    startApp();
  } catch (e) {
    $('loginError').textContent = 'Cannot reach the server';
  }
}
// Stop the connection, forget the token and reload the page
function logout() {
  stopTransport();
  localStorage.removeItem('chat.token');
  location.reload();
}
// Show the chat screen and start everything.
async function startApp() {
  $('login').hidden = true; $('app').hidden = false;
  $('meName').textContent = S.me;
  $('proto').value = S.proto;
  S.outbox = JSON.parse(localStorage.getItem('chat.outbox.' + S.me) || '[]');
  try { S.wsPort = (await (await fetch('/api/config')).json()).wsPort; } catch (e) { /* keep default */ }
  // Load the list of users and groups.
  loadContacts();
  setInterval(loadContacts, 4000);                              // notice new users and groups
  setInterval(() => S.online && flushOutbox(false), 3000);      // retry anything still unconfirmed
  startTransport();
}

// ---------------------------------------------------------------- contacts and groups
async function loadContacts() {
  try {
    const r = await fetch('/api/contacts?token=' + S.token);
    // 401 = token no longer valid
    if (r.status === 401) return logout();
    const d = await r.json();
    S.users = d.users.filter(u => u !== S.me);
    S.groups = d.groups;
    render();
  } catch (e) { /* offline */ }
}
// Open the "new group" popup with one checkbox per user
function openGroupDialog() {
  $('groupName').value = ''; $('groupError').textContent = '';
  const box = $('groupMembers'); box.innerHTML = '';
  for (const u of S.users) {
    const label = document.createElement('label');
    const cb = document.createElement('input');
    cb.type = 'checkbox'; cb.value = u;
    label.append(cb, u); box.append(label);
  }
  $('groupDlg').showModal();
}

async function createGroup(e) {
  e.preventDefault();
  const members = [...document.querySelectorAll('#groupMembers input:checked')].map(c => c.value);
  const r = await api('/api/group', { token: S.token, name: $('groupName').value.trim(), members: members.join(',') });
  if (r.status !== 200) return $('groupError').textContent = r.data.error;
  $('groupDlg').close();
  // Refresh the list, then open the new group chat
  await loadContacts();
  openConv(r.data.name);
}

// ---------------------------------------------------------------- drawing the screen
const timeOf = ts => new Date(ts).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
// Open a chat: clear its unread count and enable the message box.
function openConv(name) {
  S.current = name; S.unread.delete(name);
  document.body.classList.add('in-chat');
  $('text').disabled = $('sendBtn').disabled = false;
  render(); $('text').focus();
}

function el(tag, cls, text) {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  if (text !== undefined) e.textContent = text;   // textContent, never innerHTML: no HTML injection
  return e;
}

/** A stable colour (0-359) for a name, so Mohamed is always the same colour on every phone. */
const hueOf = name => [...name].reduce((h, c) => (h * 31 + c.charCodeAt(0)) % 360, 7);
let drawnChat = null, drawn = new Set();       // which messages are already on screen
// Redraws the contact list and the open chat
function render() {
  // --- conversation list: groups first, then users ---
  // Groups first, then users. Chats that already have messages are kept too.
  const names = [...S.groups.map(g => g.name), ...S.users];
  for (const c of S.convs.keys()) if (!names.includes(c)) names.push(c);
  const list = $('convList'); list.innerHTML = '';
  for (const name of names) {
    const msgs = S.convs.get(name) || [];
    const last = msgs[msgs.length - 1];
    const li = el('li', name === S.current ? 'active' : '');
    const isGroup = name.startsWith('#');
    const av = el('div', 'avatar' + (isGroup ? ' group' : ''), isGroup ? '#' : name[0].toUpperCase());
    av.style.setProperty('--h', hueOf(name));      // each person keeps the same avatar colour
    li.append(av);
    const info = el('div', 'info');
    info.append(el('div', '', name));
    info.append(el('div', 'preview', last ? (last.from === S.me ? 'You: ' : '') + last.text : 'No messages yet'));
    li.append(info);
    // Badge with the number of unread messages.
    if (S.unread.get(name)) li.append(el('span', 'badge', S.unread.get(name)));
    li.onclick = () => openConv(name);
    list.append(li);
  }
  if (!names.length) list.append(el('li', 'muted', 'No other users yet. Ask a teammate to register.'));

  // --- open conversation ---
  if (!S.current) return;
  const group = S.groups.find(g => g.name === S.current);
  $('chatTitle').textContent = S.current;
  $('chatSub').textContent = group ? group.members.join(', ') : 'Private chat';
  const log = $('log'); log.innerHTML = '';
  // Only messages that were not on screen before get the "pop in" animation.
  const sameChat = drawnChat === S.current;
  if (!sameChat) { drawnChat = S.current; drawn = new Set(); }
  const addBubble = (m, pending) => {
    const mine = m.from === S.me;
    const b = el('div', 'bubble' + (mine ? ' mine' : '') + (pending ? ' pending' : ''));
    if (sameChat && !drawn.has(m.id)) b.classList.add('enter');
    drawn.add(m.id);
    // In a group, show who sent the message
    if (group && !mine) b.append(el('div', 'who', m.from));
    // Shown left-to-right, exactly like it looked in the typing box. Arabic words still render
    // correctly; a right-to-left layout made mixed Arabic + English messages look reordered.
    b.append(el('div', 'text', m.text));
    b.append(el('div', 'time', pending ? 'sending…' : timeOf(m.ts)));
    log.append(b);
  };
  // First the confirmed messages...
  for (const m of S.convs.get(S.current) || []) addBubble(m, false);
  // ...then the unconfirmed ones, shown as "sending"
  for (const o of S.outbox) if (o.to === S.current) addBubble({ id: o.id, from: S.me, text: o.text, ts: o.ts }, true);
  // scroll down to the newest message
  log.scrollTop = log.scrollHeight;
}

// ---------------------------------------------------------------- wiring
$('loginForm').onsubmit = e => { e.preventDefault(); login(false); };
$('registerBtn').onclick = () => login(true);
$('logoutBtn').onclick = logout;
$('backBtn').onclick = () => { S.current = null; document.body.classList.remove('in-chat'); render(); };
$('newGroupBtn').onclick = openGroupDialog;
$('groupCancel').onclick = () => $('groupDlg').close();
$('groupForm').onsubmit = createGroup;
$('sendForm').onsubmit = e => {
  e.preventDefault();
  const text = $('text').value;                   // sent exactly as typed: no trimming, newlines kept
  if (!text.trim() || !S.current) return;         // ...but a message of only spaces is not sent
  $('text').value = '';
  growBox();
  queueMessage(S.current, text);
};
// Message box: on a computer Enter sends and Shift+Enter starts a new line.
// On a phone Enter starts a new line and the Send button sends.
const touchScreen = matchMedia('(pointer: coarse)').matches;
$('text').addEventListener('keydown', e => {
  if (e.key === 'Enter' && !e.shiftKey && !touchScreen) { e.preventDefault(); $('sendForm').requestSubmit(); }
});
/** Lets the message box grow with the text (up to 5 lines). */
function growBox() {
  const t = $('text');
  t.style.height = 'auto';
  t.style.height = Math.min(t.scrollHeight, 120) + 'px';
}
$('text').addEventListener('input', growBox);
$('proto').onchange = e => {                      // switch protocol live, keeping lastSeq
  stopTransport();
  S.proto = e.target.value; S.rtts = []; $('rtt').textContent = '';
  localStorage.setItem('chat.proto', S.proto);
  startTransport();
};
// Already logged in (token saved)? Skip the login screen.
if (S.token && S.me) startApp();
