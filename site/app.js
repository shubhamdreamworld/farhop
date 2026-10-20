/* Farhop site: releases from GitHub, a toy mesh you can play with, an on-page assistant, share kit. No build step. */
(function () {
  "use strict";
  var OWNER = "shubhamdreamworld", REPO = "farhop-releases";
  var API = "https://api.github.com/repos/" + OWNER + "/" + REPO + "/releases?per_page=30";
  var PAGE = "https://github.com/" + OWNER + "/" + REPO + "/releases";
  var SITE = "https://farhop.netlify.app/";
  var reduced = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  var latestRelease = null;

  function $(id) { return document.getElementById(id); }
  function mb(b) { return (b / 1048576).toFixed(1) + " MB"; }
  function when(iso) { try { return new Date(iso).toLocaleDateString(undefined, { year: "numeric", month: "short", day: "numeric" }); } catch (e) { return ""; } }
  function toast(text) { var t = $("toast"); t.textContent = text; t.classList.add("on"); clearTimeout(toast.h); toast.h = setTimeout(function () { t.classList.remove("on"); }, 2200); }
  function esc(s) { return String(s).replace(/[&<>"]/g, function (c) { return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]; }); }

  /* ---------- releases ---------- */
  function apkOf(r) { var a = r.assets || []; for (var i = 0; i < a.length; i++) if (/\.apk$/i.test(a[i].name)) return a[i]; return null; }
  function firstPara(md) { if (!md) return ""; var l = md.split(/\r?\n/).filter(function (x) { return x.trim() && !/^#/.test(x.trim()); }); return (l[0] || "").replace(/\*\*/g, "").slice(0, 220); }
  function renderReleases(releases) {
    var list = releases.filter(function (r) { return !r.draft && !r.prerelease; });
    if (!list.length) throw new Error("none");
    var latest = list[0], apk = apkOf(latest);
    latestRelease = { tag: latest.tag_name, href: apk ? apk.browser_download_url : latest.html_url, size: apk ? mb(apk.size) : "", date: when(latest.published_at) };
    $("dl-version").textContent = "Farhop " + latest.tag_name.replace(/^v/, "");
    $("dl-notes").textContent = firstPara(latest.body) || ("Released " + latestRelease.date);
    $("dl-main").href = latestRelease.href; $("dl-main-meta").textContent = latest.tag_name + " · " + latestRelease.size + " · " + latestRelease.date;
    $("dl-hero").href = latestRelease.href; $("dl-hero-meta").textContent = latest.tag_name;
    var box = $("versions-list"); box.innerHTML = "";
    list.forEach(function (r, i) {
      var a = apkOf(r), row = document.createElement("div"); row.className = "vrow";
      row.innerHTML = '<span class="tag">' + esc(r.tag_name) + (i === 0 ? '<span class="latest">latest</span>' : "") + "</span>" +
        '<span class="when">' + when(r.published_at) + (a ? " · " + mb(a.size) : "") + (r.name && r.name !== r.tag_name ? " · " + esc(r.name) : "") + "</span>" +
        '<a class="get" href="' + (a ? a.browser_download_url : r.html_url) + '">' + (a ? "Download APK" : "Release page") + "</a>";
      box.appendChild(row);
    });
  }
  function releasesFallback() {
    $("dl-version").textContent = "Farhop"; $("dl-notes").textContent = "The newest version is always on the GitHub releases page."; $("dl-main-meta").textContent = "";
    $("versions-list").innerHTML = '<p class="muted">Could not load the version list. <a href="' + PAGE + '">Open the releases page</a>.</p>';
  }
  fetch(API, { headers: { Accept: "application/vnd.github+json" } }).then(function (r) { if (!r.ok) throw new Error(r.status); return r.json(); }).then(renderReleases).catch(releasesFallback);

  /* ---------- typed use cases ---------- */
  (function () {
    var words = ["hikes in the hills", "festivals with no signal", "villages off the grid", "blackouts and storms", "ships, camps and convoys", "anywhere the bars disappear"];
    var el = $("typed"); if (!el) return;
    if (reduced) { el.textContent = words[0]; return; }
    var w = 0, i = 0, del = false;
    (function tick() {
      var word = words[w];
      el.textContent = word.slice(0, i);
      if (!del && i < word.length) { i++; setTimeout(tick, 55); }
      else if (!del) { del = true; setTimeout(tick, 1600); }
      else if (i > 0) { i--; setTimeout(tick, 28); }
      else { del = false; w = (w + 1) % words.length; setTimeout(tick, 300); }
    })();
  })();

  /* ---------- pointer glow ---------- */
  document.addEventListener("pointermove", function (e) {
    document.documentElement.style.setProperty("--mx", e.clientX + "px");
    document.documentElement.style.setProperty("--my", e.clientY + "px");
  }, { passive: true });
  document.querySelectorAll(".card").forEach(function (c) {
    c.addEventListener("pointermove", function (e) {
      var r = c.getBoundingClientRect();
      c.style.setProperty("--cx", (e.clientX - r.left) + "px"); c.style.setProperty("--cy", (e.clientY - r.top) + "px");
      if (!reduced) { var rx = ((e.clientY - r.top) / r.height - .5) * -4, ry = ((e.clientX - r.left) / r.width - .5) * 4; c.style.transform = "perspective(800px) rotateX(" + rx + "deg) rotateY(" + ry + "deg) translateY(-2px)"; }
    });
    c.addEventListener("pointerleave", function () { c.style.transform = ""; });
  });

  /* ---------- reveal on scroll ---------- */
  // Any visible sliver reveals a section: a tall section on a phone never reaches a percentage threshold.
  var io = new IntersectionObserver(function (es) { es.forEach(function (e) { if (e.isIntersecting) { e.target.classList.add("in"); io.unobserve(e.target); } }); }, { threshold: 0, rootMargin: "0px 0px -8% 0px" });
  document.querySelectorAll(".section, .strip").forEach(function (s) { io.observe(s); });

  /* ---------- mesh simulation ---------- */
  function Mesh(canvas, opts) {
    var ctx = canvas.getContext("2d"), nodes = [], packets = [], W = 0, H = 0, dpr = Math.min(window.devicePixelRatio || 1, 2);
    var RANGE = opts.range || 150, SPEED = reduced ? 0 : (opts.speed || 0.18), status = opts.status || function () {};
    function resize() {
      var r = canvas.getBoundingClientRect(); W = r.width; H = r.height;
      canvas.width = W * dpr; canvas.height = H * dpr; ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    }
    function add(x, y, kind) { nodes.push({ x: x, y: y, vx: (Math.random() - .5) * SPEED, vy: (Math.random() - .5) * SPEED, kind: kind || "peer", pulse: 0, carrying: null }); }
    function seed(n) {
      nodes = []; packets = [];
      add(W * 0.22, H * 0.58, "me"); add(W * 0.8, H * 0.38, "friend");
      for (var i = 0; i < n; i++) add(Math.random() * W, Math.random() * H);
    }
    function dist(a, b) { var dx = a.x - b.x, dy = a.y - b.y; return Math.sqrt(dx * dx + dy * dy); }
    function neighbours(a) { return nodes.filter(function (b) { return b !== a && dist(a, b) < RANGE; }); }
    function path(from, to) {
      var prev = new Map(), q = [from]; prev.set(from, null);
      while (q.length) { var n = q.shift(); if (n === to) break; neighbours(n).forEach(function (m) { if (!prev.has(m)) { prev.set(m, n); q.push(m); } }); }
      if (!prev.has(to)) return null;
      var p = [], c = to; while (c) { p.unshift(c); c = prev.get(c); } return p;
    }
    function send() {
      var me = nodes[0], friend = nodes[1];
      packets.push({ at: me, to: friend, next: null, t: 0, hops: 0, waited: 0, done: false });
      status("Sealed for " + "your friend" + " · looking for a path…");
    }
    function stepPacket(p) {
      if (p.done) return;
      if (!p.next) {
        var route = path(p.at, p.to);
        if (route && route.length > 1) { p.next = route[1]; p.t = 0; p.waited = 0; }
        else { p.waited++; p.at.carrying = p; if (p.waited % 60 === 1) status("No path yet · " + (p.at.kind === "me" ? "waiting on your phone" : "carried by a stranger's phone, sealed") + " · hop " + p.hops); return; }
      }
      p.t += reduced ? 1 : 0.035;
      if (p.t >= 1) {
        p.at.carrying = null; p.at = p.next; p.next = null; p.hops++; p.at.pulse = 1;
        if (p.at === p.to) { p.done = true; status("Delivered after " + p.hops + " hop" + (p.hops === 1 ? "" : "s") + " · only your friend can open it ✓"); }
        else status("Hop " + p.hops + " · relayed by " + (p.at.kind === "peer" ? "a stranger (cannot read it)" : "a friend"));
      }
    }
    function draw() {
      ctx.clearRect(0, 0, W, H);
      nodes.forEach(function (n) {
        if (SPEED) { n.x += n.vx; n.y += n.vy; if (n.x < 10 || n.x > W - 10) n.vx *= -1; if (n.y < 10 || n.y > H - 10) n.vy *= -1; }
        n.pulse *= 0.94;
      });
      for (var i = 0; i < nodes.length; i++) for (var j = i + 1; j < nodes.length; j++) {
        var d = dist(nodes[i], nodes[j]); if (d < RANGE) {
          ctx.strokeStyle = "rgba(46,242,255," + (0.5 * (1 - d / RANGE)).toFixed(3) + ")"; ctx.lineWidth = 1;
          ctx.beginPath(); ctx.moveTo(nodes[i].x, nodes[i].y); ctx.lineTo(nodes[j].x, nodes[j].y); ctx.stroke();
        }
      }
      nodes.forEach(function (n) {
        var r = n.kind === "me" ? 9 : n.kind === "friend" ? 8 : 4.5;
        var col = n.kind === "me" ? "#2ef2ff" : n.kind === "friend" ? "#ffb45c" : "#c9d8ee";
        if (n.pulse > 0.02) { ctx.beginPath(); ctx.arc(n.x, n.y, r + 18 * (1 - n.pulse), 0, 7); ctx.strokeStyle = "rgba(46,242,255," + (n.pulse * 0.7).toFixed(2) + ")"; ctx.lineWidth = 2; ctx.stroke(); }
        if (n.kind !== "peer") { ctx.beginPath(); ctx.arc(n.x, n.y, r + 10, 0, 7); ctx.fillStyle = n.kind === "me" ? "rgba(46,242,255,.15)" : "rgba(255,180,92,.15)"; ctx.fill(); }
        ctx.beginPath(); ctx.arc(n.x, n.y, r, 0, 7); ctx.fillStyle = col; ctx.fill();
        if (n.carrying) { ctx.beginPath(); ctx.arc(n.x, n.y, r + 5, 0, 7); ctx.strokeStyle = "#2ee6c5"; ctx.lineWidth = 1.5; ctx.setLineDash([3, 3]); ctx.stroke(); ctx.setLineDash([]); }
      });
      packets.forEach(function (p) {
        stepPacket(p);
        var x = p.at.x, y = p.at.y;
        if (p.next) { x = p.at.x + (p.next.x - p.at.x) * p.t; y = p.at.y + (p.next.y - p.at.y) * p.t; }
        if (!p.done) { ctx.beginPath(); ctx.arc(x, y, 5, 0, 7); ctx.fillStyle = "#2ee6c5"; ctx.shadowColor = "#2ef2ff"; ctx.shadowBlur = 16; ctx.fill(); ctx.shadowBlur = 0; }
      });
      packets = packets.filter(function (p) { return !p.done || (p.at.pulse > 0.05); });
      if (opts.labels) {
        ctx.font = "12px " + getComputedStyle(document.body).getPropertyValue("--mono"); ctx.fillStyle = "#9bb0cc";
        ctx.fillText("you", nodes[0].x + 12, nodes[0].y + 4); ctx.fillText("friend", nodes[1].x + 12, nodes[1].y + 4);
      }
      if (!reduced || packets.length) requestAnimationFrame(draw); else requestAnimationFrame(function () { draw(); });
    }
    canvas.addEventListener("pointerdown", function (e) {
      var r = canvas.getBoundingClientRect(); add(e.clientX - r.left, e.clientY - r.top); status(nodes.length + " phones in the mesh · tap again to add more");
    });
    window.addEventListener("resize", function () { resize(); });
    resize(); seed(opts.count || 18); draw();
    return { send: send, seed: function () { seed(opts.count || 18); status("Shuffled."); }, clear: function () { nodes = nodes.slice(0, 2); packets = []; status("Just you and your friend. Add phones to build a path."); } };
  }

  var hero = $("mesh"), play = $("mesh2");
  if (hero) {
    var mHero = Mesh(hero, { count: window.innerWidth < 700 ? 10 : 22, range: 160, speed: 0.22, status: function (s) { var el = $("mesh-status"); if (el) el.textContent = s; } });
    var hs = $("hero-send"); if (hs) hs.addEventListener("click", function () { mHero.send(); });
    hero.addEventListener("pointerdown", function () { var el = $("mesh-status"); });
  }
  if (play) {
    var mPlay = Mesh(play, { count: window.innerWidth < 700 ? 8 : 14, range: 140, speed: 0.14, labels: true, status: function (s) { $("play-status").textContent = s; } });
    $("play-send").addEventListener("click", function () { mPlay.send(); });
    $("play-scatter").addEventListener("click", function () { mPlay.seed(); });
    $("play-clear").addEventListener("click", function () { mPlay.clear(); });
  }

  /* ---------- assistant (keyword matching over the docs, fully local) ---------- */
  var KB = [
    { k: ["far", "range", "reach", "distance", "km", "kilomet", "metre", "meter", "how far"], a: "One hop is Bluetooth or Wi-Fi range, roughly 10 to 100 metres depending on phones and walls. Beyond that your message travels through other Farhop phones: each one carries sealed bundles for others, so a town with many Farhop phones becomes a slow but working network. Live voice needs a direct link." },
    { k: ["private", "privacy", "encrypt", "secure", "security", "read my", "spy", "safe", "hack"], a: "Every message, photo and clip is end-to-end encrypted for one person (X25519 + ML-KEM-768 post-quantum, ChaCha20-Poly1305), with forward secrecy so old messages stay sealed. Phones in between carry locked parcels they cannot open. At rest, a passcode-protected vault and SQLCipher protect everything; five wrong passcodes erase the app. There is no server and nothing leaves your phone." },
    { k: ["friend", "add", "contact", "request", "accept", "consent", "qr", "code", "scan"], a: "Stand next to each other once: one shows a code, the other scans it, or both turn on Let new people find me on the People tab and add each other there. Both tap Accept. Until you both agree, nobody can message you or see your name." },
    { k: ["battery", "drain", "power", "charge"], a: "Farhop uses low-energy Bluetooth when idle and only switches to full speed while you talk or send. A power policy stretches scans when nothing is around, and a connection doctor fixes radio hiccups without you. Typical idle use is a few percent a day." },
    { k: ["background", "pocket", "screen off", "locked", "lock", "minimise", "minimize", "sleep", "kill", "kills the app", "killed", "stops working", "stopped", "closed", "turns off"], a: "Yes, Farhop keeps working with the screen off and the app minimised: messages, the walkie (volume key, headset button or the notification's Talk button) and listening for SOS all carry on. If the phone ever stops Farhop, after a restart or because of an aggressive battery saver, a notification says Farhop is off; tap it and enter your passcode. On Oppo, Xiaomi, Vivo or Samsung phones, also allow Farhop to run unrestricted in the battery settings." },
    { k: ["version", "latest", "download", "apk", "install", "update", "new"], a: function () { return latestRelease ? "The latest version is " + latestRelease.tag + " (" + latestRelease.size + ", " + latestRelease.date + "). <a href='" + latestRelease.href + "'>Download Farhop.apk</a>, open it on the phone, allow installs from this source and tap Install. Updates install over the old version and keep your data." : "The latest APK is always at <a href='" + PAGE + "'>GitHub releases</a>. Open it on the phone, allow installs from this source and tap Install."; } },
    { k: ["voice", "talk", "walkie", "ptt", "push", "channel", "radio", "call"], a: "Hold the big button to talk and let go to listen, over a direct link. Walkie mode adds channels, a hardware talk key (volume button or headset), hands-free VOX and a 20-second replay. Voice is live only, so both phones need to be in range of each other." },
    { k: ["video", "photo", "image", "picture", "clip", "media", "emoji"], a: "Photos are shrunk to about 120 KB and travel through the mesh like text. Short clips (up to 15 seconds, 2.5 MB) transfer only while you are directly linked, so nobody else's phone carries them. Every emoji works, including the newest ones. Long-press a message to delete it on both phones." },
    { k: ["sos", "emergency", "distress", "help", "beacon", "alarm", "rescue"], a: "Hold SOS on the Field tab for two seconds. Farhop at once sends your last known position, battery and a note to every friend through the mesh, sealed (and again the moment a fresh GPS fix arrives), and broadcasts a Bluetooth distress beacon that any Farhop phone nearby hears without pairing and passes on, up to three hops. It repeats every ten minutes for an hour or until you tap I'm OK. Phones that hear an SOS sound an alarm even on silent." },
    { k: ["radar", "compass", "where", "location", "position", "gps", "pin", "map", "direction", "bearing"], a: "The radar shows friends as a bearing and distance from your phone's GPS and compass, like '340 m, ahead to your right'. Turn on Share my position to send friends a sealed ping every few minutes, or drop a pin for a meeting point, camp or hazard. Anyone linked by radio right now shows close in even before they share a position. Nothing is shared with strangers or any server; there is no map download needed." },
    { k: ["channel", "room", "passphrase", "event", "basecamp", "ephemeral"], a: "In Chats, tap + Join under Channels and type a name and a passphrase, for example basecamp and sunrise. Everyone who types the same two words is in the room. Messages are sealed with the passphrase, travel through every Farhop phone, and the room vanishes after 12, 24 or 72 hours." },
    { k: ["voice note", "memo", "note", "starred", "star", "radio mode", "auto-play", "autoplay"], a: "Tap the microphone in a chat to record a voice note of up to 15 seconds, then tap again to send. It travels through the mesh like a photo and arrives even when the other phone is out of range. Star a friend on their contact page and their notes play out loud the moment they arrive." },
    { k: ["night", "dark", "red", "black", "field", "glove"], a: "The Field tab has three big buttons, Hold to Talk, SOS and Radar, sized for gloves and cold hands. The moon button switches to night mode: true-black screens with red light, which keeps your night vision and uses almost no battery on an OLED screen." },
    { k: ["map", "mbtiles", "tiles", "terrain", "topo", "offline map", "pack"], a: "Radar → map icon. Import an .mbtiles vector map pack (OpenMapTiles style; you can get one from a friend by file) and the map shows roads, water and terrain with everyone's position on it. Without a pack a plain grid with a scale bar still shows where everyone is. Farhop never downloads a tile." },
    { k: ["trip", "team", "trailhead", "configure", "setup", "qr pack"], a: "Settings → Trip pack. Choose channels (with passphrases), the groups to hand out, who to star and the field settings; Farhop makes one dense QR. Teammates scan it from Add a friend → Scan: channels joined, groups stored, settings applied. A pack can never let someone message you; friend requests still need both yeses." },
    { k: ["hotspot", "sideload", "give", "install on", "spread", "no app store", "share the app"], a: "Settings → Give Farhop to a phone nearby. Your phone opens a hotspot and shows a join code and an address; the other phone joins, opens the address in its browser and downloads Farhop.apk straight from your phone. No internet, no app store." },
    { k: ["aware", "fast wi-fi", "fast wifi", "wifi aware", "speed", "bandwidth", "faster"], a: "Settings → Advanced → Fast Wi-Fi links (beta). On phones that support Wi-Fi Aware, Farhop opens direct Wi-Fi-speed links beside Bluetooth with no prompts and no hotspot. Photos and clips move much faster; it costs some battery, so it is off by default." },
    { k: ["sync", "sketch", "bloom", "resume", "missing", "stuck", "repair", "fountain", "pieces"], a: "When two phones meet they exchange a 3 KB sketch that reveals exactly which bundles differ, so each offers only what the other lacks. Photos are sent with about 30 % repair pieces and complete from any enough pieces, from any relays, so a single missing slice can no longer stall them." },
    { k: ["group", "status"], a: "You can make small private groups of friends; each group message is sealed separately for every member. A status line (like 'On the trail') is shown to your friends only." },
    { k: ["jam", "jammer", "block", "wifi", "wi-fi", "bluetooth"], a: "Farhop uses both Bluetooth and Wi-Fi and picks whichever works. No app can transmit through a jammed radio, but your messages wait and travel the moment a path reappears." },
    { k: ["free", "cost", "price", "ads", "account", "sign", "phone number", "sim", "internet"], a: "Free, no ads, no account, no phone number and no internet. Install it from the download button above; releases are published openly on GitHub." },
    { k: ["android", "iphone", "ios", "support", "which phone"], a: "Farhop runs on Android 10 and newer. There is no iPhone version yet." },
    { k: ["delete", "uninstall", "wipe", "erase", "lost", "stolen"], a: "Uninstalling removes everything. Inside the app you can delete a message for you or for everyone, delete a chat, or erase the app from the lock screen. Five wrong passcodes also erase it, so a lost phone gives nothing away." },
    { k: ["who", "made", "author", "source", "github", "open"], a: "Farhop is built by shubhamdreamworld. Releases are published on <a href='" + PAGE + "'>GitHub</a>." }
  ];
  function answer(q) {
    var s = q.toLowerCase(), best = null, score = 0;
    KB.forEach(function (e) { var n = 0; e.k.forEach(function (k) { if (s.indexOf(k) >= 0) n += k.length; }); if (n > score) { score = n; best = e; } });
    if (!best) return "I can answer about range, privacy and encryption, adding friends, battery, voice and Walkie mode, photos and clips, groups, versions and installing. Try one of the chips below, or see the <a href='#faq'>questions</a> section.";
    return typeof best.a === "function" ? best.a() : best.a;
  }
  function say(text, me) { var log = $("chat-log"), d = document.createElement("div"); d.className = "msg " + (me ? "me" : "bot"); if (me) d.textContent = text; else d.innerHTML = text; log.appendChild(d); log.scrollTop = log.scrollHeight; }
  function ask(q) { q = q.trim(); if (!q) return; say(q, true); setTimeout(function () { say(answer(q)); }, reduced ? 0 : 350); }
  var form = $("chat-form");
  if (form) {
    form.addEventListener("submit", function (e) { e.preventDefault(); ask($("chat-in").value); $("chat-in").value = ""; });
    $("chips").addEventListener("click", function (e) { if (e.target.tagName === "BUTTON") ask(e.target.textContent); });
  }

  /* ---------- share kit ---------- */
  function copy(text, ok) { if (navigator.clipboard) navigator.clipboard.writeText(text).then(function () { toast(ok); }, function () { toast("Copy failed"); }); else toast("Copy not supported here"); }
  var cl = $("copy-link"); if (cl) cl.addEventListener("click", function () { copy(SITE, "Link copied"); });
  var sn = $("share-native");
  if (sn) {
    if (!navigator.share) sn.textContent = "Share (copy link)";
    sn.addEventListener("click", function () {
      var data = { title: "Farhop", text: "Talk and message with no internet, SIM or server. Free for Android.", url: SITE };
      if (navigator.share) navigator.share(data).catch(function () {}); else copy(SITE, "Link copied");
    });
  }
  document.querySelectorAll(".poster").forEach(function (fig) {
    var file = fig.getAttribute("data-file"), caption = fig.getAttribute("data-caption");
    fig.querySelector("[data-copy]").addEventListener("click", function () { copy(caption, "Caption copied"); });
    fig.querySelector("[data-share]").addEventListener("click", function () {
      if (!navigator.share) { copy(caption + " " + SITE, "Caption and link copied — paste them anywhere"); return; }
      fetch(file).then(function (r) { return r.blob(); }).then(function (blob) {
        var f = new File([blob], file.split("/").pop(), { type: "image/png" });
        var data = { title: "Farhop", text: caption, url: SITE };
        if (navigator.canShare && navigator.canShare({ files: [f] })) data.files = [f];
        return navigator.share(data);
      }).catch(function () { navigator.share({ title: "Farhop", text: caption, url: SITE }).catch(function () {}); });
    });
  });
})();
