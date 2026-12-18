/* VenomStudio UI language layer.
 * Translates visible English UI text in the DOM using the dictionaries in
 * i18n-data-*.js. Anything without a translation simply stays in English.
 */
(function () {
  'use strict';

  const LANGS = [
    { code: 'en', label: 'English' },
    { code: 'es', label: 'Español' },
    { code: 'pt', label: 'Português' },
    { code: 'fr', label: 'Français' },
    { code: 'de', label: 'Deutsch' },
    { code: 'hi', label: 'हिन्दी' },
    { code: 'ar', label: 'العربية', rtl: true },
    { code: 'id', label: 'Bahasa Indonesia' },
    { code: 'ru', label: 'Русский' },
    { code: 'zh', label: '简体中文' },
    { code: 'ja', label: '日本語' },
    { code: 'ko', label: '한국어' },
    { code: 'it', label: 'Italiano' },
    { code: 'tr', label: 'Türkçe' },
    { code: 'vi', label: 'Tiếng Việt' },
    { code: 'th', label: 'ไทย' },
    { code: 'bn', label: 'বাংলা' },
    { code: 'ur', label: 'اردو', rtl: true },
    { code: 'fa', label: 'فارسی', rtl: true },
    { code: 'pl', label: 'Polski' }
  ];
  const CODES = LANGS.map(l => l.code);
  const RTL = new Set(LANGS.filter(l => l.rtl).map(l => l.code));

  // Build per-language exact + pattern dictionaries from the data parts.
  const DICTS = {};
  const PATTERNS = {};
  (window.VS_I18N_PARTS || []).forEach(part => {
    Object.keys(part).forEach(key => {
      const tr = part[key] || {};
      Object.keys(tr).forEach(code => {
        if (!DICTS[code]) DICTS[code] = {};
        DICTS[code][key] = tr[code];
      });
    });
  });
  const RE_SPECIAL = /[.*+?^${}()|[\]\\]/g;
  function buildPatterns(code) {
    const out = [];
    const d = DICTS[code] || {};
    Object.keys(d).forEach(key => {
      if (key.indexOf('{') < 0) return;
      const parts = key.split(/\{(\d+)\}/);
      let src = '';
      for (let i = 0; i < parts.length; i++) {
        if (i % 2 === 0) src += parts[i].replace(RE_SPECIAL, '\\$&');
        else src += '(.+?)';
      }
      out.push({ re: new RegExp('^' + src + '$'), val: d[key] });
    });
    out.sort((a, b) => b.val.length - a.val.length);
    return out;
  }

  let current = 'en';
  let observer = null;
  const textRec = new WeakMap();
  const attrRec = new WeakMap();
  const ATTRS = ['placeholder', 'title', 'aria-label'];

  // Elements whose text is user data (messages, file names, model names,
  // terminal output…) must never be translated.
  const SKIP_SELECTOR = [
    'script', 'style', 'noscript', 'svg', 'pre', 'code', 'textarea',
    '[contenteditable="true"]', '.no-i18n', '#projectName',
    '.term-output', '.git-console', '.tree', '.files-list',
    '.chat-row strong', '.model-card h4', '.model-row strong',
    '.hf-item strong', '.image-tile strong', '.att-chip span',
    '#chatList .bubble p', '#chatList .bubble li', '#chatList .bubble h1',
    '#chatList .bubble h2', '#chatList .bubble h3', '#chatList .bubble h4',
    '#chatList .bubble blockquote', '#chatList .bubble table',
    '#chatList .bubble td', '#chatList .bubble th',
    '#mcChatList .bubble p', '#mcChatList .bubble li', '#mcChatList .bubble h1',
    '#mcChatList .bubble h2', '#mcChatList .bubble h3', '#mcChatList .bubble h4',
    '#mcChatList .bubble blockquote', '#mcChatList .bubble table'
  ].join(',');

  function norm(s) { return String(s || '').trim().replace(/\s+/g, ' '); }

  function translateString(core, code) {
    if (!core || code === 'en') return core;
    const dict = DICTS[code];
    if (!dict) return core;
    if (Object.prototype.hasOwnProperty.call(dict, core)) return dict[core];
    const pats = PATTERNS[code] || (PATTERNS[code] = buildPatterns(code));
    for (let i = 0; i < pats.length; i++) {
      const m = pats[i].re.exec(core);
      if (m) {
        let out = pats[i].val;
        for (let g = 1; g < m.length; g++) out = out.split('{' + (g - 1) + '}').join(m[g]);
        return out;
      }
    }
    return core;
  }

  function isSkippedEl(el) {
    try { return !!(el && el.closest && el.closest(SKIP_SELECTOR)); } catch (e) { return false; }
  }

  function applyText(node, src, cur, tr) {
    if (tr === src && norm(cur) === src) return; // already original English, don't touch spacing
    const target = tr === src ? src : tr;
    if (!target) return;
    const lead = (cur.match(/^\s*/) || [''])[0];
    const trail = (cur.match(/\s*$/) || [''])[0];
    const next = lead + target + trail;
    if (node.nodeValue !== next) node.nodeValue = next;
  }

  function processText(node, stored) {
    const parent = node.parentElement;
    if (!parent || isSkippedEl(parent)) return;
    const cur = node.nodeValue || '';
    const core = norm(cur);
    if (!core) return;
    const rec = textRec.get(node);
    let src;
    if (rec && (!stored || cur.trim() === rec.out)) {
      if (stored && cur.trim() === rec.out) src = rec.src;
      else if (!stored && cur.trim() === rec.out && rec.out !== rec.src) return; // our own update
      else src = core;
    } else {
      src = core;
    }
    const tr = translateString(src, current);
    const nextRec = { src: src, out: tr };
    textRec.set(node, nextRec);
    applyText(node, src, cur, tr);
  }

  function processAttr(el, attr, stored) {
    if (!el || !el.getAttribute) return;
    const cur = el.getAttribute(attr);
    if (!cur) return;
    const core = norm(cur);
    if (!core) return;
    let map = attrRec.get(el);
    const rec = map && map[attr];
    let src;
    if (rec && (!stored || core === rec.out)) {
      if (stored && core === rec.out) src = rec.src;
      else if (!stored && core === rec.out && rec.out !== rec.src) return;
      else src = core;
    } else {
      src = core;
    }
    const tr = translateString(src, current);
    if (!map) { map = {}; attrRec.set(el, map); }
    map[attr] = { src: src, out: tr };
    if (tr === src && norm(cur) === src) return;
    if (tr !== cur) el.setAttribute(attr, tr);
  }

  function processTree(root) {
    if (!root) return;
    if (root.nodeType === 3) { processText(root, false); return; }
    if (root.nodeType !== 1 && root.nodeType !== 9 && root.nodeType !== 11) return;
    if (root.nodeType === 1) {
      if (isSkippedEl(root)) return;
      for (let i = 0; i < ATTRS.length; i++) processAttr(root, ATTRS[i], false);
    }
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null);
    const nodes = [];
    while (walker.nextNode()) nodes.push(walker.currentNode);
    for (let i = 0; i < nodes.length; i++) processText(nodes[i], false);
    if (root.querySelectorAll) {
      const all = root.querySelectorAll('[placeholder],[title],[aria-label]');
      for (let i = 0; i < all.length; i++) {
        for (let a = 0; a < ATTRS.length; a++) processAttr(all[i], ATTRS[a], false);
      }
    }
  }

  function applyAll(stored) {
    const roots = [document.body];
    for (let r = 0; r < roots.length; r++) {
      const walker = document.createTreeWalker(roots[r], NodeFilter.SHOW_TEXT, null);
      const nodes = [];
      while (walker.nextNode()) nodes.push(walker.currentNode);
      for (let i = 0; i < nodes.length; i++) processText(nodes[i], stored);
    }
    const all = document.querySelectorAll('[placeholder],[title],[aria-label]');
    for (let i = 0; i < all.length; i++) {
      for (let a = 0; a < ATTRS.length; a++) processAttr(all[i], ATTRS[a], stored);
    }
  }

  function startObserver() {
    if (observer) return;
    observer = new MutationObserver(muts => {
      if (current === 'en') return;
      for (let i = 0; i < muts.length; i++) {
        const m = muts[i];
        if (m.type === 'childList') {
          for (let j = 0; j < m.addedNodes.length; j++) processTree(m.addedNodes[j]);
        } else if (m.type === 'characterData') {
          processText(m.target, false);
        } else if (m.type === 'attributes') {
          processAttr(m.target, m.attributeName, false);
        }
      }
    });
    observer.observe(document.body, {
      childList: true, subtree: true, characterData: true,
      attributes: true, attributeFilter: ATTRS
    });
  }

  function detect() {
    try {
      const nav = (navigator.languages && navigator.languages[0]) || navigator.language || 'en';
      const base = String(nav).toLowerCase().split('-')[0];
      return CODES.indexOf(base) >= 0 ? base : 'en';
    } catch (e) { return 'en'; }
  }

  function setLanguage(code) {
    if (CODES.indexOf(code) < 0) code = 'en';
    const changed = code !== current;
    current = code;
    try {
      document.documentElement.lang = code === 'zh' ? 'zh-CN' : code;
      document.documentElement.dir = RTL.has(code) ? 'rtl' : 'ltr';
    } catch (e) {}
    if (changed) applyAll(true);
    if (code !== 'en') startObserver();
  }

  window.I18N = {
    languages: LANGS,
    detect: detect,
    current: function () { return current; },
    setLanguage: setLanguage,
    t: function (s) { return translateString(norm(s), current); },
    apply: function (root) { if (current !== 'en') processTree(root || document.body); }
  };
})();
