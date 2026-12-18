// Подстановка казахских переводов в динамически созданный интерфейс.
(function () {
  const dict = window.KZ_DICT || {};
  const L = "А-Яа-яЁёӘәҒғҚқҢңӨөҰұҮүҺһІі";
  const keys = Object.keys(dict).sort((a, b) => b.length - a.length);
  const esc = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const rules = keys.map((k) => {
    const pre = new RegExp("^[" + L + "]").test(k) ? "(?<![" + L + "])" : "";
    const post = new RegExp("[" + L + "]$").test(k) ? "(?![" + L + "])" : "";
    return [new RegExp(pre + esc(k) + post, "g"), dict[k]];
  });

  const origText = new WeakMap(); // node -> {ru, kz}
  const origAttr = new WeakMap(); // el -> {attr: {ru, kz}}
  const ATTRS = ["placeholder", "title", "aria-label"];
  let busy = false;

  const isKz = () => {
    const b = document.querySelector(".lang-btn.active");
    return !!b && b.dataset.lang === "kz";
  };

  function tr(s) {
    if (!/[А-Яа-яЁё]/.test(s)) return s;
    let out = s;
    for (const [re, v] of rules) out = out.replace(re, v);
    return out;
  }

  function doText(node, kz) {
    const rec = origText.get(node);
    if (rec && node.data === rec.kz) {
      if (!kz) node.data = rec.ru;
      return;
    }
    // новый текст (или изменён снаружи)
    if (!kz) return;
    const ru = node.data;
    const out = tr(ru);
    if (out !== ru) {
      origText.set(node, { ru, kz: out });
      node.data = out;
    }
  }

  function doAttrs(el, kz) {
    let rec = origAttr.get(el) || {};
    for (const a of ATTRS) {
      if (!el.hasAttribute || !el.hasAttribute(a)) continue;
      const cur = el.getAttribute(a);
      const r = rec[a];
      if (r && cur === r.kz) {
        if (!kz) el.setAttribute(a, r.ru);
        continue;
      }
      if (!kz) continue;
      const out = tr(cur);
      if (out !== cur) {
        rec[a] = { ru: cur, kz: out };
        el.setAttribute(a, out);
      }
    }
    origAttr.set(el, rec);
  }

  function walk(root, kz) {
    if (root.nodeType === 3) return doText(root, kz);
    if (root.nodeType !== 1) return;
    const tag = root.tagName;
    if (tag === "SCRIPT" || tag === "STYLE" || tag === "TEXTAREA") return;
    doAttrs(root, kz);
    for (let c = root.firstChild; c; c = c.nextSibling) walk(c, kz);
  }

  function run(root) {
    if (busy) return;
    busy = true;
    try { walk(root || document.body, isKz()); } finally { busy = false; }
  }

  function start() {
    run(document.body);
    new MutationObserver((muts) => {
      if (busy) return;
      let langChanged = false;
      for (const m of muts) {
        if (m.type === "attributes" && m.target.classList && m.target.classList.contains("lang-btn")) langChanged = true;
      }
      if (langChanged) return run(document.body);
      busy = true;
      try {
        const kz = isKz();
        for (const m of muts) {
          if (m.type === "childList") m.addedNodes.forEach((n) => walk(n, kz));
          else if (m.type === "characterData") doText(m.target, kz);
          else if (m.type === "attributes") doAttrs(m.target, kz);
        }
      } finally { busy = false; }
    }).observe(document.body, {
      childList: true, subtree: true, characterData: true,
      attributes: true, attributeFilter: ["class", ...ATTRS],
    });
  }

  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", start);
  else start();
})();
