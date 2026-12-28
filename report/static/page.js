"use strict";
(() => {
  const tabs = document.querySelectorAll(".tabbar [role=tab]");
  function show(id) {
    tabs.forEach(t => t.classList.toggle("on", t.dataset.pane === id));
    document.querySelectorAll(".pane").forEach(p => p.classList.toggle("on", p.id === id));
  }
  tabs.forEach(t => t.addEventListener("click", () => { show(t.dataset.pane); history.replaceState(null, "", "#" + t.dataset.pane); }));
  if (location.hash && document.getElementById(location.hash.slice(1))) show(location.hash.slice(1));

  document.querySelectorAll("[data-copy]").forEach(btn => btn.addEventListener("click", () => {
    const text = document.getElementById(btn.dataset.copy).textContent;
    navigator.clipboard.writeText(text).then(() => {
      btn.textContent = "Copied";
      setTimeout(() => { btn.textContent = "Copy"; }, 1200);
    });
  }));

  addEventListener("keydown", e => {
    if (e.altKey || e.ctrlKey || e.metaKey || /input|textarea|select/i.test(document.activeElement.tagName)) return;
    const link = document.getElementById(e.key === "ArrowLeft" ? "prev" : e.key === "ArrowRight" ? "next" : "");
    if (link) location.href = link.href;
  });
})();
