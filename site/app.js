// Reads the public releases repo so the page always offers the newest APK and every older one.
(function () {
  var OWNER = "shubhamdreamworld";
  var REPO = "farhop-releases";
  var API = "https://api.github.com/repos/" + OWNER + "/" + REPO + "/releases?per_page=30";
  var PAGE = "https://github.com/" + OWNER + "/" + REPO + "/releases";

  function $(id) { return document.getElementById(id); }
  function mb(bytes) { return (bytes / 1048576).toFixed(1) + " MB"; }
  function when(iso) {
    try { return new Date(iso).toLocaleDateString(undefined, { year: "numeric", month: "short", day: "numeric" }); } catch (e) { return ""; }
  }
  function apkOf(release) {
    var assets = release.assets || [];
    for (var i = 0; i < assets.length; i++) if (/\.apk$/i.test(assets[i].name)) return assets[i];
    return null;
  }
  function firstParagraph(md) {
    if (!md) return "";
    var lines = md.split(/\r?\n/).filter(function (l) { return l.trim() && !/^#/.test(l.trim()); });
    return (lines[0] || "").replace(/\*\*/g, "").slice(0, 220);
  }

  function render(releases) {
    var list = releases.filter(function (r) { return !r.draft && !r.prerelease; });
    if (!list.length) throw new Error("no releases");
    var latest = list[0];
    var apk = apkOf(latest);
    var href = apk ? apk.browser_download_url : latest.html_url;
    var meta = latest.tag_name.replace(/^v/, "") + (apk ? " · " + mb(apk.size) : "");

    $("dl-version").textContent = "Farhop " + latest.tag_name.replace(/^v/, "");
    $("dl-notes").textContent = firstParagraph(latest.body) || ("Released " + when(latest.published_at));
    $("dl-main").href = href;
    $("dl-main-meta").textContent = meta + " · " + when(latest.published_at);
    $("dl-hero").href = href;
    $("dl-hero-meta").textContent = "v" + latest.tag_name.replace(/^v/, "");

    var box = $("versions-list");
    box.innerHTML = "";
    list.forEach(function (r, i) {
      var a = apkOf(r);
      var row = document.createElement("div");
      row.className = "vrow";
      row.innerHTML =
        '<span class="tag">' + r.tag_name + (i === 0 ? '<span class="latest">latest</span>' : "") + "</span>" +
        '<span class="when">' + when(r.published_at) + (a ? " · " + mb(a.size) : "") + (r.name && r.name !== r.tag_name ? " · " + r.name : "") + "</span>" +
        '<a class="get" href="' + (a ? a.browser_download_url : r.html_url) + '">' + (a ? "Download APK" : "Release page") + "</a>";
      box.appendChild(row);
    });
  }

  function fallback() {
    $("dl-version").textContent = "Farhop";
    $("dl-notes").textContent = "The newest version is always on the GitHub releases page.";
    $("dl-main-meta").textContent = "";
    $("versions-list").innerHTML = '<p class="muted">Could not load the version list. <a href="' + PAGE + '">Open the releases page</a>.</p>';
  }

  fetch(API, { headers: { Accept: "application/vnd.github+json" } })
    .then(function (r) { if (!r.ok) throw new Error(r.status); return r.json(); })
    .then(render)
    .catch(fallback);
})();
