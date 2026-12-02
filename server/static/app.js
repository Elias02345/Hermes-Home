"use strict";
// Text from devices only ever becomes text nodes, never markup.

const DE = {
  "People": "Personen", "People appear here after their voice was learned on a display.": "Personen erscheinen hier, sobald ihre Stimme an einem Display eingelernt ist.",
  "Continues this conversation": "Führt dieses Gespräch weiter", "own conversation on the display": "eigenes Gespräch am Display", "May operate Hermes by voice": "Darf Hermes per Sprache bedienen",
  "Switch model, new conversation and so on. Linked people may by default.": "Modellwechsel, neues Gespräch usw. Verknüpfte Personen dürfen es von sich aus.", "Forget": "Vergessen", "Forget this person?": "Diese Person vergessen?",
  "The voice profile on the displays stays; link and rights are deleted.": "Das Stimmprofil auf den Displays bleibt; Verknüpfung und Rechte werden gelöscht.",
  "What you say at a display then continues the same conversation you have in the chat, and the other way round. Anyone in the room hears the answers.": "Was du am Display sagst, führt dann dasselbe Gespräch wie im Chat weiter und umgekehrt. Wer im Raum ist, hört die Antworten mit.",
  "No chat found. Write to Hermes once, for example on Telegram. Displays must use the same Hermes profile.": "Kein Chat gefunden. Schreib Hermes einmal, zum Beispiel in Telegram. Die Displays müssen dasselbe Hermes-Profil nutzen.", "last seen": "zuletzt",
  "Graphics card": "Grafikkarte", "Recognition": "Spracherkennung", "Speech": "Stimme", "Who speaks": "Wer spricht", "on": "auf", "memory": "Speicher", "load": "Auslastung", "driver": "Treiber", "for 3 s of speech": "für 3 s Sprache",
  "App updates": "App-Updates", "Available version": "Verfügbare Version", "none yet": "noch keine", "Install by itself at night": "Nachts von selbst installieren", "from": "von", "to": "bis", "o'clock": "Uhr", "Check now": "Jetzt prüfen", "Upload an APK": "APK hochladen",
  "Version of this APK, e.g. 0.4.0": "Version dieser APK, z. B. 0.4.0", "Displays only accept an APK signed like the installed app.": "Displays nehmen nur eine APK mit derselben Signatur wie die installierte App an.", "Update the app": "App aktualisieren", "update available": "Update verfügbar",
  "A newer server version is available": "Eine neuere Serverversion ist verfügbar", "Uploaded": "Hochgeladen", "source": "Quelle", "Language": "Sprache", "like the phone": "wie das Handy", "Wake words (comma)": "Aktivierungswörter (Komma)", "Name alone is enough": "Name allein genügt",
  "automatic ": "automatisch", "device": "Gerät", "server": "Server", "cores": "Kerne", "through the server": "über den Server", "direct": "direkt", "Update": "Update", "Wake word": "Aktivierungswort",
  "Displays": "Displays", "Server": "Server", "Log": "Protokoll", "Account": "Konto", "Wake word learned": "Aktivierungswort gelernt", "own recordings": "eigene Aufnahmen", "from daily use": "aus dem Alltag", "Music app (e.g. amazon music)": "Musik-App (z. B. amazon music)", "Hints and small pleasures": "Hinweise und kleine Freuden", "The old token stops working. Continue?": "Der alte Token gilt dann nicht mehr. Fortfahren?", "New token": "Neuer Token", "Create token": "Token erzeugen", "Token, shown only now": "Token, wird nur jetzt angezeigt", "Remove access": "Zugang entfernen", "Remove the access of Home Assistant?": "Den Zugang von Home Assistant entfernen?", "Connected. Every display is a device with a speaker, sensors and switches.": "Verbunden. Jedes Display ist ein Gerät mit Lautsprecher, Sensoren und Schaltern.", "Brings every display into Home Assistant as a speaker, with sensors and switches. Install the integration with HACS and enter the address of this server and the token.": "Bringt jedes Display als Lautsprecher mit Sensoren und Schaltern in Home Assistant. Die Integration über HACS installieren und die Adresse dieses Servers und den Token eintragen.", "Sign in": "Anmelden", "Password": "Passwort", "Sign out": "Abmelden",
  "Sign out everywhere": "Überall abmelden", "Set up Hermes Home": "Hermes Home einrichten", "Setup code": "Einrichtungscode", "New password": "Neues Passwort",
  "Repeat password": "Passwort wiederholen", "Current password": "Aktuelles Passwort", "Change password": "Passwort ändern", "Continue": "Weiter",
  "On the host, run this in the server folder to see the code:": "Auf dem Host im Serverordner ausführen, um den Code zu sehen:",
  "At least 10 characters.": "Mindestens 10 Zeichen.", "The passwords differ.": "Die Passwörter sind verschieden.", "Wrong password.": "Falsches Passwort.",
  "Wrong code.": "Falscher Code.", "Too many attempts. Wait five minutes.": "Zu viele Versuche. Warte fünf Minuten.", "Add display": "Display hinzufügen",
  "Announce": "Durchsage", "Hermes connected": "Hermes verbunden", "Hermes not connected": "Hermes nicht verbunden",
  "The Hermes plugin dials in by itself. Check that the server address and the shared secret are set in the Hermes profile and restart the gateway.":
    "Das Hermes-Plugin meldet sich von selbst. Prüfe, ob Serveradresse und gemeinsames Geheimnis im Hermes-Profil stehen, und starte das Gateway neu.",
  "No displays yet": "Noch keine Displays", "Add the first one and scan the code with the phone.": "Füge das erste hinzu und scanne den Code mit dem Handy.",
  "Pairing code": "Kopplungscode", "Scan with the phone's camera, or type address and code in the app under Hermes.": "Mit der Handykamera scannen oder Adresse und Code in der App unter „Hermes“ eintippen.",
  "Address": "Adresse", "Valid for": "Gültig noch", "expired": "abgelaufen", "New code": "Neuer Code", "Close": "Schließen", "Cancel": "Abbrechen", "Save": "Speichern",
  "Other address (reverse proxy)": "Andere Adresse (Reverse Proxy)", "Display paired": "Display gekoppelt", "offline": "offline", "online": "online", "no room": "kein Raum",
  "Battery": "Akku", "charging": "lädt", "Temperature": "Temperatur", "Voltage": "Spannung", "Screen": "Bildschirm", "Playing": "Wiedergabe", "Device": "Gerät", "App": "App",
  "Running since": "Läuft seit", "Volume": "Lautstärke", "Brightness": "Helligkeit", "root": "Root", "no root": "kein Root", "device control": "Gerätesteuerung", "no device control": "keine Gerätesteuerung",
  "microphone off": "Mikrofon aus", "voice server": "Sprachserver", "speech on device": "Sprache auf dem Gerät", "Dashboard": "Dashboard", "Screen off": "Bildschirm aus",
  "Play": "Abspielen", "Pause": "Pause", "Next": "Weiter", "Previous": "Zurück", "Settings": "Einstellungen", "Rename": "Umbenennen", "Restart": "Neu starten", "Remove": "Entfernen",
  "Name": "Name", "Room": "Raum", "Remove this display?": "Dieses Display entfernen?", "It loses access at once. To use it again, pair it anew.": "Es verliert sofort den Zugang. Zum Weiterbenutzen neu koppeln.",
  "Restart the phone?": "Handy neu starten?", "The display is back after about a minute.": "Das Display ist nach etwa einer Minute wieder da.", "What should be said?": "Was soll gesagt werden?",
  "Speak": "Ansagen", "Nothing selected.": "Nichts ausgewählt.", "Done": "Erledigt", "Saved": "Gespeichert", "Connection lost": "Verbindung verloren", "Voice": "Stimme", "Speed": "Tempo",
  "Voice volume": "Lautstärke der Stimme", "Chimes": "Signaltöne", "Wake word threshold": "Wake-Word-Schwelle", "Wake word in text, too": "Wake-Word auch im Text", "Follow-up without wake word": "Nachfragen ohne Wake-Word",
  "Pause that ends a sentence": "Pause bis zum Satzende", "Echo cancellation": "Echo unterdrücken", "Use voice server": "Sprachserver nutzen", "Dim after": "Abdunkeln nach", "Black after": "Schwarz nach",
  "Red night clock": "Rote Uhr bei Nacht", "Glass": "Glas", "plain": "schlicht", "blur": "Blur", "liquid": "Liquid", "Orientation": "Ausrichtung", "free": "frei", "portrait": "hoch", "landscape": "quer",
  "Charge limit (root)": "Ladelimit (Root)", "Charge up to": "Laden bis", "Voice server": "Sprachserver", "ready": "bereit", "loading models": "lädt Modelle", "switched off": "ausgeschaltet", "failed": "fehlgeschlagen",
  "Displays connected": "Verbundene Displays", "Time per second of speech": "Rechenzeit je Sekunde Ton", "Memory": "Speicher", "Version": "Version", "Uptime": "Laufzeit", "Quality": "Qualität",
  "automatic": "automatisch", "steps": "Schritte", "Try the voice": "Stimme ausprobieren", "Hello, I am Hermes.": "Hallo, ich bin Hermes. So klinge ich.", "Running requests": "Laufende Anfragen",
  "Nothing said is logged.": "Gesprochenes wird nie protokolliert.", "Forgot it? On the host:": "Vergessen? Auf dem Host:", "The app is too old for this.": "Die App ist dafür zu alt.", "Language": "Sprache",
};
let lang = localStorage.getItem("lang") || (navigator.language.startsWith("de") ? "de" : "en");
const t = s => lang === "de" ? DE[s] || s : s;

function h(tag, props, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v === undefined || v === null || v === false) continue;
    if (k.startsWith("on")) e.addEventListener(k.slice(2), v);
    else if (k === "class") e.className = v;
    else if (k in e && k !== "list") e[k] = v;
    else e.setAttribute(k, v === true ? "" : v);
  }
  e.append(...kids.flat(9).filter(x => x !== null && x !== undefined && x !== false));
  return e;
}
const PATHS = { prev: "M18 5l-9 7 9 7zM6 5v14", play: "M8 5l11 7-11 7z", pause: "M8 5v14M16 5v14", next: "M6 5l9 7-9 7zM18 5v14", x: "M6 6l12 12M18 6L6 18" };
function icon(name) {
  const s = document.createElementNS("http://www.w3.org/2000/svg", "svg"), p = document.createElementNS(s.namespaceURI, "path");
  s.setAttribute("viewBox", "0 0 24 24"); s.setAttribute("aria-hidden", "true");
  p.setAttribute("d", PATHS[name]); p.setAttribute("fill", "none"); p.setAttribute("stroke", "currentColor"); p.setAttribute("stroke-width", "1.8");
  p.setAttribute("stroke-linecap", "round"); p.setAttribute("stroke-linejoin", "round"); s.append(p); return s;
}
const $ = id => document.getElementById(id);
let toastTimer;
function toast(s) { const e = $("toast"); e.textContent = s; e.classList.add("show"); clearTimeout(toastTimer); toastTimer = setTimeout(() => e.classList.remove("show"), 2600); }

async function api(method, path, body, raw) {
  let r;
  try {
    r = await fetch("/api/" + path, { method, headers: { "X-Hermes-Home": "1", "Content-Type": "application/json" }, body: method === "GET" || method === "DELETE" ? undefined : JSON.stringify(body || {}), credentials: "same-origin" });
  } catch { return { error: t("Connection lost") }; }
  if (r.status === 401) { start(); return { error: "401" }; }
  if (raw && r.ok) return r.blob();
  const m = await r.json().catch(() => ({ error: r.statusText }));
  if (r.status === 429) m.error = t("Too many attempts. Wait five minutes.");
  return m;
}

// ---- dialogs ----

let onClose = null;
function dialog(title, ...kids) {
  const opener = document.activeElement;
  const box = h("div", { class: "card dialog stack", role: "dialog", "aria-modal": "true", "aria-label": title },
    h("div", { class: "row" }, h("h2", { class: "grow" }, title), h("button", { class: "icon", "aria-label": t("Close"), onclick: closeDialog }, icon("x"))), ...kids);
  const back = h("div", { class: "back", onmousedown: e => { if (e.target === back) closeDialog(); } }, box);
  $("layer").replaceChildren(back);
  onClose = () => opener && opener.isConnected && opener.focus();
  (box.querySelector("input, textarea, button.primary") || box.querySelector("button")).focus();
  return box;
}
function closeDialog() { if (!$("layer").firstChild) return; $("layer").replaceChildren(); clearInterval(pairTimer); const f = onClose; onClose = null; f && f(); }
document.addEventListener("keydown", e => {
  if (e.key === "Escape") closeDialog();
  const box = $("layer").querySelector(".dialog");
  if (e.key === "Tab" && box) {
    const f = [...box.querySelectorAll("button, input, select, textarea")].filter(x => !x.disabled);
    if (e.shiftKey && document.activeElement === f[0]) { e.preventDefault(); f[f.length - 1].focus(); }
    else if (!e.shiftKey && document.activeElement === f[f.length - 1]) { e.preventDefault(); f[0].focus(); }
  }
});
function confirmBox(title, text, label, run) {
  dialog(title, h("p", { class: "dim" }, text), h("div", { class: "row end" }, h("button", { onclick: closeDialog }, t("Cancel")),
    h("button", { class: "danger solid", onclick: async e => { e.target.disabled = true; await run(); closeDialog(); refresh(); } }, label)));
}

// ---- sign in ----

function frame(title, ...kids) { $("app").replaceChildren(h("main", { class: "card login stack" }, h("img", { src: "/icon.svg", alt: "" }), h("h1", {}, title), ...kids)); }
function form(fields, label, submit) {
  const err = h("p", { class: "error", role: "alert" });
  const f = h("form", { class: "stack", onsubmit: async e => {
    e.preventDefault(); err.textContent = ""; b.disabled = true;
    const x = await submit(Object.fromEntries(new FormData(f))); b.disabled = false;
    if (x) err.textContent = x;
  } }, fields.map(([name, text, type, ac]) => h("label", {}, t(text), h("input", { name, type, required: true, autocomplete: ac || "off" }))), err);
  const b = h("button", { class: "primary" }, t(label)); f.append(b);
  return f;
}
const ERR = { "wrong password": "Wrong password.", "wrong code": "Wrong code.", "password too short": "At least 10 characters." };
const say = m => m.error ? t(ERR[m.error] || m.error) : "";

async function start() {
  clearInterval(timer); closeDialog();
  const me = await api("GET", "me");
  document.documentElement.lang = lang;
  if (me.error) { frame("Hermes Home", h("p", { class: "dim" }, me.error), h("button", { onclick: start }, t("Continue"))); return; }
  if (me.auth) return shell();
  if (me.setup) {
    frame(t("Set up Hermes Home"), h("p", { class: "dim" }, t("On the host, run this in the server folder to see the code:")), h("p", {}, h("code", {}, "docker compose exec server python main.py setup-code")),
      form([["code", "Setup code", "text"], ["password", "New password", "password", "new-password"], ["again", "Repeat password", "password", "new-password"]], "Continue", async v => {
        if (v.password !== v.again) return t("The passwords differ.");
        const m = await api("POST", "setup", v); if (m.error) return say(m); start();
      }));
  } else frame("Hermes Home", form([["password", "Password", "password", "current-password"]], "Sign in", async v => { const m = await api("POST", "login", v); if (m.error) return say(m); start(); }));
}

// ---- shell ----

let page = "Displays", timer, data = null, view, head;
function shell() {
  head = h("div", { class: "row tight grow end" });
  view = h("main", {});
  const nav = h("nav", {}, ["Displays", "People", "Server", "Log", "Account"].map(p => h("button", { onclick: () => { page = p; mark(); drawn = ""; draw(true); p === "People" ? drawPeople() : refresh(); }, "data-p": p }, t(p))));
  const mark = () => nav.querySelectorAll("button").forEach(b => b.dataset.p === page ? b.setAttribute("aria-current", "page") : b.removeAttribute("aria-current"));
  $("app").replaceChildren(h("header", {}, h("img", { src: "/icon.svg", alt: "" }), h("h1", {}, "Hermes Home"), head), nav, view);
  mark(); refresh(); timer = setInterval(() => { if (!document.hidden) refresh(); }, 5000);
}
async function refresh() {
  if (page === "Log") return drawLog();
  if (page === "People") { if (!view.querySelector("[data-people]")) drawPeople(); }
  const m = await api("GET", "overview");
  if (m.error) { if (m.error !== "401") toast(m.error); return; }
  const before = data; data = m;
  // Only redraw what changed: a button must not vanish under the finger.
  const now = JSON.stringify([page, m], (k, v) => ["uptime", "at", "running", "memory"].includes(k) ? undefined : v);
  if (now !== drawn) { drawn = now; draw(false) || (drawn = ""); }
  if (before && pairing && m.devices.filter(d => d.online).length > before.devices.filter(d => d.online).length) { pairing = false; closeDialog(); toast(t("Display paired")); }
}
let busy = false, drawn = ""; // pressed anywhere in the page; last state on screen
addEventListener("pointerdown", () => { busy = true; }); for (const e of ["pointerup", "pointercancel"]) addEventListener(e, () => setTimeout(() => { busy = false; }, 250));
function draw(force) {
  if (!view || (busy && !force)) return false;
  if (data) head.replaceChildren(h("span", { class: "chip " + (data.hermes.online ? "ok" : "warn") }, t(data.hermes.online ? "Hermes connected" : "Hermes not connected")), voiceChip());
  // Redrawing must not take the keyboard focus away from somebody.
  if (!force && view.contains(document.activeElement) && /INPUT|SELECT|TEXTAREA/.test(document.activeElement.tagName)) return false;
  const key = view.contains(document.activeElement) ? document.activeElement.dataset.k : null;
  if (page === "Displays" && data) view.replaceChildren(...displays());
  else if (page === "Server" && data) view.replaceChildren(server());
  else if (page === "Account") view.replaceChildren(account());
  else if (page === "People") view.replaceChildren(h("div", { class: "card" }));
  else if (page === "Log") view.replaceChildren(h("div", { class: "card" }));
  if (key) { const e = view.querySelector(`[data-k="${CSS.escape(key)}"]`); e && e.focus(); }
  return true;
}
function voiceChip() {
  const v = data.voice;
  if (!v.enabled) return h("span", { class: "chip" }, t("Voice server") + ": " + t("switched off"));
  return h("span", { class: "chip " + (v.ready ? "ok" : v.error ? "bad" : "warn") }, t("Voice server") + ": " + (v.ready ? t("ready") : v.error ? t("failed") : t("loading models") + " " + Math.round(v.progress * 100) + " %"));
}
const span = s => s < 3600 ? Math.floor(s / 60) + " min" : s < 172800 ? Math.floor(s / 3600) + " h" : Math.floor(s / 86400) + " d";

// ---- displays ----

function displays() {
  const out = [];
  if (!data.hermes.online) out.push(h("div", { class: "card banner stack" }, h("h2", {}, t("Hermes not connected")),
    h("p", { class: "dim" }, t("The Hermes plugin dials in by itself. Check that the server address and the shared secret are set in the Hermes profile and restart the gateway."))));
  else out.push(h("div", { class: "row end tools" }, h("button", { onclick: announce, disabled: !data.devices.some(d => d.online), "data-k": "ann" }, t("Announce")), h("button", { class: "primary", onclick: () => pair(""), "data-k": "add" }, t("Add display"))));
  if (data.hermes.online && !data.devices.length) out.push(h("div", { class: "card empty stack" }, h("h2", {}, t("No displays yet")), h("p", { class: "dim" }, t("Add the first one and scan the code with the phone."))));
  out.push(h("div", { class: "grid" }, [...data.devices].sort((a, b) => b.online - a.online).map(deviceCard)));
  return out;
}
const vnum = v => (v.match(/\d+/g) || []).slice(0, 3).reduce((a, x) => a * 1000 + +x, 0) * (1000 ** (3 - Math.min(3, (v.match(/\d+/g) || []).length)));
async function act(d, action, args, quiet) {
  const m = await api("POST", `devices/${d.id}/call`, { action, args });
  if (m.error) toast(m.error.startsWith("unknown action") ? t("The app is too old for this.") : m.error); else if (!quiet) toast(t("Done"));
  return m;
}
function slider(d, label, action, value, k) {
  const out = h("output", {}, value < 0 ? "auto" : value + " %");
  const r = h("input", { type: "range", min: 0, max: 100, value: Math.max(0, value), "aria-label": label, "data-k": d.id + k,
    oninput: () => { out.textContent = r.value + " %"; },
    onchange: async () => { r.blur(); await act(d, action, { percent: +r.value }, true); } });
  return h("div", { class: "setting" }, h("span", { class: "dim" }, label), out, r);
}
function deviceCard(d) {
  const s = d.status, room = d.room || t("no room");
  const rows = s ? [
    [t("Battery"), s.battery + " %" + (s.charging ? " · " + t("charging") : "")], s.millivolt ? [t("Voltage"), (s.millivolt / 1000).toFixed(2) + " V"] : null, [t("Temperature"), s.battery_temp + " °C"],
    [t("Screen"), s.screen], s.update ? [t("Update"), s.update] : null, s.playing ? [t("Playing"), s.playing] : null, [t("Device"), s.model + " · Android " + s.android], s.app_version ? [t("App"), s.app_version] : null, s.uptime ? [t("Running since"), span(s.uptime)] : null].filter(Boolean) : [];
  const low = s && s.millivolt && s.millivolt < 3700, c = d.caps || {}, apk = data.updates.apk;
  if (c.soc) rows.push([t("Device"), `${c.soc} · ${(c.ram / 1000).toFixed(1)} GB · ${c.cores} ${t("cores")}`]);
  if (c.wake) rows.push([t("Wake word"), c.wake.split(",").join(", ")]);
  const newer = apk && s && s.app_version && vnum(apk.version) > vnum(s.app_version);
  return h("section", { class: "card stack", "aria-label": d.name || d.id },
    h("div", { class: "row" }, h("span", { class: "dot " + (d.online ? (low ? "warn" : "on") : "") }), h("div", { class: "grow" }, h("h2", {}, d.name || d.id.slice(0, 8)), h("p", { class: "faint" }, room + " · " + t(d.online ? "online" : "offline")))),
    s && h("div", { class: "chips" }, h("span", { class: "chip " + (s.root ? "ok" : "") }, t(s.root ? "root" : "no root")), h("span", { class: "chip " + (s.control ? "ok" : "warn") }, t(s.control ? "device control" : "no device control")),
      c.learned && Object.keys(c.learned).length ? h("span", { class: "chip ok", title: Object.entries(c.learned).map(([w, x]) => `${w}: ${x.own} ${t("own recordings")}, ${x.daily} ${t("from daily use")}`).join(", ") }, t("Wake word learned") + ": " + Object.keys(c.learned).join(", ")) : null,
      c.does ? Object.entries({ stt: "Recognition", tts: "Speech", speaker: "Who speaks" }).map(([k, n]) => h("span", { class: "chip " + (c.does[k] === "server" ? "ok" : "") }, t(n) + ": " + t(c.does[k]))) : h("span", { class: "chip " + (d.voice ? "ok" : "") }, t(d.voice ? "voice server" : "speech on device")),
      newer && h("span", { class: "chip warn" }, t("update available")), s.mic === false && h("span", { class: "chip warn" }, t("microphone off"))),
    s && h("dl", {}, rows.map(([a, b]) => [h("dt", {}, a), h("dd", {}, b)])),
    s && h("div", {}, slider(d, t("Volume"), "volume_set", s.volume, "v"), s.brightness !== undefined && slider(d, t("Brightness"), "brightness_set", s.brightness, "b")),
    d.online && h("div", { class: "row tight" }, [["prev", "Previous", "media_previous"], ["play", "Play", "media_play"], ["pause", "Pause", "media_pause"], ["next", "Next", "media_next"]].map(([i, l, a]) =>
      h("button", { class: "icon", "aria-label": t(l), title: t(l), onclick: () => act(d, a), "data-k": d.id + a }, icon(i))), h("button", { onclick: () => act(d, "home"), "data-k": d.id + "h" }, t("Dashboard")), h("button", { onclick: () => act(d, "screen_off"), "data-k": d.id + "s" }, t("Screen off"))),
    h("div", { class: "row tight" },
      d.online && h("button", { class: "text", onclick: () => settings(d), "data-k": d.id + "set" }, t("Settings")),
      h("button", { class: "text", onclick: () => rename(d), "data-k": d.id + "ren" }, t("Rename")),
      newer && h("button", { class: "text", onclick: async () => { const m = await api("POST", "update", { device: d.id }); toast(m.error || t("Done")); }, "data-k": d.id + "upd" }, t("Update the app")),
      s && s.root && h("button", { class: "text", onclick: () => confirmBox(t("Restart the phone?"), t("The display is back after about a minute."), t("Restart"), () => act(d, "reboot")), "data-k": d.id + "re" }, t("Restart")),
      h("button", { class: "text danger", onclick: () => confirmBox(t("Remove this display?"), (d.name || d.id) + ". " + t("It loses access at once. To use it again, pair it anew."), t("Remove"), async () => { const m = await api("DELETE", "devices/" + d.id); toast(m.error || t("Done")); }), "data-k": d.id + "rm" }, t("Remove"))));
}
function rename(d) {
  dialog(t("Rename"), form([["name", "Name", "text"], ["room", "Room", "text"]], "Save", async v => { const m = await api("POST", "devices/" + d.id, v); if (m.error) return m.error; closeDialog(); toast(t("Saved")); refresh(); }));
  const f = $("layer").querySelector("form"); f.elements.name.value = d.name || ""; f.elements.room.value = d.room || ""; f.elements.room.required = false;
}
function announce() {
  const text = h("textarea", { maxLength: 500, "aria-label": t("What should be said?"), placeholder: t("What should be said?") });
  const on = data.devices.filter(d => d.online), boxes = on.map(d => [d, h("input", { type: "checkbox", checked: true })]);
  dialog(t("Announce"), text, h("div", {}, boxes.map(([d, b]) => h("label", { class: "check" }, b, d.name + (d.room ? " · " + d.room : "")))),
    h("div", { class: "row end" }, h("button", { class: "primary", onclick: async e => {
      const devices = boxes.filter(x => x[1].checked).map(x => x[0].id);
      if (!devices.length || !text.value.trim()) return toast(t("Nothing selected."));
      e.target.disabled = true; const m = await api("POST", "announce", { text: text.value, devices }); closeDialog();
      const bad = (m.results || []).find(r => r && r.error); toast(m.error || (bad ? bad.error : t("Done")));
    } }, t("Speak"))));
}

let pairTimer, pairing = false;
async function pair(url) {
  // The displays talk to this server; what the browser reaches, they usually reach, too.
  if (!url && !/^(localhost|127\.|\[::1\])/.test(location.host)) url = location.protocol.replace("http", "ws") + "//" + location.host;
  const m = await api("POST", "pair", { url });
  if (m.error) return toast(m.error);
  pairing = true;
  const left = h("span", {}); let s = m.ttl;
  const own = h("input", { type: "text", placeholder: "wss://home.example.org", value: url });
  dialog(t("Add display"), h("img", { class: "qr", src: m.qr, alt: t("Pairing code") }), h("p", { class: "code" }, m.code), h("p", { class: "dim" }, t("Scan with the phone's camera, or type address and code in the app under Hermes.")),
    h("dl", {}, h("dt", {}, t("Address")), h("dd", {}, m.url), h("dt", {}, t("Valid for")), h("dd", {}, left)),
    h("label", {}, t("Other address (reverse proxy)"), own), h("div", { class: "row end" }, h("button", { onclick: () => pair(own.value.trim()) }, t("New code"))));
  clearInterval(pairTimer);
  const tick = () => { left.textContent = s > 0 ? Math.floor(s / 60) + ":" + String(s % 60).padStart(2, "0") : t("expired"); s--; };
  tick(); pairTimer = setInterval(tick, 1000);
}

const PLACE = x => t(x === "auto" ? "automatic" : x);
const FIELDS = [["language", "Language", "select", ["", "de", "en", "fr", "es"], x => ({ "": t("like the phone"), de: "Deutsch", en: "English", fr: "Français", es: "Español" })[x]], ["wakeWords", "Wake words (comma)", "text"], ["wakeBare", "Name alone is enough", "bool"], ["hints", "Hints and small pleasures", "bool"], ["musicApp", "Music app (e.g. amazon music)", "text"],
  ["placeStt", "Recognition", "select", ["auto", "device", "server"], PLACE], ["placeTts", "Speech", "select", ["auto", "device", "server"], PLACE], ["placeSpeaker", "Who speaks", "select", ["auto", "device", "server"], PLACE], ["ttsVoice", "Voice", "select", [0, 1, 2, 3, 4, 5, 6, 7, 8, 9], x => String(x + 1)], ["ttsSpeed", "Speed", "range", 0.8, 1.4, 0.05], ["ttsVolume", "Voice volume", "range", 10, 100, 5, "%"], ["chimes", "Chimes", "bool"],
  ["wakeThreshold", "Wake word threshold", "range", 0.2, 0.9, 0.05], ["textWake", "Wake word in text, too", "bool"], ["followUpSec", "Follow-up without wake word", "range", 0, 15, 1, "s"], ["endSilenceMs", "Pause that ends a sentence", "range", 400, 1600, 100, "ms"],
  ["echoCancel", "Echo cancellation", "bool"], ["voiceServer", "Use voice server", "bool"], ["ambientAfterSec", "Dim after", "range", 15, 300, 5, "s"], ["blackAfterMin", "Black after", "range", 1, 120, 1, "min"], ["nightClock", "Red night clock", "bool"],
  ["glass", "Glass", "select", [0, 1, 2], x => t(["plain", "blur", "liquid"][x])], ["landscapeLock", "Orientation", "select", [0, 1, 2], x => t(["free", "portrait", "landscape"][x])], ["chargeLimit", "Charge limit (root)", "bool"], ["chargeMax", "Charge up to", "range", 40, 90, 5, "%"]];
async function settings(d) {
  const m = await act(d, "settings_get", {}, true);
  if (!m.settings) return;
  const put = async (k, v) => { const r = await act(d, "settings_set", { [k]: v }, true); if (!r.error) toast(t("Saved")); };
  dialog(d.name + " · " + t("Settings"), h("div", {}, FIELDS.filter(f => f[0] in m.settings).map(([k, label, kind, a, b, c, unit]) => {
    const v = m.settings[k], name = h("span", {}, t(label));
    if (kind === "bool") { const x = h("input", { type: "checkbox", class: "switch", checked: v, "aria-label": t(label), onchange: () => put(k, x.checked) }); return h("div", { class: "setting" }, name, x); }
    if (kind === "select") { const x = h("select", { "aria-label": t(label), onchange: () => put(k, typeof a[0] === "string" ? x.value : +x.value) }, a.map(o => h("option", { value: o, selected: o === v }, b(o)))); return h("div", { class: "setting" }, name, x); }
    if (kind === "text") { const x = h("input", { type: "text", value: v, maxLength: 120, "aria-label": t(label), onchange: () => put(k, x.value.trim()) }); return h("div", { class: "setting wide" }, name, x); }
    const show = y => (c < 1 ? (+y).toFixed(2) : y) + (unit ? " " + unit : ""), out = h("output", {}, show(v));
    const x = h("input", { type: "range", min: a, max: b, step: c, value: v, "aria-label": t(label), oninput: () => { out.textContent = show(x.value); }, onchange: () => put(k, +x.value) });
    return h("div", { class: "setting" }, name, out, x);
  })));
}

// ---- server, log, account ----

let heard = null;
function server() {
  const v = data.voice, text = h("input", { type: "text", value: t("Hello, I am Hermes."), maxLength: 250, "aria-label": t("Try the voice") });
  const voice = h("select", { "aria-label": t("Voice") }, [...Array(v.voices || 10).keys()].map(i => h("option", { value: i, selected: i === 1 }, t("Voice") + " " + (i + 1))));
  const quality = h("select", { "aria-label": t("Quality"), onchange: async () => { const m = await api("POST", "server", { tts_steps: +quality.value }); toast(m.error || t("Saved")); quality.blur(); refresh(); } },
    [0, 2, 3, 5, 8, 12].map(n => h("option", { value: n, selected: n === (v.manual || 0) }, n ? n + " " + t("steps") : t("automatic") + (v.auto ? " (" + v.auto + ")" : ""))));
  return h("div", { class: "grid" },
    h("section", { class: "card stack" }, h("h2", {}, t("Voice server")), voiceChip(), v.enabled && !v.ready && !v.error && bar(v.progress), v.error && h("p", { class: "error" }, v.error),
      v.ready && h("dl", {}, [[t("Displays connected"), v.clients], [t("Running requests"), v.running], [t("Time per second of speech"), v.speed + " s"]].map(([a, b]) => [h("dt", {}, a), h("dd", {}, String(b))])),
      v.ready && h("div", { class: "setting" }, h("span", {}, t("Quality")), quality)),
    v.ready && h("section", { class: "card stack" }, h("h2", {}, t("Graphics card")),
      v.gpu && v.gpu.name ? h("dl", {}, [["", v.gpu.name], [t("memory"), v.gpu.used + " / " + v.gpu.total + " MB"], [t("load"), v.gpu.load + " %"], [t("Temperature"), v.gpu.temp + " °C"], [t("driver"), v.gpu.driver]].map(([a, b]) => [h("dt", {}, a), h("dd", {}, b)])) : h("p", { class: "dim" }, "–"),
      h("dl", {}, [[t("Recognition"), v.stt_on.toUpperCase() + " · " + v.stt_time + " s " + t("for 3 s of speech")], [t("Speech"), v.tts_on.toUpperCase() + " · " + v.speed + " s"]].map(([a, b]) => [h("dt", {}, a), h("dd", {}, b)])), v.note && h("p", { class: "faint" }, v.note)),
    updates(),
    v.ready && h("section", { class: "card stack" }, h("h2", {}, t("Try the voice")), text, voice, h("button", { class: "primary", onclick: async e => {
      e.target.disabled = true; const b = await api("POST", "tts", { text: text.value, voice: +voice.value, lang }, true); e.target.disabled = false;
      if (b.error) return toast(b.error);
      if (heard) URL.revokeObjectURL(heard); heard = URL.createObjectURL(b); new Audio(heard).play().catch(() => {});
    } }, t("Play"))),
    h("section", { class: "card stack" }, h("h2", {}, t("Server")), h("dl", {}, [[t("Version"), data.version], [t("Uptime"), span(data.uptime)], data.memory ? [t("Memory"), data.memory + " MB"] : null, data.hermes.version ? ["Plugin", data.hermes.version] : null,
      data.hermes.url ? [t("Address"), data.hermes.url] : null].filter(Boolean).map(([a, b]) => [h("dt", {}, a), h("dd", {}, b)]))));
}
function updates() {
  const u = data.updates, put = async b => { const m = await api("POST", "server", b); toast(m.error || t("Saved")); };
  const hours = (k, v) => { const x = h("select", { "aria-label": k, onchange: () => put({ [k]: +x.value }) }, [...Array(25).keys()].map(i => h("option", { value: i, selected: i === v }, String(i)))); return x; };
  const auto = h("input", { type: "checkbox", class: "switch", checked: u.auto, "aria-label": t("Install by itself at night"), onchange: () => put({ auto_update: auto.checked }) });
  const file = h("input", { type: "file", accept: ".apk", hidden: true, onchange: async () => {
    const f = file.files[0]; if (!f) return;
    const v = prompt(t("Version of this APK, e.g. 0.4.0"), (f.name.match(/\d+\.\d+\.\d+/) || [""])[0]); if (!v) return;
    toast("…");
    const r = await fetch("/api/apk?version=" + encodeURIComponent(v), { method: "POST", headers: { "X-Hermes-Home": "1", "Content-Type": "application/octet-stream" }, body: f, credentials: "same-origin" });
    const m = await r.json().catch(() => ({ error: r.statusText })); toast(m.error || t("Uploaded")); refresh();
  } });
  return h("section", { class: "card stack" }, h("h2", {}, t("App updates")),
    data.newer_server && h("p", { class: "chip warn" }, t("A newer server version is available") + ": " + u.server_latest),
    h("dl", {}, [[t("Available version"), u.apk ? u.apk.version : t("none yet")], u.apk ? [t("source"), u.apk.source] : null].filter(Boolean).map(([a, b]) => [h("dt", {}, a), h("dd", {}, b)])),
    u.error && h("p", { class: "faint" }, u.error),
    h("div", { class: "setting" }, h("span", {}, t("Install by itself at night")), auto),
    h("div", { class: "row" }, t("from"), hours("update_from", u.from), t("to"), hours("update_to", u.to), t("o'clock")),
    h("div", { class: "row" }, h("button", { onclick: async e => { e.target.disabled = true; const m = await api("POST", "update", { check: true }); e.target.disabled = false; toast(m.error || (m.apk ? m.apk.version : t("none yet"))); refresh(); } }, t("Check now")), h("button", { onclick: () => file.click() }, t("Upload an APK")), file),
    h("p", { class: "faint" }, t("Displays only accept an APK signed like the installed app.")));
}
async function drawPeople() {
  const m = await api("GET", "people"); if (page !== "People") return;
  if (m.error) { view.replaceChildren(h("div", { class: "card empty", "data-people": "" }, h("p", { class: "dim" }, m.error === "hermes offline" ? t("Hermes not connected") : m.error))); return; }
  const save = async (p, b) => { const r = await api("POST", "people", { id: p.id, link: p.link || "", admin: p.admin, ...b }); toast(r.error || t("Saved")); drawPeople(); };
  view.replaceChildren(h("div", { class: "stack", "data-people": "" },
    h("p", { class: "dim" }, t(m.people.length ? "What you say at a display then continues the same conversation you have in the chat, and the other way round. Anyone in the room hears the answers." : "People appear here after their voice was learned on a display.")),
    !m.chats.length && h("p", { class: "faint" }, t("No chat found. Write to Hermes once, for example on Telegram. Displays must use the same Hermes profile.")),
    h("div", { class: "grid" }, m.people.map(p => {
      const link = h("select", { onchange: () => save(p, { link: link.value }) }, h("option", { value: "" }, t("own conversation on the display")), m.chats.map(c => h("option", { value: c.key, selected: c.key === p.link }, c.platform[0].toUpperCase() + c.platform.slice(1) + " · " + c.name)));
      const may = h("input", { type: "checkbox", class: "switch", checked: p.may_command, "aria-label": t("May operate Hermes by voice"), onchange: () => save(p, { admin: may.checked }) });
      return h("section", { class: "card stack", "aria-label": p.name }, h("div", { class: "row" }, h("h2", { class: "grow" }, p.name), p.seen && h("span", { class: "faint" }, t("last seen") + " " + new Date(p.seen * 1000).toLocaleDateString(lang))),
        h("label", {}, t("Continues this conversation"), link), h("div", { class: "setting" }, h("span", {}, t("May operate Hermes by voice")), may), h("p", { class: "faint" }, t("Switch model, new conversation and so on. Linked people may by default.")),
        h("div", { class: "row" }, h("button", { class: "text danger", onclick: () => confirmBox(t("Forget this person?"), p.name + ". " + t("The voice profile on the displays stays; link and rights are deleted."), t("Forget"), async () => { await api("POST", "people", { id: p.id, forget: true }); drawPeople(); }) }, t("Forget"))));
    }))));
}
function bar(x) { const i = h("i", {}); i.style.width = Math.round(x * 100) + "%"; return h("div", { class: "bar" }, i); }
async function drawLog() {
  const m = await api("GET", "log"); if (m.error || page !== "Log") return;
  view.replaceChildren(h("section", { class: "card stack" }, h("p", { class: "faint" }, t("Nothing said is logged.")), h("div", { class: "log", tabIndex: 0 }, m.lines.reverse().map(l => h("div", { class: l.level }, new Date(l.t * 1000).toLocaleTimeString(lang) + "  " + l.text)))));
}
function haCard() {
  const box = h("section", { class: "card stack", "aria-label": "Home Assistant" });
  const show = async (token) => {
    const m = await api("GET", "ha"); if (m.error) return;
    const make = h("button", { class: m.token ? "" : "primary", onclick: async () => { const go = async () => { const r = await api("POST", "ha", {}); if (r.error) toast(r.error); else show(r.token); }; m.token ? confirmBox(t("New token"), t("The old token stops working. Continue?"), t("New token"), go) : go(); } }, t(m.token ? "New token" : "Create token"));
    box.replaceChildren(...[h("h2", {}, "Home Assistant"),
      h("p", { class: "dim" }, t(m.clients ? "Connected. Every display is a device with a speaker, sensors and switches." : "Brings every display into Home Assistant as a speaker, with sensors and switches. Install the integration with HACS and enter the address of this server and the token.")),
      token && h("label", {}, t("Token, shown only now"), h("input", { readOnly: true, value: token, onfocus: e => e.target.select() })),
      h("div", { class: "row" }, make, m.token && h("button", { class: "text danger", onclick: () => confirmBox(t("Remove access"), t("Remove the access of Home Assistant?"), t("Remove access"), async () => { await api("POST", "ha", { remove: true }); show(); }) }, t("Remove access")))].filter(Boolean));
  };
  show(); return box;
}
function account() {
  const pick = h("select", { "aria-label": t("Language"), onchange: () => { lang = pick.value; localStorage.setItem("lang", lang); start(); } }, [["en", "English"], ["de", "Deutsch"]].map(([v, n]) => h("option", { value: v, selected: v === lang }, n)));
  return h("div", { class: "grid" },
    h("section", { class: "card stack" }, h("h2", {}, t("Change password")), form([["old", "Current password", "password", "current-password"], ["new", "New password", "password", "new-password"], ["again", "Repeat password", "password", "new-password"]], "Save", async v => {
      if (v.new !== v.again) return t("The passwords differ."); const m = await api("POST", "password", v); if (m.error) return say(m); toast(t("Saved")); draw(true);
    }), h("p", { class: "faint" }, t("Forgot it? On the host:"), " ", h("code", {}, "docker compose exec server python main.py reset-password"))),
    haCard(),
    h("section", { class: "card stack" }, h("h2", {}, t("Language")), pick, h("div", { class: "row" }, h("button", { onclick: async () => { await api("POST", "logout"); start(); } }, t("Sign out")), h("button", { onclick: async () => { await api("POST", "logout", { everywhere: true }); start(); } }, t("Sign out everywhere")))));
}

start();
