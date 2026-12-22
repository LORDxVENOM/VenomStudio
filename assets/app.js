(() => {
  'use strict';
  const N = typeof Native !== 'undefined' ? Native : null;
  const $ = (s, r=document) => r.querySelector(s);
  const $$ = (s, r=document) => Array.from(r.querySelectorAll(s));
  const esc = (s='') => String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;');
  const uid = () => 'id_' + Math.random().toString(36).slice(2,10);
  const now = () => Date.now();
  const fmtBytes = (n) => {
    n = Number(n||0); if (n < 1024) return n + ' B'; if (n < 1048576) return (n/1024).toFixed(0)+' KB';
    if (n < 1073741824) return (n/1048576).toFixed(0)+' MB'; return (n/1073741824).toFixed(2)+' GB';
  };
  const toast = (msg) => {
    const t = document.createElement('div'); t.className='toast'; t.textContent=msg; $('#toasts').appendChild(t);
    setTimeout(()=>{t.style.opacity='0'; t.style.transform='translateY(8px)';}, 2600);
    setTimeout(()=>t.remove(), 3000);
  };
  const call = (name, ...args) => {
    if (!N || typeof N[name] !== 'function') { console.warn('No native', name); return null; }
    try { return N[name](...args); } catch (e) { console.error(name, e); toast('Error: ' + e.message); return null; }
  };
  const jcall = (name, ...args) => {
    const r = call(name, ...args); if (r == null) return null;
    if (typeof r !== 'string') return r; try { return JSON.parse(r); } catch { return r; }
  };
  const T = (s) => (window.I18N ? I18N.t(s) : s);

  const PERSONAS = {
    builder: {name:'Builder', prompt:'You are a practical offline coding assistant. Build complete, working solutions. Prefer clear code, small steps, and concrete file changes. When showing code, use fenced code blocks with a language.'},
    debugger: {name:'Debugger', prompt:'You are a precise debugging assistant. Find the root cause, explain it briefly, then give the smallest safe fix. Show exact code changes when useful.'},
    explainer:{name:'Explainer', prompt:'You are a clear coding teacher. Explain simply and accurately. Use small examples and avoid unnecessary jargon.'},
    refactorer:{name:'Refactorer', prompt:'You are a careful refactoring assistant. Improve structure, naming, and safety without changing behavior unless asked. Point out risks and keep diffs small.'}
  };
  const CATALOG = [
    {id:'llama32-1b', name:'Llama 3.2 1B Instruct (Q4)', format:'GGUF', size:'0.8 GB', ram:'2 GB RAM', ctx:'8192', desc:'Fast and light. Good for phones with 2-3 GB RAM.', url:'https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf?download=true', file:'Llama-3.2-1B-Instruct-Q4_K_M.gguf'},
    {id:'qwen25-15b', name:'Qwen2.5 1.5B Instruct (Q4)', format:'GGUF', size:'1.1 GB', ram:'3 GB RAM', ctx:'32768', desc:'Strong small coder/chat model. Great default.', url:'https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/Qwen2.5-1.5B-Instruct-Q4_K_M.gguf?download=true', file:'Qwen2.5-1.5B-Instruct-Q4_K_M.gguf'},
    {id:'qwen25-coder-15b', name:'Qwen2.5 Coder 1.5B (Q4)', format:'GGUF', size:'1.1 GB', ram:'3 GB RAM', ctx:'32768', desc:'Coding-focused small model for code completion and fixes.', url:'https://huggingface.co/bartowski/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/main/Qwen2.5-Coder-1.5B-Instruct-Q4_K_M.gguf?download=true', file:'Qwen2.5-Coder-1.5B-Instruct-Q4_K_M.gguf'},
    {id:'smollm2-17b', name:'SmolLM2 1.7B Instruct (Q4)', format:'GGUF', size:'1.1 GB', ram:'3 GB RAM', ctx:'8192', desc:'Solid small assistant with low overhead.', url:'https://huggingface.co/bartowski/SmolLM2-1.7B-Instruct-GGUF/resolve/main/SmolLM2-1.7B-Instruct-Q4_K_M.gguf?download=true', file:'SmolLM2-1.7B-Instruct-Q4_K_M.gguf'},
    {id:'phi35-mini', name:'Phi-3.5 Mini Instruct (Q4)', format:'GGUF', size:'2.4 GB', ram:'5 GB RAM', ctx:'8192', desc:'Smarter reasoning, needs more RAM.', url:'https://huggingface.co/bartowski/Phi-3.5-mini-instruct-GGUF/resolve/main/Phi-3.5-mini-instruct-Q4_K_M.gguf?download=true', file:'Phi-3.5-mini-instruct-Q4_K_M.gguf'},
    {id:'gemma2-2b', name:'Gemma 2 2B Instruct (Q4)', format:'GGUF', size:'1.7 GB', ram:'4 GB RAM', ctx:'8192', desc:'Good quality Google Gemma GGUF for llama.cpp.', url:'https://huggingface.co/bartowski/gemma-2-2b-it-GGUF/resolve/main/gemma-2-2b-it-Q4_K_M.gguf?download=true', file:'gemma-2-2b-it-Q4_K_M.gguf'},
    {id:'smolvlm-500m', name:'SmolVLM 500M Instruct (Q8) · Vision', format:'GGUF', vision:true, size:'545 MB', ram:'2 GB RAM', ctx:'4096', desc:'Vision model: sees photos and answers questions about them. Downloads the matching mmproj projector automatically. Best for phones.', url:'https://huggingface.co/ggml-org/SmolVLM-500M-Instruct-GGUF/resolve/main/SmolVLM-500M-Instruct-Q8_0.gguf?download=true', file:'SmolVLM-500M-Instruct-Q8_0.gguf', mmprojUrl:'https://huggingface.co/ggml-org/SmolVLM-500M-Instruct-GGUF/resolve/main/mmproj-SmolVLM-500M-Instruct-Q8_0.gguf?download=true', mmprojFile:'mmproj-SmolVLM-500M-Instruct-Q8_0.gguf'},
    {id:'qwen25-vl-3b', name:'Qwen2.5-VL 3B Instruct (Q4) · Vision', format:'GGUF', vision:true, size:'2.8 GB', ram:'5 GB RAM', ctx:'8192', desc:'Smarter vision-language model for image understanding, OCR and detailed photo Q&A. Needs more RAM.', url:'https://huggingface.co/ggml-org/Qwen2.5-VL-3B-Instruct-GGUF/resolve/main/Qwen2.5-VL-3B-Instruct-Q4_K_M.gguf?download=true', file:'Qwen2.5-VL-3B-Instruct-Q4_K_M.gguf', mmprojUrl:'https://huggingface.co/ggml-org/Qwen2.5-VL-3B-Instruct-GGUF/resolve/main/mmproj-Qwen2.5-VL-3B-Instruct-Q8_0.gguf?download=true', mmprojFile:'mmproj-Qwen2.5-VL-3B-Instruct-Q8_0.gguf'},
    {id:'litert-qwen3', name:'Qwen3 0.6B (LiteRT-LM)', format:'LiteRT', size:'0.6 GB', ram:'2 GB RAM', ctx:'2048', desc:'Public LiteRT-LM model. Runs with the bundled LiteRT runtime.', url:'https://huggingface.co/gbpeck/Qwen3-0.6B-litertlm-jinja/resolve/main/Qwen3-0.6B.litertlm?download=true', file:'Qwen3-0.6B.litertlm'}
  ];

  const S = {
    screen:'chat', onboarded:false, onboardStep:0,
    settings:{}, models:[], downloads:[], server:{running:false,name:'',path:''},
    messages:[], generating:false, lastUser:'', attachments:[], attachFromFile:false, mcAttachFromFile:false,
    chats:[], activeChatId:'',
    mc:{path:'', report:null, chats:[], activeMcId:'', messages:[], generating:false, mcAttachments:[]},
    image:{models:[], gallery:[], selected:'', generating:false, log:'', listOpen:false, expandedPath:'', prog:null, lastProgMs:0, history:[], device:null, tierPref:'auto', tierResolved:'low', _lastReq:null},
    storageFreeText:'',
    skills:[], plugins:[], activeSkillIds:[], activePluginIds:[],
    tabs:[], activeTab:'', files:[], filePath:'',
    tree:[], treePath:'', previewPath:'',
    termTabs:[{id:'t1',name:'Terminal 1',out:'VenomStudio terminal\n',cwd:''}], activeTerm:'t1',
    linux:{installed:false, mode:'android', busy:false},
    agent:{on:false, running:false, stopped:false, steps:0}, _agentPending:{},
    wifey:{draftName:'', character:'mochi', size:100, overlayOk:false, importMode:'file', asset:'', assetMode:'builtin', assetOptions:{cols:4,rows:4,fps:8,frames:0}, preview:'', info:null, behavior:'idle', _probeToken:'', _probeTimer:null, _probeError:''},
    monitor:{data:null, hist:{cpu:[], gpu:[], ram:[]}, timer:null, rafActive:false, frames:0, fpsAt:0, fps:0, overlayOk:false, coreShown:-1},
    voice:{listening:false, base:''},
    git:{}, addMenu:false, pickedModel:null, engine:{installed:false}
  };
  function init() {
    bindUI();
    const st = jcall('init') || {};
    applyState(st);
    try { const initLang = appLanguage(); if (window.I18N) I18N.setLanguage(initLang); } catch (e) {}
    S.agent.on = !!S.settings.agent;
    renderAgentToggle();
    // Keep saved wifey companions on screen when the app opens.
    setTimeout(() => {
      try {
        const shown = (S.settings.wifeyes || []).filter(w => w && w.shown);
        if (shown.length && jcall('hasOverlayPermission')) call('syncWifeyes');
      } catch (e) {}
    }, 900);
    // Default theme: if the settings say bgImage="1" but no background is set
    // yet, load the bundled default theme image.
    if (S.settings.bgImage === '1') {
      try {
        const cur = $('#bg-img') && $('#bg-img').style.backgroundImage;
        if (!cur || cur === 'none' || cur.indexOf('url(') !== 0) {
          const url = jcall('assetImage', 'venomstudio-theme.jpg');
          if (typeof url === 'string' && url.indexOf('data:image') === 0) setBackground(url);
        }
      } catch (e) {}
    }
    renderFocusBanner();
    if (S._workspaceMigrated) call('setWorkspace', S.settings.workspace);
    loadSkills();
    loadPlugins();
    loadActiveSkillPlugin();
    loadMc();
    renderAll();
    if (!S.settings.onboarded) showOnboarding(0);
    else hideOnboarding();
    // Defer the folder/stat work so the first frame paints immediately.
    // The model list arrives via the modelsChanged event from a worker thread.
    setTimeout(() => { try { refreshGitSummary(); refreshStorage(); } catch(e) {} }, 0);
    // restore draft
    const draft = localStorage.getItem('vs_draft') || '';
    if (draft) $('#chatInput').value = draft;
    autosizeChat();
  }

  const DEFAULT_WORKSPACE = '/storage/emulated/0/VenomStudio';
  const CHAT_DIR = '/storage/emulated/0/VenomStudio/Chat';
  const MC_CHAT_DIR = '/storage/emulated/0/VenomStudio/Minecraft';
  function normalizeWorkspace(w) {
    if (!w || !String(w).trim()) return DEFAULT_WORKSPACE;
    return w;
  }
  function applyState(st) {
    if (st.settings) S.settings = st.settings; else S.settings = st;
    S.settings = Object.assign({
      onboarded:false, workspace:'/storage/emulated/0/VenomStudio', theme:'dark', bgImage:'', blur:0, dim:35, cardAlpha:62,
      fontSize:14, tabSize:4, temp:0.7, topP:0.9, maxTokens:512, systemPrompt:'', template:'auto', persona:'builder',
      modelPath:'', ctx:4096, threads:4, liveReload:true, sidebar:true,
      imageBackend:'auto', focus:false, imageModelPath:'', imageThreads:10, agent:false, speakReplies:false,
      wifeyAllowed:[], wifeyes:[], wifeySpeak:true, ttsVoice:'',
      language:(window.I18N ? I18N.detect() : 'en')
    }, S.settings||{});
    if (window.I18N) {
      const okLang = I18N.languages.some(l => l.code === S.settings.language);
      if (!okLang) S.settings.language = I18N.detect();
    }
    const _wsBefore = S.settings.workspace;
    S.settings.workspace = normalizeWorkspace(S.settings.workspace);
    S._workspaceMigrated = !!_wsBefore && _wsBefore !== S.settings.workspace;
    S.onboarded = !!S.settings.onboarded;
    S.models = st.models || S.models || [];
    S.downloads = st.downloads || [];
    S.server = st.server || S.server;
    S.engine = {installed: !!st.engine, git: !!st.git};
    S.filePath = S.settings.workspace || '/storage/emulated/0/VenomStudio';
    S.treePath = S.filePath;
    S.previewPath = S.filePath + '/index.html';
    applyTheme();
    migrateWifeyes();
    if (st.backgroundData) setBackground(st.backgroundData);
    // If a background image exists it is decoded by the native side on a worker
    // thread and pushed as a 'background' event; never block startup for it.
  }

  function bindUI() {
    $$('.nav-item').forEach(btn => btn.addEventListener('click', () => go(btn.dataset.screen)));
    $('#menuBtn').onclick = () => { $('#sidebar').classList.toggle('open'); $('#scrim').classList.toggle('show'); };
    $('#scrim').onclick = closeSidebar;
    $('#themeBtn').onclick = cycleTheme;
    $('#modelPill').onclick = () => openModelSwitcher();
    $('#projectName').onclick = () => {
      promptModal('Workspace folder', 'This is where your projects and models live.', S.settings.workspace || '/storage/emulated/0/VenomStudio', (v)=>{ if(v){ call('setWorkspace', v); S.settings.workspace=v; $('#projectName').textContent = projectLabel(v); refreshFiles(); refreshTree(); } });
    };
    $('#attachBtn').onclick = openAttachSheet;
    $('#newChatBtn').onclick = newChat;
    $('#agentToggle').onclick = toggleAgent;
    $('#chatBackBtn').onclick = () => go('chatlist');
    $('#chatListSearch').oninput = renderChatList;
    $('#importSkillBtn').onclick = () => promptGithubImport('skill');
    $('#importPluginBtn').onclick = () => promptGithubImport('plugin');
    $('#skillSearch').oninput = renderSkills;
    $('#skillAllBtn').onclick = () => setAllActive('skill', true);
    $('#skillNoneBtn').onclick = () => setAllActive('skill', false);
    $('#pluginSearch').oninput = renderPlugins;
    $('#pluginAllBtn').onclick = () => setAllActive('plugin', true);
    $('#pluginNoneBtn').onclick = () => setAllActive('plugin', false);
    $('#sendBtn').onclick = onSend;
    $('#micBtn').onclick = toggleVoice;
    $('#speakStopBtn').onclick = () => { call('stopSpeak'); };
    $('#chatInput').addEventListener('keydown', e => {
      if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); onSend(); }
    });
    $('#chatInput').addEventListener('input', () => { autosizeChat(); localStorage.setItem('vs_draft', $('#chatInput').value); });
    $('#clearChatBtn').onclick = () => { if (S.generating) return; S.messages=[]; saveChat(); renderChat(); };
    $('#saveBtn').onclick = saveActiveFile;
    $('#runBtn').onclick = runActiveFile;
    $('#previewBtn').onclick = previewActiveFile;
    $('#treeToggle').onclick = () => $('#filePanel').classList.toggle('open');
    $('#treeRefreshBtn').onclick = () => refreshTree();
    $('#newFileBtn').onclick = () => newFileIn(S.treePath || S.settings.workspace);
    $('#emptyNewFile').onclick = () => newFileIn(S.treePath || S.settings.workspace);
    $('#filesUp').onclick = () => { const p = parentDir(S.filePath); if (p) { S.filePath=p; refreshFiles(); } };
    $('#filesRefresh').onclick = refreshFiles;
    $('#filesNewFile').onclick = () => newFileIn(S.filePath);
    $('#filesNewDir').onclick = () => newDirIn(S.filePath);
    $('#termInput').addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); runTerm(); } });
    $('#termKill').onclick = () => call('shellKill');
    $('#termLinux').onclick = toggleTermLinux;
    refreshLinuxStatus();
    $('#cloneBtn').onclick = cloneRepo;
    $$('#gitActions [data-git]').forEach(b => b.onclick = () => gitAction(b.dataset.git));
    $('#fabAdd').onclick = toggleAddMenu;
    $('#mcPickFolder').onclick = () => call('pickMinecraftFolder');
    $('#mcPickZip').onclick = () => call('pickMinecraftZip');
    $('#mcAnalyze').onclick = mcAnalyze;
    $('#mcNewChat').onclick = newMcChat;
    $('#mcBackToList').onclick = () => go('minecraft');
    $('#mcAttach').onclick = mcAttachSheet;
    $('#mcSend').onclick = mcSend;
    $('#mcClear').onclick = () => {
      if (S.mc.generating) return;
      S.mc.messages = []; persistMcChat(); renderMcMsgList();
    };
    $('#mcInput').addEventListener('keydown', e => {
      if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); mcSend(); }
    });
    $('#mcInput').addEventListener('input', autosizeMc);
    $('#imageGenerate').onclick = generateImage;
    $('#imageBackend').onchange = (e) => { S.settings.imageBackend = e.target.value; S.image._gpuFallbackTried = false; saveSettings({imageBackend: e.target.value}); renderImageBackendStatus(); refreshImageDeviceInfo(); };
    const imgThreads = $('#imageThreads');
    if (imgThreads) {
      imgThreads.value = Number(S.settings.imageThreads || 10);
      imgThreads.onchange = (e) => { const v = Math.max(1, Math.min(16, parseInt(e.target.value,10)||10)); e.target.value = v; S.settings.imageThreads = v; saveSettings({imageThreads:v}); };
    }
    const devStatus = $('#imageDeviceStatus');
    if (devStatus) devStatus.onclick = () => {
      S._sysGpu = undefined;               // re-read the real GPU from the system
      try { S.image.device = jcall('imageRefreshGpu') || S.image.device; } catch(e) {}
      refreshImageDeviceInfo();
      toast('Re-probed GPU devices');
    };
    $('#imageFocus').onchange = (e) => toggleFocus();
    $('#imageAddHf').onclick = () => openHfSheet(true);
    $('#imageAddLocal').onclick = () => call('pickModelFile');
    $('#imageAddRemote').onclick = () => openRemoteSheet(true);
    $('#imageCancel').onclick = () => { call('cancelImage'); toast('Stopping image generation…'); };
    const tierSel = $('#imageTier'); if (tierSel) tierSel.onchange = (e) => { setImageTier(e.target.value); };
    const retryBtn = $('#imageRetry'); if (retryBtn) retryBtn.onclick = () => { if (S.image._lastReq) { retryLastImage(); } else { generateImage(); } };
    $$('#imagePromptPresets [data-preset]').forEach(b => b.onclick = () => { const p=$('#imagePrompt'); if(p){ p.value=b.dataset.preset; p.focus(); } });
    const imh = $('#imageModelHeader'); if (imh) imh.onclick = () => { S.image.listOpen = !S.image.listOpen; renderImageStudio(); };
    const fb = $('#focusBanner'); if (fb) fb.onclick = () => { S.settings.focus=false; applyFocus(); };
    const fbc = $('#focusBannerChat'); if (fbc) fbc.onclick = () => { S.settings.focus=false; applyFocus(); };
    $('#mcPath').addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); mcAnalyze(); } });
    $('#previewGo').onclick = () => loadPreview($('#previewPath').value.trim());
    $('#previewReload').onclick = () => loadPreview($('#previewPath').value.trim(), true);
    $('#previewWidth').onchange = () => { const stage=$('#previewStage'); stage.className='preview-stage ' + ($('#previewWidth').value||''); };
    $('#liveReload').onchange = () => { S.settings.liveReload = $('#liveReload').checked; saveSettings({liveReload:S.settings.liveReload}); };
    document.addEventListener('click', (e) => {
      const menu = $('.add-menu'); const fab = $('#fabAdd');
      if (S.addMenu && menu && !menu.contains(e.target) && !fab.contains(e.target)) { S.addMenu=false; menu.remove(); fab.innerHTML='<svg class="ico"><use href="#i-plus"/></svg>'; }
    });
  }

  // Periodic thermal/memory refresh for Image Studio
  setInterval(() => {
    try {
      if (S.screen === 'image' && !S.image.generating) { refreshImageThermal(); refreshImageMemory(); }
    } catch(e) {}
  }, 10000);
  // GPU status refresh (cached read; the JVM probes on a worker thread only when stale)
  setInterval(() => {
    try {
      if (S.screen === 'image' && !S.image.generating && !S.image._probePending) refreshImageDeviceInfo();
    } catch(e) {}
  }, 20000);

  function closeSidebar(){ $('#sidebar').classList.remove('open'); $('#scrim').classList.remove('show'); }
  function go(screen) {
    if (screen !== 'monitor') { try { monitorStop(); } catch (e) {} }
    S.screen = screen;
    $$('.nav-item').forEach(b => b.classList.toggle('active', b.dataset.screen === screen));
    $$('.screen').forEach(s => s.classList.toggle('active', s.id === 'screen-' + screen));
    closeSidebar();
    if (screen === 'chatlist') renderChatList();
    if (screen === 'skills') renderSkills();
    if (screen === 'plugins') renderPlugins();
    if (screen === 'files') refreshFiles();
    if (screen === 'editor') { if (!S.tree.length) refreshTree(); renderEditor(); }
    if (screen === 'models') { refreshModels(); renderDownloads(); }
    if (screen === 'image') { setTimeout(loadImageStudio, 150); }
    if (screen === 'minecraft') { loadMc(); renderMinecraft(); }
    if (screen === 'mcchat') { renderMcChatActive(); }
    if (screen === 'wifey') renderWifey();
    if (screen === 'monitor') { renderMonitor(); monitorStart(); }
    if (screen === 'settings') renderSettings();
    if (screen === 'git') refreshGitSummary();
    if (screen === 'preview') { $('#previewPath').value = S.previewPath || (S.settings.workspace+'/index.html'); if (!$('#previewFrame').src || $('#previewFrame').src==='about:blank') loadPreview($('#previewPath').value); }
  }

  function projectLabel(path) {
    if (!path) return 'VenomStudio';
    const parts = path.replace(/\/+$/,'').split('/');
    const last = parts[parts.length-1] || 'VenomStudio';
    return last;
  }

  function renderAll() {
    $('#projectName').textContent = projectLabel(S.settings.workspace);
    $('#previewPath').value = S.previewPath || (S.settings.workspace + '/index.html');
    $('#liveReload').checked = !!S.settings.liveReload;
    renderModelPill();
    renderPersonas();
    renderChat();
    renderChatList();
    renderSkills();
    renderPlugins();
    renderActiveSkillBar();
    renderTabs();
    renderEditor();
    // The models list can hold thousands of rows; only build that DOM when the
    // Models screen is actually visible (go('models') renders it on demand).
    if (S.screen === 'models') renderModels();
    renderCatalog();
    renderDownloads();
    renderMinecraft();
    renderWifey();
    renderFiles();
    renderTree();
    renderTerm();
    renderSettings();
    updateEngineMini();
  }

  function applyTheme() {
    const t = S.settings.theme || 'dark';
    document.documentElement.setAttribute('data-theme', t === 'custom' ? 'dark' : t);
    document.documentElement.style.setProperty('--blur', (Number(S.settings.blur)||0) + 'px');
    document.documentElement.style.setProperty('--dim', String((Number(S.settings.dim)||0) / 100));
    document.documentElement.style.setProperty('--card-alpha', String((Number(S.settings.cardAlpha)||62) / 100));
    document.documentElement.style.setProperty('--font', (Number(S.settings.fontSize)||14) + 'px');
    document.documentElement.setAttribute('data-glass', '1');
    $('#themeIcon').innerHTML = '<use href="#i-' + (t === 'light' ? 'sun' : 'moon') + '"/>';
    const meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.content = t === 'light' ? '#f5f5f7' : (t === 'purple' ? '#120d1d' : '#0f0f12');
  }

  function setBackground(dataUrl) {
    const bg = $('#bg');
    if (dataUrl) {
      $('#bg-img').style.backgroundImage = `url('${dataUrl}')`;
      bg.classList.add('has-image');
      document.documentElement.setAttribute('data-glass','1');
    } else {
      $('#bg-img').style.backgroundImage = '';
      bg.classList.remove('has-image');
    }
  }

  function cycleTheme() {
    const order = ['dark','light','purple','custom'];
    const cur = S.settings.theme || 'dark';
    const next = order[(order.indexOf(cur)+1) % order.length];
    S.settings.theme = next;
    if (next !== 'custom') S.settings.bgImage = S.settings.bgImage; // keep image
    saveSettings({theme: next});
    applyTheme();
    if (S.screen === 'settings') renderSettings();
  }

  function saveSettings(patch) {
    Object.assign(S.settings, patch||{});
    call('saveSettings', JSON.stringify(patch||S.settings));
  }
  // ---------- state rendering ----------
  function renderModelPill() {
    const loaded = !!S.server.running && !!S.server.name;
    $('#modelDot').className = 'dot ' + (loaded ? 'ok' : (S.engine.installed ? 'warn' : ''));
    $('#modelPillText').textContent = loaded ? ((S.server.vision ? '👁 ' : '') + S.server.name) : 'No model loaded';
    $('#composerModel').textContent = loaded ? (S.server.name + (S.server.vision ? ' · Vision' : '')) : 'No model loaded';
    const imgSel = (!loaded && S.image && S.image.selected) ? ((S.image.models||[]).find(m=>m.path===S.image.selected&&m.kind==='image')||null) : null;
    $('#engineMiniText').textContent = loaded ? S.server.name : (imgSel ? imgSel.name : (S.engine.installed ? 'engine ready' : 'engine not installed'));
    $('#engineDot').className = 'dot ' + (loaded ? 'ok' : (S.engine.installed ? 'warn' : ''));
    const mcLbl = $('#mcModelLabel');
    if (mcLbl) mcLbl.textContent = loaded ? ('Model: ' + S.server.name) : 'No model loaded';
  }

  function updateEngineMini() { renderModelPill(); }

  function refreshModels(silent) {
    const list = jcall('listModels');
    if (Array.isArray(list)) S.models = list;
    if (!silent) renderModels();
    renderModelPill();
  }

  function refreshStorage() {
    const st = jcall('lightState');
    if (st) {
      if (st.freeText) { $('#storageChip span').textContent = st.freeText + ' free'; $('#imageStorageChip span').textContent = st.freeText + ' free'; S.storageFreeText = st.freeText; }
      if (st.device) S.device = st.device;
      if (st.server) S.server = st.server;
      if (st.engine !== undefined) S.engine.installed = !!st.engine;
      if (st.git !== undefined) S.engine.git = !!st.git;
    }
    renderModelPill();
  }

  // ---------- onboarding ----------
  let obStep = 0;
  function showOnboarding(step) {
    obStep = step || 0;
    $('#onboarding').classList.remove('hidden');
    $('#app').classList.add('hidden');
    renderOnboarding();
  }
  function hideOnboarding() {
    $('#onboarding').classList.add('hidden');
    $('#app').classList.remove('hidden');
  }
  function renderOnboarding() {
    const steps = ['welcome','storage','workspace','engine','model','done'];
    const total = steps.length;
    const step = steps[obStep] || 'welcome';
    const granted = !!jcall('isStorageGranted');
    const ws = S.settings.workspace || '/storage/emulated/0/VenomStudio';
    const dots = steps.map((_,i)=>`<div class="step-dot ${i===obStep?'active':''} ${i<obStep?'done':''}"></div>`).join('');
    let body = '';
    if (step === 'welcome') {
      body = `
        <img class="hero-mark" src="icon.png" alt="VenomStudio">
        <h1>Welcome to<br>VenomStudio</h1>
        <p class="lead">A fast, offline coding studio for Android. Your code and chats stay on your phone — no cloud AI, no tokens, no login.</p>
        <div class="feature-grid">
          <div class="feature"><svg class="ico"><use href="#i-lock"/></svg><strong>100% offline</strong><span>No account, no API keys, no usage limits. Ever.</span></div>
          <div class="feature"><svg class="ico"><use href="#i-cpu"/></svg><strong>Local models</strong><span>Run GGUF & LiteRT models with the bundled on-device engine.</span></div>
          <div class="feature"><svg class="ico"><use href="#i-editor"/></svg><strong>Real tools</strong><span>Editor, terminal, Git, browser preview — made for phones.</span></div>
        </div>
        <div class="onboard-actions"><div class="left"></div><div class="right"><button class="big-btn" id="obNext">Get Started</button></div></div>`;
    } else if (step === 'storage') {
      body = `
        <h2>Storage access</h2>
        <p class="lead">VenomStudio needs file access to open your projects, save files, and keep downloaded models in your workspace. Everything stays on your device.</p>
        <div class="perm-box">
          <svg class="ico" style="width:28px;height:28px;color:var(--accent)"><use href="#i-folder"/></svg>
          <div><strong>All files access</strong><div class="tiny">Used only for your project folder and local models.</div></div>
          <div class="state ${granted?'ok':'no'}" id="permState">${granted?'Granted':'Not granted'}</div>
        </div>
        <div class="onboard-actions">
          <div class="left"><button class="big-btn secondary" id="obBack">Back</button></div>
          <div class="right">
            <button class="big-btn secondary" id="obGrant">${granted?'Check again':'Allow access'}</button>
            <button class="big-btn" id="obNext">${granted?'Continue':'Continue'}</button>
          </div>
        </div>
        <p class="small-note" style="margin-top:14px">You can continue now and grant access later in Android settings if your device handles it differently.</p>`;
    } else if (step === 'workspace') {
      body = `
        <h2>Choose your workspace</h2>
        <p class="lead">Projects and downloaded models are stored here. You can change it later in Settings.</p>
        <label class="field-label">Workspace folder</label>
        <div class="path-row">
          <input id="obWorkspace" value="${esc(ws)}" spellcheck="false">
          <button class="ghost-btn" id="obPickFolder"><svg class="ico"><use href="#i-folder"/></svg> Change</button>
        </div>
        <p class="small-note" style="margin-top:12px">Default: <code>/storage/emulated/0/VenomStudio</code>. The folder will be created if it doesn’t exist.</p>
        <div class="onboard-actions"><div class="left"><button class="big-btn secondary" id="obBack">Back</button></div><div class="right"><button class="big-btn" id="obNext">Continue</button></div></div>`;
    } else if (step === 'engine') {
      const installed = !!S.engine.installed;
      body = `
        <h2>Install the local engine</h2>
        <p class="lead">VenomStudio bundles a small on-device inference engine (llama.cpp). It runs models on your CPU — no internet required after setup.</p>
        <div class="perm-box" style="margin-top:20px">
          <svg class="ico" style="width:28px;height:28px;color:var(--accent)"><use href="#i-cpu"/></svg>
          <div><strong>Offline engine</strong><div class="tiny">One-time setup · stored privately in the app · no download needed.</div></div>
          <div class="state ${installed?'ok':'no'}" id="engineState">${installed?'Ready':'Not installed'}</div>
        </div>
        <div class="progress-big"><div id="engBar" style="width:${installed?100:0}%"></div></div>
        <div class="progress-label"><span id="engLabel">${installed?'Engine is ready.':'Ready to install.'}</span><span id="engPct">${installed?'100%':'0%'}</span></div>
        <div class="mini-log" id="engLog">${installed?'llama.cpp engine is installed and ready.':''}</div>
        <div class="onboard-actions"><div class="left"><button class="big-btn secondary" id="obBack">Back</button></div><div class="right"><button class="big-btn" id="obInstall">${installed?'Continue':'Install engine'}</button></div></div>`;
    } else if (step === 'model') {
      body = `
        <h2>Add your first model</h2>
        <p class="lead">Pick a local model to power chat. You can download a recommended one, or import a model file you already have.</p>
        <div class="model-pick-grid">
          <div class="pick-card" id="obCatalog"><svg class="pick-ico"><use href="#i-download"/></svg><strong>Download from catalog</strong><span>Recommended GGUF models with size and RAM info.</span></div>
          <div class="pick-card" id="obImport"><svg class="pick-ico"><use href="#i-folder"/></svg><strong>Import from phone</strong><span>Pick a .gguf or .tflite / .litertlm file you already downloaded.</span></div>
        </div>
        <div id="obModelArea" style="margin-top:16px"></div>
        <div class="onboard-actions"><div class="left"><button class="big-btn secondary" id="obBack">Back</button></div><div class="right"><button class="big-btn secondary" id="obSkip">Skip for now</button></div></div>`;
    } else if (step === 'done') {
      body = `
        <div style="text-align:center;padding:10px 0">
          <img class="hero-mark" src="icon.png" alt="VenomStudio" style="margin:0 auto 20px">
          <h1>You're ready</h1>
          <p class="lead" style="margin-left:auto;margin-right:auto">VenomStudio is set up. No login, no cloud, no limits — just you and your code.</p>
          <div class="feature-grid" style="margin-top:28px;text-align:left">
            <div class="feature"><strong>Local & private</strong><span>Chats and files never leave your device.</span></div>
            <div class="feature"><strong>Switch models</strong><span>Load, unload, or swap models anytime from Models.</span></div>
            <div class="feature"><strong>Build anything</strong><span>Use Builder, Debugger, Explainer, or Refactorer personas.</span></div>
          </div>
          <button class="big-btn" id="obFinish" style="margin-top:10px;min-width:220px">Open VenomStudio</button>
        </div>`;
    }

    $('#onboarding').innerHTML = `
      <div class="onboard-shell">
        <div class="onboard-top">
          <div class="onboard-brand"><img src="icon.png" alt=""><div><strong>VenomStudio</strong><span>Offline setup</span></div></div>
          <div class="step-dots">${dots}</div>
        </div>
        <div class="onboard-card glass">${body}</div>
      </div>`;
    bindOnboarding(step);
  }
  function bindOnboarding(step) {
    const back = $('#obBack'); if (back) back.onclick = () => { obStep = Math.max(0, obStep-1); renderOnboarding(); };
    if (step === 'welcome') $('#obNext').onclick = () => { obStep=1; renderOnboarding(); };
    if (step === 'storage') {
      $('#obGrant').onclick = () => { call('requestStorage'); setTimeout(()=>{ renderOnboarding(); }, 800); };
      $('#obNext').onclick = () => { obStep=2; renderOnboarding(); };
    }
    if (step === 'workspace') {
      $('#obPickFolder').onclick = () => call('pickFolder');
      $('#obNext').onclick = () => {
        const v = $('#obWorkspace').value.trim() || '/storage/emulated/0/VenomStudio';
        call('setWorkspace', v); S.settings.workspace = v;
        $('#projectName').textContent = projectLabel(v);
        obStep=3; renderOnboarding();
      };
    }
    if (step === 'engine') {
      $('#obInstall').onclick = () => {
        if (S.engine.installed) { obStep=4; renderOnboarding(); return; }
        $('#obInstall').disabled = true; $('#obInstall').textContent = 'Installing…';
        call('installEngine');
      };
    }
    if (step === 'model') {
      $('#obCatalog').onclick = () => renderObCatalog();
      $('#obImport').onclick = () => call('pickModelFile');
      $('#obSkip').onclick = () => { obStep=5; renderOnboarding(); };
    }
    if (step === 'done') {
      $('#obFinish').onclick = () => {
        S.settings.onboarded = true; saveSettings({onboarded:true}); call('setOnboarded', true);
        hideOnboarding(); go('models'); toast('Welcome to VenomStudio');
      };
    }
  }

  function renderObCatalog() {
    const area = $('#obModelArea');
    const gguf = CATALOG.filter(m=>m.format==='GGUF').slice(0,4);
    const litert = CATALOG.filter(m=>m.format==='LiteRT').slice(0,2);
    area.innerHTML = `
      <div class="section-row" style="margin:6px 0 10px"><h3>Recommended GGUF Models</h3><span>llama.cpp local engine</span></div>
      <div class="catalog">${gguf.map(m=>catalogCard(m,true)).join('')}</div>
      <div class="section-row" style="margin:14px 0 10px"><h3>Recommended LiteRT-LM Models</h3><span>LiteRT runtime</span></div>
      <div class="catalog">${litert.map(m=>catalogCard(m,true)).join('')}</div>
      <p class="small-note" style="margin-top:10px">After download finishes, open Models to load it. You can also skip and add one later.</p>`;
    area.querySelectorAll('[data-dl]').forEach(btn => btn.onclick = () => {
      const item = CATALOG.find(x=>x.id===btn.dataset.dl); if (!item) return;
      startCatalogDownload(item); toast('Download started: ' + item.name);
      btn.textContent = 'Downloading…'; btn.disabled = true;
    });
  }

  // ---------- modals / sheets ----------
  function closeModal(){ $('#modalRoot').innerHTML=''; }
  function showModal(html) {
    $('#modalRoot').innerHTML = `<div class="modal-backdrop" id="modalBg"><div class="modal glass">${html}</div></div>`;
    $('#modalBg').addEventListener('click', (e)=>{ if(e.target.id==='modalBg') closeModal(); });
  }
  function promptModal(title, msg, value, onOk, okText='Save') {
    showModal(`<h3>${esc(title)}</h3><p>${esc(msg||'')}</p>
      <input id="modalInput" type="text" value="${esc(value||'')}" spellcheck="false">
      <div class="row"><button class="ghost-btn" id="modalCancel">Cancel</button><button class="primary-btn" id="modalOk">${esc(okText)}</button></div>`);
    $('#modalCancel').onclick = closeModal;
    $('#modalOk').onclick = () => { const v=$('#modalInput').value; closeModal(); onOk(v); };
    $('#modalInput').focus(); $('#modalInput').select();
  }
  function confirmModal(title, msg, onOk, okText='Delete', danger=true) {
    showModal(`<h3>${esc(title)}</h3><p>${esc(msg||'')}</p>
      <div class="row"><button class="ghost-btn" id="modalCancel">Cancel</button><button class="${danger?'danger-btn':'primary-btn'}" id="modalOk">${esc(okText)}</button></div>`);
    $('#modalCancel').onclick = closeModal;
    $('#modalOk').onclick = () => { closeModal(); onOk(); };
  }
  function closeSheet(){ $('#sheetRoot').innerHTML=''; }
  function showSheet(html) {
    $('#sheetRoot').innerHTML = `<div class="sheet-backdrop" id="sheetBg"><div class="sheet glass"><div class="sheet-handle"></div>${html}</div></div>`;
    $('#sheetBg').addEventListener('click', (e)=>{ if(e.target.id==='sheetBg') closeSheet(); });
  }

  function parentDir(path) {
    if (!path) return '';
    const p = path.replace(/\/+$/,''); const i = p.lastIndexOf('/');
    if (i <= 0) return '/'; return p.slice(0,i);
  }
  function joinPath(dir, name) { return (dir.replace(/\/+$/,'') + '/' + name).replace(/\/+/g,'/'); }
  function basename(path) { if(!path) return ''; const p=path.replace(/\/+$/,''); return p.slice(p.lastIndexOf('/')+1)||p; }
  // ---------- image studio ----------
  function loadImageStudio(preferName) {
    // Paint the screen with what is already known first. The bridge calls below
    // are synchronous and can take seconds on a big model folder, so each one
    // runs in its own task — the UI draws in between instead of freezing.
    renderDownloads();
    renderImageStudio();
    setTimeout(() => {
      try {
        S.image.models = jcall('imageModels') || [];
        // Keep a valid selection: just-downloaded/imported model first, then the
        // saved choice, then the first image model — so the list is always usable
        // and switching between models is just a tap on a row.
        const usable = (S.image.models || []).filter(m => m.kind === 'image');
        let want = '';
        if (preferName) {
          const hit = usable.find(m => m.name === preferName || m.path.endsWith('/' + preferName));
          if (hit) want = hit.path;
        }
        if (!want && !(usable.some(m => m.path === S.image.selected))) {
          const saved = usable.find(m => m.path === (S.settings.imageModelPath || ''));
          want = (saved || usable[0] || {}).path || '';
        }
        if (want && want !== S.image.selected) {
          S.image.selected = want;
          saveSettings({imageModelPath: want});
        } else if (!want) {
          S.image.selected = '';
        }
        renderDownloads();
        renderImageStudio();
        loadImageTier();
      } catch(e) {}
    }, 0);
    setTimeout(() => {
      try {
        S.image.gallery = jcall('imageGallery') || [];
        renderImageStudio();
        loadImageHistory();
      } catch(e) {}
    }, 0);
    setTimeout(() => {
      try {
        refreshImageDeviceInfo();
        refreshImageMemory();
        refreshImageThermal();
      } catch(e) {}
    }, 0);
  }

  function imageKindBadge(m) {
    if (m.kind === 'image') return '<span class="badge litert">diffusion</span>';
    if (m.kind === 'image-unsupported') return '<span class="badge warn">AuraFlow · unsupported</span>';
    return '<span class="badge">text model</span>';
  }

  function imageModelRes(name) {
    const n = (name||'').toLowerCase();
    if (n.includes('sdxl') || n.includes('1024')) return '1024x1024';
    if (n.includes('768')) return '768x768';
    return '512x512';
  }

  // Light single-file diffusion GGUF that fits most phones (~3 GB RAM).
  const IMAGE_RECOMMENDED = {
    name:'Stable Diffusion 1.5 (Q4_0)',
    desc:'Light single-file diffusion model that fits phones with about 3 GB free RAM. Best default for Image Studio.',
    size:'~1.1 GB', ram:'3 GB RAM', ctx:'512x512',
    url:'https://huggingface.co/second-state/stable-diffusion-v1-5-GGUF/resolve/main/stable-diffusion-v1-5-pruned-emaonly-Q4_0.gguf?download=true',
    file:'stable-diffusion-v1-5-pruned-emaonly-Q4_0.gguf'
  };
  function renderRecommendedImage() {
    const box = $('#recommendedImageModel');
    if (!box) return;
    const installed = (S.image.models || []).filter(m => m.kind === 'image');
    if (installed.length) {
      const pick = installed.find(m => m.path === S.image.selected)
        || installed.slice().sort((a, b) => (a.size || 0) - (b.size || 0))[0];
      const isSel = S.image.selected === pick.path;
      box.innerHTML = `<div class="catalog-card">
        <div class="catalog-top"><div><h4>${esc(pick.name)}</h4><span class="badge recommended">Recommended</span></div><span class="badge litert">diffusion</span></div>
        <p>Ready on your phone — tap Use to select it for generation.</p>
        <div class="catalog-meta"><span>${esc(pick.sizeText || fmtBytes(pick.size))}</span><span>${esc(imageModelRes(pick.name))}</span><span class="badge installed">Downloaded</span></div>
        <div class="catalog-actions">
          ${isSel ? '<span class="loaded-badge">✓ Selected</span>' : '<button class="primary-btn" data-irecuse="1">Use this model</button>'}
        </div>
      </div>`;
      const btn = box.querySelector('[data-irecuse]');
      if (btn) btn.onclick = () => {
        S.image.selected = pick.path;
        saveSettings({imageModelPath: pick.path});
        renderImageStudio();
        renderModelPill();
        toast('Switched to ' + pick.name);
      };
      return;
    }
    box.innerHTML = `<div class="catalog-card">
      <div class="catalog-top"><div><h4>${esc(IMAGE_RECOMMENDED.name)}</h4><span class="badge recommended">Recommended</span></div><span class="badge litert">diffusion</span></div>
      <p>${esc(IMAGE_RECOMMENDED.desc)}</p>
      <div class="catalog-meta"><span>${esc(IMAGE_RECOMMENDED.size)}</span><span>${esc(IMAGE_RECOMMENDED.ram)}</span><span>ctx ${esc(IMAGE_RECOMMENDED.ctx)}</span></div>
      <div class="catalog-actions"><button class="primary-btn" data-irecdl="1"><svg class="ico"><use href="#i-download"/></svg> Download</button></div>
    </div>`;
    const dl = box.querySelector('[data-irecdl]');
    if (dl) dl.onclick = () => call('startDownload', IMAGE_RECOMMENDED.url, IMAGE_RECOMMENDED.file, 'image');
  }

  function renderImageStudio() {
    const chip = $('#imageRuntimeChip');
    if (chip) chip.textContent = call('imageRuntimeReady') ? 'image engine ready' : 'image engine missing';
    // Light stats only — full getState() re-reads the background image + model list and made this screen crawl.
    const st = (S._lightStateCache && (Date.now() - (S._lightStateCacheAt||0) < 5000)) ? S._lightStateCache : ((S._lightStateCache = jcall('lightState') || {}), (S._lightStateCacheAt = Date.now()), S._lightStateCache);
    if (st.device) S.device = st.device;
    const dev = S.device || {};
    const freeText = st.freeText || S.storageFreeText || '';
    if (st.freeText) { const _isc = $('#imageStorageChip span'); if (_isc) _isc.textContent = st.freeText + ' free'; S.storageFreeText = st.freeText; }
    if ($('#imageStorageFree')) $('#imageStorageFree').textContent = (freeText ? freeText + ' free' : '—');
    if ($('#imageRamFree')) $('#imageRamFree').textContent = (dev.ramAvailMb != null ? Math.round(dev.ramAvailMb) + ' MB' : '—') + ' free';
    if ($('#imageRamTotal')) $('#imageRamTotal').textContent = (dev.ramTotalMb != null ? Math.round(dev.ramTotalMb) + ' MB' : '—') + ' total';
    if ($('#imageRamChip')) $('#imageRamChip').textContent = (dev.ramAvailMb != null ? Math.round(dev.ramAvailMb) + ' MB RAM free' : 'RAM —');
    if ($('#imageEngineState')) {
      const sel = (S.image.models||[]).find(m => m.path === S.image.selected && m.kind==='image');
      $('#imageEngineState').textContent = sel ? sel.name : (call('imageRuntimeReady') ? 'ready' : 'missing');
    }
    if ($('#imageBackend')) $('#imageBackend').value = S.settings.imageBackend || 'auto';
    renderImageBackendStatus();
    const focusEl = $('#imageFocus');
    if (focusEl) focusEl.checked = !!S.settings.focus;
    const models = (S.image.models || []).filter(m => m.kind === 'image');
    if ($('#imageModelCount')) $('#imageModelCount').textContent = models.length + (models.length === 1 ? ' model' : ' models');
    renderRecommendedImage();
    const toggle = $('#imageModelToggle'); if (toggle) toggle.textContent = S.image.listOpen ? '▲' : '▼';
    const list = $('#imageModelList');
    if (list) {
      if (!models.length) {
        list.innerHTML = `<div class="empty-models"><svg class="ghost-big"><use href="#i-image"/></svg><h3>${call('modelScanRunning') ? 'Scanning models…' : 'No image models'}</h3><p>${call('modelScanRunning') ? 'Reading your model folders in the background.' : 'No image models - tap + to add one'}</p><button class="primary-btn" id="imageBrowseCatalog" style="margin-top:10px">Browse Catalog</button></div>`;
        const bc = $('#imageBrowseCatalog'); if (bc) bc.onclick = () => openHfSheet(true);
      } else {
        const active = models.find(m => m.path === S.image.selected) || null;
        const show = S.image.listOpen ? models : (active ? [active] : [models[0]]);
        list.innerHTML = show.map(m => {
          const isActive = S.image.selected === m.path;
          const expanded = S.image.expandedPath === m.path;
          const res = imageModelRes(m.name);
          return `<div class="model-row image-model-row ${isActive ? 'active-model' : ''} ${expanded ? 'expanded' : ''}" data-imodel="${esc(m.path)}">
            <div class="row-top">
              <div class="m-ico"><svg class="ico"><use href="#i-image"/></svg></div>
              <div class="name-wrap">
                <strong title="${esc(m.name)}">${esc(m.name)}</strong>
              </div>
            </div>
            <div class="row-meta">
              <span class="badge litert">diffusion</span>
              <span class="meta-txt">${esc(m.sizeText || fmtBytes(m.size))} • ${esc(res)}</span>
            </div>
            <div class="row-desc">${esc(m.note || 'Diffusion model — ready for image generation.')}<div style="margin-top:8px"><button class="ghost-btn" data-iselect="${esc(m.path)}">Select</button></div></div>
            <div class="row-actions">
              ${isActive
                ? '<span class="loaded-badge">✓ Loaded</span><button class="btn-unload" data-iunload="1">Unload</button><button class="btn-del" data-idelmodel="1" title="Delete"><svg class="ico"><use href="#i-trash"/></svg></button>'
                : '<button class="btn-load" data-iload="1">Load</button><button class="btn-del" data-idelmodel="1" title="Delete"><svg class="ico"><use href="#i-trash"/></svg></button>'}
            </div>
          </div>`;
        }).join('');

        list.querySelectorAll('[data-imodel]').forEach(el => {
          el.onclick = (e) => {
            const btn = e.target.closest('button');
            const path = el.dataset.imodel;
            const m = (S.image.models || []).find(x => x.path === path);
            if (!m) return;
            if (btn && btn.dataset.iload) {
              S.image.selected = m.path;
              saveSettings({imageModelPath: m.path});
              renderImageStudio();
              renderModelPill();
              toast('Switched to ' + m.name);
              return;
            }
            if (btn && btn.dataset.iunload) {
              S.image.selected = '';
              saveSettings({imageModelPath: ''});
              renderImageStudio();
              toast('Image model unloaded');
              return;
            }
            if (btn && btn.dataset.idelmodel) {
              e.stopPropagation();
              if (!confirm('Delete ' + m.name + '?')) return;
              call('deleteModel', m.path);
              // deleteModel emits modelsChanged + toast; update local cache immediately
              S.image.models = (S.image.models||[]).filter(x => x.path !== m.path);
              if (S.image.selected === m.path) { S.image.selected=''; saveSettings({imageModelPath:''}); }
              renderImageStudio();
              return;
            }
            if (btn && btn.dataset.iselect) {
              S.image.selected = m.path;
              saveSettings({imageModelPath: m.path});
              S.image.expandedPath = '';
              renderImageStudio();
              toast('Image model: ' + m.name);
              return;
            }
            // Row tap (not button): expand/collapse details
            S.image.expandedPath = (S.image.expandedPath === path) ? '' : path;
            renderImageStudio();
          };
        });
      }
    }
    const g = $('#imageGallery');
    if (g) {
      const items = (S.image.gallery || []).slice(0, 60); // cap for smoothness
      $('#imageGalleryCount').textContent = (S.image.gallery || []).length + ' images';
      g.innerHTML = items.length ? items.map((it, i) => {
        const src = 'file://' + String(it.path||'').replace(/'/g, '%27');
        return `
        <div class="image-tile" data-igallery="${i}">
          <div class="image-thumb"><img loading="lazy" decoding="async" src="${src}" alt=""></div>
          <div class="image-tile-meta"><strong>${esc(it.name)}</strong><span>${esc(it.sizeText || '')}</span></div>
          <button class="icon-btn image-del" data-idel="${esc(it.path)}" title="Delete"><svg class="ico"><use href="#i-trash"/></svg></button>
        </div>`;
      }).join('') : `<div class="empty-models"><svg class="ghost-big"><use href="#i-image"/></svg><h3>No images yet</h3><p>Generated images are saved to /VenomStudio/Images.</p></div>`;
      g.querySelectorAll('[data-igallery]').forEach(el => el.onclick = () => {
        const it = (S.image.gallery || [])[+el.dataset.igallery]; if (!it) return;
        // Use file:// for preview (no big base64 bridge copy)
        const src = 'file://' + String(it.path||'').replace(/'/g, '%27');
        previewImageData(src, it.name);
      });
      g.querySelectorAll('[data-idel]').forEach(b => b.onclick = (e) => {
        e.stopPropagation();
        if (call('deleteImage', b.dataset.idel)) { S.image.gallery = jcall('imageGallery') || []; renderImageStudio(); toast('Image deleted'); }
        else toast('Could not delete image');
      });
    }
  }

  function previewImageData(dataUrl, name) {
    showModal(`<h3>${esc(name || 'Image')}</h3>
      <img src="${dataUrl}" alt="" style="width:100%;border-radius:12px;margin:8px 0">
      <p class="tiny muted">Saved in /storage/emulated/0/VenomStudio/Images</p>`);
  }

  function generateImage() {
    if (S.image.generating) { call('cancelImage'); return; }
    S.image._gpuFallbackTried = S.image._gpuFallbackTried && S.settings.imageBackend === 'cpu' ? S.image._gpuFallbackTried : false;
    if (!S.image.selected) { toast('Select an image model first'); return; }
    const prompt = ($('#imagePrompt').value || '').trim();
    if (!prompt) { toast('Describe the image first'); $('#imagePrompt').focus(); return; }
    if (!call('imageRuntimeReady')) { toast('Image engine missing — reinstall VenomStudio'); return; }

    // Preflight memory/storage checks (Java also enforces)
    const mem = refreshImageMemory();
    if (mem && mem.storageLow) { toast('Not enough storage (need 500 MB free)'); return; }
    let w = Number($('#imageWidth').value || 512);
    let h = Number($('#imageHeight').value || 512);
    if (mem && mem.ramLow) {
      if (w > 512 || h > 512) { w = 512; h = 512; $('#imageWidth').value=512; $('#imageHeight').value=512; toast('Low RAM — capped to 512x512'); }
    }
    // Thermal guard (JS side): if throttling for 30s, reduce 25% or pause at 512
    const therm = refreshImageThermal();
    if (therm && therm.throttledFor30s) {
      if (w <= 512 && h <= 512) { toast('Paused due to thermal throttling. Let device cool down.'); return; }
      w = Math.max(512, Math.floor((w*0.75)/64)*64);
      h = Math.max(512, Math.floor((h*0.75)/64)*64);
      $('#imageWidth').value=w; $('#imageHeight').value=h;
      toast('Thermal throttling — reduced to ' + w + 'x' + h);
    }

    const req = {
      model: S.image.selected,
      prompt,
      negative: ($('#imageNegative').value || '').trim(),
      width: w,
      height: h,
      steps: Number($('#imageSteps').value || 20),
      seed: Number($('#imageSeed').value || -1),
      threads: Number($('#imageThreads')?.value || S.settings.imageThreads || 10),
      backend: S.settings.imageBackend || 'auto',
      sampling: S.image.sampler || ''
    };
    S.image._lastReq = { ...req };
    S.image.generating = true;
    S.image.log = '';
    S.image.prog = { percent:0, step:0, totalSteps:req.steps, elapsedMs:0, width:req.width, height:req.height, phase:'loading' };
    S.image.lastProgMs = 0;
    $('#imageGenerate').classList.add('hidden');
    $('#imageCancel').classList.remove('hidden');
    const retryBtn = $('#imageRetry'); if (retryBtn) retryBtn.style.display='none';
    $('#imageProgressWrap').classList.remove('hidden');
    const bar = $('#imageProgressBar'); if (bar) { bar.classList.remove('error'); bar.style.width='0%'; }
    renderImageProgress({ percent:0, step:0, totalSteps:req.steps, elapsedMs:0, width:req.width, height:req.height, phase:'loading', message:'Loading model...' });
    call('generateImage', JSON.stringify(req));
  }

  // ---------- focus mode (max local resources) ----------
  // Android does not allow killing other apps without root/system.
  // Focus Mode = prioritize VenomStudio + pause own background work + optional DND.
  function applyFocus() {
    const s = S.settings;
    const foc = !!s.focus;
    const cores = (S.device && S.device.cores) ? Number(S.device.cores) : (navigator.hardwareConcurrency || 8);
    const maxThreads = Math.max(2, Math.min(16, Number.isFinite(cores) && cores > 0 ? cores : 8));
    if (foc) {
      const prev = s._preFocus || {ctx:s.ctx, threads:s.threads, imageBackend:s.imageBackend};
      s._preFocus = prev;
      s.ctx = 32768;
      s.threads = maxThreads;
      // Keep user's backend choice (Both is valid with Focus); don't force GPU-only.
      s.imageBackend = s.imageBackend || prev.imageBackend || 'both';
      saveSettings({focus:true, ctx:s.ctx, threads:s.threads, imageBackend:s.imageBackend});
      // Ask for DND once if not granted
      const dndGranted = !!call('focusDndGranted');
      if (!dndGranted && !localStorage.getItem('vs_dnd_asked')) {
        localStorage.setItem('vs_dnd_asked', '1');
        if (confirm('Allow Do Not Disturb for Focus Mode? (optional)')) call('openDndSettings');
      }
      call('setFocusMode', true);
      toast('Focus Mode: Downloads paused, background tasks stopped');
    } else {
      call('setFocusMode', false);
      if (s._preFocus) {
        saveSettings({ctx:s._preFocus.ctx, threads:s._preFocus.threads, imageBackend:s._preFocus.imageBackend});
        delete s._preFocus;
      }
      saveSettings({focus:false});
      toast('Focus mode off');
    }
    renderFocusBanner();
  }
  function toggleFocus() {
    S.settings.focus = !(S.settings.focus || false);
    applyFocus();
  }
  function renderFocusBanner() {
    const on = !!S.settings.focus;
    const b = $('#focusBanner');
    if (b) b.classList.toggle('hidden', !on);
    const b2 = $('#focusBannerChat');
    if (b2) b2.classList.toggle('hidden', !on);
  }

  function loadImageTier() {
    try {
      const raw = jcall('resolveImageTier') || {pref:'auto',resolved:'fast',width:256,height:256,steps:8,sampler:'euler_a'};
      S.image.tierPref = raw.pref || S.settings.imageTier || 'auto';
      S.image.tierResolved = raw.resolved || 'fast';
      const sel = $('#imageTier'); if (sel) sel.value = S.image.tierPref;
      applyImageTier(raw, false);
    } catch(e) {}
  }
  function setImageTier(tier) {
    call('setImageTier', tier);
    S.settings.imageTier = tier;
    S.image.tierPref = tier;
    try {
      const raw = jcall('resolveImageTier') || {pref:tier,resolved:tier,width:256,height:256,steps:8};
      S.image.tierResolved = raw.resolved || tier;
      applyImageTier(raw, true);
    } catch(e) {}
  }
  function applyImageTier(raw, force) {
    const badge = $('#imageTierBadge');
    if (badge) badge.textContent = (raw.pref === 'auto' ? ('Auto · ' + (raw.resolved||'low').toUpperCase()) : (raw.resolved||raw.tier||'low').toUpperCase());
    // Only override controls when user explicitly changes tier or on first load (force) / or when values are default-ish.
    if (force) {
      if ($('#imageWidth')) $('#imageWidth').value = raw.width || 512;
      if ($('#imageHeight')) $('#imageHeight').value = raw.height || 512;
      if ($('#imageSteps')) $('#imageSteps').value = raw.steps || 20;
      S.image.sampler = raw.sampler || '';
    } else {
      // first load: apply if user hasn't customized (keep it simple: apply)
      if ($('#imageWidth')) $('#imageWidth').value = raw.width || 512;
      if ($('#imageHeight')) $('#imageHeight').value = raw.height || 512;
      if ($('#imageSteps')) $('#imageSteps').value = raw.steps || 20;
      S.image.sampler = raw.sampler || '';
    }
  }

  // Real GPU name reported by the platform (GL/Vulkan driver), not guessed from SoC props.
  function systemGpuName() {
    if (S._sysGpu !== undefined) return S._sysGpu;
    let raw = '';
    try {
      const c = document.createElement('canvas');
      const gl = c.getContext('webgl2') || c.getContext('webgl') || c.getContext('experimental-webgl');
      if (gl) {
        const ext = gl.getExtension('WEBGL_debug_renderer_info');
        raw = String((ext ? gl.getParameter(ext.UNMASKED_RENDERER_WEBGL) : gl.getParameter(gl.RENDERER)) || '');
        try { const lose = gl.getExtension('WEBGL_lose_context'); if (lose) lose.loseContext(); } catch(e) {}
      }
    } catch(e) {}
    let pretty = raw;
    // "ANGLE (Qualcomm, Adreno (TM) 650, OpenGL ES 3.2 ...)" -> "Adreno (TM) 650 (Qualcomm)"
    const m = raw.match(/ANGLE\s*\(([^,]+),\s*([^,]+),/i);
    if (m) pretty = m[2].trim() + ' (' + m[1].trim() + ')';
    if (/swiftshader|software/i.test(pretty)) pretty = '';
    S._sysGpu = pretty;
    return pretty;
  }

  function refreshImageDeviceInfo() {
    try {
      const d = jcall('imageDeviceInfo') || {};
      S.image.device = d;
      const el = $('#imageDeviceStatus');
      const pref = (S.settings.imageBackend || d.backendPref || 'auto').toLowerCase();
      const mode = pref === 'both' ? 'Both (GPU+CPU)' : (pref === 'vulkan' ? 'Vulkan' : (pref === 'opencl' ? 'OpenCL' : (pref === 'gpu' ? 'GPU' : (pref === 'cpu' ? 'CPU' : 'Auto'))));
      const devs = Array.isArray(d.devices) ? d.devices : [];
      const gpus = devs.filter(x => x && x.gpu !== false && x.api !== 'cpu');
      const vkName = d.vulkanAvailable ? (d.vulkanDevice || 'Vulkan GPU') : '';
      const clName = d.openclAvailable ? (d.openclDevice || 'OpenCL GPU') : '';
      const sysGpu = systemGpuName() || d.systemGpu || '';
      const soc = [d.socVendor, d.socModel].filter(Boolean).join(' ');
      const libs = [];
      if (d.hasVulkanLib) libs.push('Vulkan');
      if (d.hasOpenClLib) libs.push('OpenCL');
      const gpuParts = [];
      for (const g of gpus) {
        const api = String(g.api || '').toUpperCase();
        gpuParts.push((g.name || g.id || 'GPU') + (api ? ' [' + api + ']' : ''));
      }
      const probing = !!d.probing;
      if (el) {
        if (probing && !gpuParts.length) {
          el.textContent = 'GPU: detecting… · Mode: ' + mode;
        } else if (gpuParts.length) {
          el.textContent = 'GPU: ' + gpuParts.join(' · ') + (soc ? ' · SoC: ' + soc : '') + (probing ? ' · refreshing…' : '') + ' · Mode: ' + mode;
        } else if (sysGpu) {
          el.textContent = 'GPU: ' + sysGpu + (soc ? ' · SoC: ' + soc : '') + ' · engine listed no GPU device · Mode: ' + mode;
        } else if (libs.length) {
          el.textContent = 'GPU: libraries only (' + libs.join('+') + ') · Mode: ' + mode;
        } else {
          el.textContent = 'GPU: not detected (CPU only) · Mode: ' + mode;
        }
      }
      const bs = $('#imageBackendStatus');
      if (bs) {
        const accel = [];
        accel.push('Vulkan ' + (vkName ? ('✓ ' + vkName) : (d.hasVulkanLib ? 'lib only' : '✗')));
        accel.push('OpenCL ' + (clName ? ('✓ ' + clName) : (d.hasOpenClLib ? 'lib only' : '✗')));
        const engines = gpus.map(g => g.engine).filter(Boolean).filter((v, i, a) => a.indexOf(v) === i);
        const base = accel.join(' · ') + (engines.length ? (' · engine: ' + engines.join(',')) : '');
        const maliBlocked = !!d.maliVulkanBlocked;
        let msg = '';
        if (pref === 'both') {
          if (maliBlocked && !clName) {
            msg = 'Both: CPU fallback — Mali Vulkan diffusion is disabled because it produces corrupted images. ' + base;
          } else {
            const t = maliBlocked ? clName : (vkName || clName);
            msg = t ? ('Both: diffusion on ' + t + (maliBlocked ? ' (Mali Vulkan workaround)' : '') + ', text encoder/VAE on CPU · ' + base)
                    : ('Both requested; no GPU device listed by sd-cli — safe CPU fallback. ' + base);
          }
        } else if (pref === 'vulkan') {
          msg = maliBlocked ? ('Vulkan diffusion is disabled on Mali (corrupted output) — using CPU. ' + base)
              : (vkName ? ('Vulkan GPU selected: ' + vkName + ' · ' + base)
                         : ('Vulkan requested but sd-cli listed no Vulkan device — CPU fallback. ' + base));
        } else if (pref === 'opencl') {
          msg = clName ? ('OpenCL GPU selected: ' + clName + ' · ' + base)
                       : ('OpenCL requested but sd-cli listed no OpenCL device — CPU fallback. ' + base);
        } else if (pref === 'cpu') {
          msg = 'CPU only — slower and most compatible. ' + base;
        } else {
          if (maliBlocked) {
            msg = clName ? ('Auto: OpenCL diffusion on ' + clName + ' (Mali Vulkan workaround) · ' + base)
                         : ('Auto: CPU only — Mali Vulkan diffusion is disabled because it produces corrupted images. ' + base);
          } else {
            msg = gpuParts.length ? ('Auto: engine picks the best GPU (' + (vkName || clName || gpuParts[0]) + '). ' + base)
                                  : ('Auto: no GPU device listed — CPU generation. ' + base);
          }
        }
        bs.textContent = msg;
      }
      if (probing) {
        S.image._probePending = true;
        clearTimeout(S.image._probeRetry);
        S.image._probeRetry = setTimeout(() => { try { refreshImageDeviceInfo(); } catch(e) {} }, 900);
      } else {
        S.image._probePending = false;
      }
    } catch(e) {}
  }

  function refreshImageMemory() {
    try {
      const m = jcall('imageMemoryStatus') || {};
      if ($('#imageRamFree')) $('#imageRamFree').textContent = (m.ramFreeText || '—') + ' free';
      if ($('#imageRamTotal')) $('#imageRamTotal').textContent = (m.ramTotalText || '—') + ' total';
      if ($('#imageStorageFree')) $('#imageStorageFree').textContent = (m.storageFreeText || '—') + ' free';
      if ($('#imageRamChip')) $('#imageRamChip').textContent = (m.ramFreeText || '—') + ' RAM free';
      const isc = $('#imageStorageChip span'); if (isc && m.storageFreeText) isc.textContent = m.storageFreeText + ' free';
      return m;
    } catch(e) { return {}; }
  }

  function refreshImageThermal() {
    try {
      const t = jcall('imageThermalStatus') || {};
      const badge = $('#imageThermalBadge');
      const throttled = !!(t.throttledFor30s || t.throttling);
      if (badge) badge.classList.toggle('hidden', !throttled);
      if (badge && t.throttledFor30s) badge.textContent = 'THROTTLED';
      else if (badge && t.throttling) badge.textContent = 'WARM';
      // If throttling for 30s and not generating, auto-reduce size by 25% (floor 512)
      if (t.throttledFor30s && !S.image.generating) {
        const wEl=$('#imageWidth'), hEl=$('#imageHeight');
        if (wEl && hEl) {
          let w=Number(wEl.value||512), h=Number(hEl.value||512);
          if (w > 512 || h > 512) {
            w = Math.max(512, Math.floor((w*0.75)/64)*64);
            h = Math.max(512, Math.floor((h*0.75)/64)*64);
            wEl.value=w; hEl.value=h;
            toast('Thermal throttling: reduced to ' + w + 'x' + h);
          }
        }
      }
      return t;
    } catch(e) { return {}; }
  }

  function pushImageHistory(item) {
    try {
      const arr = S.image.history || [];
      arr.unshift(item);
      S.image.history = arr.slice(0,10);
      localStorage.setItem('vs_img_history', JSON.stringify(S.image.history));
      renderImageHistory();
    } catch(e) {}
  }
  function loadImageHistory() {
    try { S.image.history = JSON.parse(localStorage.getItem('vs_img_history')||'[]') || []; } catch(e) { S.image.history=[]; }
    renderImageHistory();
  }
  function renderImageHistory() {
    const el = $('#imageHistory'); if (!el) return;
    const items = S.image.history || [];
    const count = $('#imageHistoryCount'); if (count) count.textContent = String(items.length);
    if (!items.length) { el.innerHTML = '<div class="image-history-empty">No recent results yet.</div>'; return; }
    el.innerHTML = items.map((it, idx) => {
      const src = it.thumb || ('file://' + String(it.path||'').replace(/'/g,'%27'));
      return `<div class="hist-item" data-hist="${idx}" title="${esc(it.prompt||it.name||'')}"><img loading="lazy" decoding="async" src="${src}" alt=""></div>`;
    }).join('');
    el.querySelectorAll('[data-hist]').forEach(node => node.onclick = () => {
      const it = items[Number(node.dataset.hist)]; if (!it) return;
      if (it.path) {
        const src = 'file://' + String(it.path||'').replace(/'/g,'%27');
        previewImageData(src, it.name || 'Image');
      }
    });
  }
  function retryLastImage() {
    if (!S.image._lastReq) { toast('Nothing to retry'); return; }
    const req = S.image._lastReq;
    if ($('#imagePrompt')) $('#imagePrompt').value = req.prompt || '';
    if ($('#imageNegative')) $('#imageNegative').value = req.negative || '';
    if ($('#imageWidth')) $('#imageWidth').value = req.width || 512;
    if ($('#imageHeight')) $('#imageHeight').value = req.height || 512;
    if ($('#imageSteps')) $('#imageSteps').value = req.steps || 20;
    if ($('#imageThreads')) $('#imageThreads').value = req.threads || S.settings.imageThreads || 10;
    if ($('#imageSeed')) $('#imageSeed').value = req.seed ?? -1;
    generateImage();
  }

  function renderImageBackendStatus() {
    const el = $('#imageBackendStatus');
    if (!el) return;
    const b = (S.settings.imageBackend || 'auto').toLowerCase();
    const d = S.image.device || {};
    const vk = d.vulkanAvailable ? (d.vulkanDevice || 'Vulkan') : '';
    const cl = d.openclAvailable ? (d.openclDevice || 'OpenCL') : '';
    const maliBlocked = !!d.maliVulkanBlocked;
    if (b === 'both') {
      if (maliBlocked && !cl) el.textContent = 'Both: CPU fallback — Mali Vulkan diffusion is disabled (corrupted output)';
      else el.textContent = 'Both: diffusion on GPU (' + ((maliBlocked ? cl : (vk || cl)) || 'auto') + '), text encoder/VAE on CPU';
    } else if (b === 'vulkan') {
      el.textContent = (maliBlocked || !vk) ? 'Vulkan diffusion disabled on Mali — CPU fallback (corrupted output)' : ('Vulkan GPU: ' + vk);
      if (!maliBlocked && !vk) el.textContent = 'Vulkan selected — probe has not listed a Vulkan device yet';
    } else if (b === 'opencl') el.textContent = cl ? ('OpenCL GPU (Adreno): ' + cl) : 'OpenCL selected — probe has not listed an OpenCL device yet';
    else if (b === 'gpu') el.textContent = 'GPU: automatic (Vulkan preferred, then OpenCL)';
    else if (b === 'cpu') el.textContent = 'CPU only — slower, most compatible';
    else if (maliBlocked) el.textContent = cl ? ('Auto: OpenCL GPU (' + cl + ') — Mali Vulkan workaround') : 'Auto: CPU — Mali Vulkan diffusion is disabled because it produces corrupted images';
    else el.textContent = 'Auto: engine picks the best available GPU, else CPU';
  }

  function renderImageProgress(p, msg) {
    // Back-compat: (pct, msg)
    let o = (p && typeof p === 'object') ? p : { percent: p, message: msg };
    const bar = $('#imageProgressBar');
    const stepEl = $('#imageProgressStep');
    const etaEl = $('#imageProgressEta');
    const metaEl = $('#imageProgressMeta');
    const statusEl = $('#imageProgressStatus');
    const pct = (o.percent != null) ? Math.max(0, Math.min(100, Number(o.percent)||0)) : null;
    if (bar && pct != null) { bar.style.width = pct + '%'; bar.classList.toggle('error', !!o.error); }
    const total = Number(o.totalSteps || o.total || 0) || 0;
    const step = Number(o.step || 0) || 0;
    if (stepEl) {
      if (total > 0) stepEl.textContent = (o.done ? 'Done' : (o.stopped ? 'Stopped' : 'Generating...')) + ' Step ' + Math.min(step, total) + ' / ' + total;
      else stepEl.textContent = o.done ? 'Done' : (o.stopped ? 'Stopped' : 'Generating…');
    }
    if (etaEl) {
      if (o.error) etaEl.textContent = 'Error';
      else if (o.done) etaEl.textContent = '100%';
      else if (pct != null) {
        let eta = '';
        const elapsed = Number(o.elapsedMs||0);
        if (step > 0 && total > step && elapsed > 0) {
          const leftMs = (elapsed / step) * (total - step);
          eta = ' · ~' + Math.max(1, Math.round(leftMs/1000)) + 's left';
        }
        etaEl.textContent = Math.round(pct) + '%' + eta;
      }
    }
    if (metaEl) {
      const w = o.width || Number($('#imageWidth')?.value||512);
      const h = o.height || Number($('#imageHeight')?.value||512);
      const backend = S.settings.imageBackend || 'auto';
      const backendLabel = backend === 'both' ? 'GPU+CPU' : (backend === 'vulkan' ? 'Vulkan' : (backend === 'opencl' ? 'OpenCL' : (backend === 'gpu' ? 'GPU' : (backend === 'cpu' ? 'CPU' : 'Auto'))));
      metaEl.textContent = w + 'x' + h + ' • SD 1.5 • ' + backendLabel;
    }
    if (statusEl) {
      let st = o.status || o.message || '';
      if (o.error) st = 'Failed: ' + o.error;
      else if (o.done) st = o.doneMessage || 'Done';
      else if (o.stopped) st = 'Stopped';
      else if (!st) {
        const phase = (o.phase||'').toLowerCase();
        if (phase === 'loading') st = 'Loading model...';
        else if (phase === 'decoding') st = 'Decoding VAE...';
        else if (phase === 'denoising' || step > 0) st = 'Denoising...';
        else st = 'Starting…';
      }
      statusEl.textContent = st;
    }
  }

  function imageGenerationDone(opts) {
    const o = opts || {};
    S.image.generating = false;
    S.image.lastProgMs = 0;
    $('#imageGenerate')?.classList.remove('hidden');
    $('#imageCancel')?.classList.add('hidden');
    const wrap = $('#imageProgressWrap');
    if (wrap) {
      if (o.keep) {
        wrap.classList.remove('hidden');
        if (o.error) {
          renderImageProgress({ ...(S.image.prog||{}), percent: (S.image.prog&&S.image.prog.percent)||0, error: o.error, totalSteps: (S.image.prog&&S.image.prog.totalSteps)||Number($('#imageSteps')?.value||20), step:(S.image.prog&&S.image.prog.step)||0 });
          const bar = $('#imageProgressBar'); if (bar) bar.classList.add('error');
        } else if (o.stopped) {
          renderImageProgress({ ...(S.image.prog||{}), stopped:true, totalSteps:(S.image.prog&&S.image.prog.totalSteps)||Number($('#imageSteps')?.value||20), step:(S.image.prog&&S.image.prog.step)||0, percent:(S.image.prog&&S.image.prog.percent)||0 });
        } else if (o.done) {
          renderImageProgress({ ...(S.image.prog||{}), done:true, percent:100, totalSteps:(S.image.prog&&S.image.prog.totalSteps)||Number($('#imageSteps')?.value||20), step:(S.image.prog&&S.image.prog.totalSteps)||Number($('#imageSteps')?.value||20), doneMessage: o.doneMessage || 'Done' });
          setTimeout(() => { if (!S.image.generating) wrap.classList.add('hidden'); }, 3000);
        }
      } else {
        wrap.classList.add('hidden');
      }
    }
    S.image.gallery = jcall('imageGallery') || [];
    renderImageStudio();
  }

  // ---------- models screen ----------
  function ramNeeded(m) {
    const mm = /(\d+)\s*GB/.exec((m && m.ram) || '');
    return mm ? parseInt(mm[1], 10) : 999;
  }
  // Pick the smallest model that still fits (most likely to run on this phone).
  function recommendedModel() {
    const gguf = CATALOG.filter(m => m.format === 'GGUF' && !m.vision);
    const notInstalled = gguf.filter(m => !S.models.some(x => x.name === m.file || (x.name||'').toLowerCase() === m.file.toLowerCase()));
    if (!notInstalled.length) return gguf[0] || null;
    notInstalled.sort((a,b) => ramNeeded(a) - ramNeeded(b));
    return notInstalled[0];
  }
  function renderRecommended() {
    const box = $('#recommendedModel');
    if (!box) return;
    const m = recommendedModel();
    if (!m) { box.innerHTML = ''; return; }
    m.recommended = true;
    box.innerHTML = catalogCard(m, true);
    box.querySelectorAll('[data-dl]').forEach(btn => btn.onclick = () => startCatalogDownload(CATALOG.find(x=>x.id===btn.dataset.dl)));
    box.querySelectorAll('[data-open]').forEach(btn => btn.onclick = () => openModelInfo(CATALOG.find(x=>x.id===btn.dataset.open)));
  }
  function renderCatalog() {
    const gguf = CATALOG.filter(m => m.format === 'GGUF');
    const litert = CATALOG.filter(m => m.format === 'LiteRT');
    renderRecommended();
    $('#catalogGguf').innerHTML = gguf.map(m => catalogCard(m, false)).join('');
    $$('#catalogGguf [data-dl]').forEach(btn => btn.onclick = () => startCatalogDownload(CATALOG.find(x=>x.id===btn.dataset.dl)));
    $$('#catalogGguf [data-open]').forEach(btn => btn.onclick = () => openModelInfo(CATALOG.find(x=>x.id===btn.dataset.open)));
    $('#catalogLitert').innerHTML = litert.map(m => catalogCard(m, false)).join('');
    $$('#catalogLitert [data-dl]').forEach(btn => btn.onclick = () => startCatalogDownload(CATALOG.find(x=>x.id===btn.dataset.dl)));
    $$('#catalogLitert [data-open]').forEach(btn => btn.onclick = () => openModelInfo(CATALOG.find(x=>x.id===btn.dataset.open)));
  }
  function catalogCard(m, compact) {
    const installed = S.models.some(x => x.name === m.file || (x.name||'').toLowerCase() === m.file.toLowerCase());
    return `<div class="catalog-card">
      <div class="catalog-top"><div><h4>${esc(m.name)}</h4>${m.recommended?'<span class="badge recommended">Recommended</span>':''}${m.vision?'<span class="badge vision">Vision</span>':''}</div><span class="badge ${m.format==='GGUF'?'gguf':'litert'}">${m.format}</span></div>
      ${compact?'':`<p>${esc(m.desc)}</p>`}
      <div class="catalog-meta"><span>${esc(m.size)}</span><span>${esc(m.ram)}</span><span>ctx ${esc(m.ctx)}</span>${installed?'<span class="badge installed">Downloaded</span>':''}</div>
      <div class="catalog-actions">
        ${installed ? `<button class="ghost-btn" data-open="${esc(m.id)}">Details</button>` : `<button class="primary-btn" data-dl="${esc(m.id)}"><svg class="ico"><use href="#i-download"/></svg> Download</button>`}
        ${!compact?`<button class="ghost-btn" data-open="${esc(m.id)}">Info</button>`:''}
      </div>
    </div>`;
  }
  function openModelInfo(m) {
    if (!m) return;
    showModal(`<h3>${esc(m.name)}</h3>
      <p>${esc(m.desc)}</p>
      <div class="catalog-meta" style="margin:0 0 14px"><span class="badge ${m.format==='GGUF'?'gguf':'litert'}">${m.format}</span><span>${esc(m.size)}</span><span>${esc(m.ram)}</span><span>ctx ${esc(m.ctx)}</span></div>
      <p class="small-note">Download source: Hugging Face (direct file). ${m.format==='LiteRT'?'<br><b>Note:</b> LiteRT models run with the bundled LiteRT-LM runtime.':''}${m.vision?'<br><b>Vision:</b> the matching mmproj projector downloads automatically next to the model and loads with it.':''}</p>
      <div class="row"><button class="ghost-btn" id="modalCancel">Close</button><button class="primary-btn" id="modalOk">Download</button></div>`);
    $('#modalCancel').onclick = closeModal;
    $('#modalOk').onclick = () => { closeModal(); startCatalogDownload(m); };
  }
  function startCatalogDownload(m) {
    if (!m) return;
    call('startDownload', m.url, m.file, '');
    if (m.mmprojUrl && m.mmprojFile) call('startDownload', m.mmprojUrl, m.mmprojFile, '');
  }

  function renderModels() {
    const list = S.models || [];
    const gguf = list.filter(m => (m.format || '').toUpperCase() === 'GGUF');
    const litert = list.filter(m => (m.format || '').toUpperCase() === 'LITERT');
    const modelCard = (m) => {
      const loaded = S.server.running && S.server.path === m.path;
      const fmt = (m.format || '').toUpperCase();
      const runtime = fmt === 'GGUF' ? 'llama.cpp (GGUF)' : 'LiteRT-LM';
      const badge = fmt === 'GGUF' ? 'gguf' : 'litert';
      const label = fmt === 'GGUF' ? 'GGUF' : 'LiteRT';
      return `<div class="model-card">
        <div class="model-icon"><svg class="ico"><use href="#i-cpu"/></svg></div>
        <div class="model-main">
          <h4 title="${esc(m.name)}">${esc(m.name)}</h4>
          <div class="sub">
            <span class="badge ${badge}">${esc(label)}</span>
            ${m.vision ? '<span class="badge vision">Vision</span>' : ''}
            <span>${esc(m.sizeText || fmtBytes(m.size))}</span>
            <span>${esc(shortPath(m.dir || parentDir(m.path)))}</span>
          </div>
        </div>
        <div class="model-actions">
          <button class="load-btn ${loaded?'loaded':''}" data-load="${esc(m.path)}">${loaded?'Loaded':'Load'}</button>
          ${loaded?`<button class="ghost-btn" data-unload="1">Unload</button>`:''}
          <button class="del-btn" data-del="${esc(m.path)}" title="Delete"><svg class="ico"><use href="#i-trash"/></svg></button>
        </div>
      </div>`;
    };
    const modelSection = (title, models, emptyText) => `
      <div class="section-row"><h3>${esc(title)}</h3><span>${esc(models.length + (models.length===1?' model':' models'))}</span></div>
      <div class="models-list">${models.length ? models.map(modelCard).join('') : `<div class="empty-models"><svg class="ghost-big"><use href="#i-ghost"/></svg><h3>No models</h3><p>${esc(emptyText)}</p></div>`}</div>`;
    $('#ggufCount').textContent = gguf.length + (gguf.length===1?' model':' models');
    $('#litertCount').textContent = litert.length + (litert.length===1?' model':' models');
    if (!list.length) {
      $('#ggufModelsList').innerHTML = modelSection('My GGUF Models', gguf, 'No GGUF models yet — tap + to download or import a GGUF model.');
      $('#litertModelsList').innerHTML = modelSection('My LiteRT-LM Models', litert, 'No LiteRT-LM models yet — tap + to download or import a .litertlm / .tflite model.');
      return;
    }
    $('#ggufModelsList').innerHTML = gguf.length ? gguf.map(modelCard).join('') : `<div class="empty-models"><svg class="ghost-big"><use href="#i-ghost"/></svg><h3>No GGUF models yet</h3><p>Tap + to download or import a GGUF model.</p></div>`;
    $('#litertModelsList').innerHTML = litert.length ? litert.map(modelCard).join('') : `<div class="empty-models"><svg class="ghost-big"><use href="#i-ghost"/></svg><h3>No LiteRT-LM models yet</h3><p>Tap + to download or import a .litertlm / .tflite model.</p></div>`;
    $$('#ggufModelsList [data-load]').forEach(b => b.onclick = () => loadModelPath(b.dataset.load));
    $$('#ggufModelsList [data-unload]').forEach(b => b.onclick = () => call('unloadModel'));
    $$('#ggufModelsList [data-del]').forEach(b => b.onclick = () => {
      const p = b.dataset.del; const m = S.models.find(x=>x.path===p);
      confirmModal('Delete model?', `Delete ${m?m.name:basename(p)} from your phone? This cannot be undone.`, () => call('deleteModel', p));
    });
    $$('#litertModelsList [data-load]').forEach(b => b.onclick = () => loadModelPath(b.dataset.load));
    $$('#litertModelsList [data-unload]').forEach(b => b.onclick = () => call('unloadModel'));
    $$('#litertModelsList [data-del]').forEach(b => b.onclick = () => {
      const p = b.dataset.del; const m = S.models.find(x=>x.path===p);
      confirmModal('Delete model?', `Delete ${m?m.name:basename(p)} from your phone? This cannot be undone.`, () => call('deleteModel', p));
    });
  }

  function shortPath(p) {
    if (!p) return '';
    p = p.replace('/storage/emulated/0','~/storage');
    if (p.length > 42) p = '…' + p.slice(-40);
    return p;
  }

  function loadModelPath(path) {
    const m = S.models.find(x=>x.path===path);
    const fmt = (m?.format || (path.toLowerCase().endsWith('.gguf')?'GGUF':'LiteRT'));
    const preferredCtx = Number(S.settings.ctx) || (fmt==='LiteRT' ? 2048 : 8192);
    const ctxOpts = [2048,4096,8192,16384,32768].map(v =>
      `<option value="${v}"${v===preferredCtx?' selected':''}>${v}</option>`).join('');
    showModal(`<h3>Load ${esc(fmt)} model</h3>
      <p><b>${esc(m?m.name:basename(path))}</b><br><span class="muted">Runtime: ${esc(fmt==='GGUF'?'llama.cpp (GGUF)':'LiteRT-LM')}. The model stays on-device. Loading may take a moment on low-end phones.</span></p>
      <label class="field-label">Context size</label>
      <select id="loadCtx">${ctxOpts}</select>
      <label class="field-label">CPU threads</label>
      <select id="loadThreads"><option value="2">2</option><option value="4" selected>4</option><option value="6">6</option><option value="8">8</option></select>
      <div class="mini-log" id="loadLog">Ready to load.</div>
      <div class="row"><button class="ghost-btn" id="modalCancel">Cancel</button><button class="primary-btn" id="modalOk">Load model</button></div>`);
    $('#modalCancel').onclick = closeModal;
    $('#modalOk').onclick = () => {
      const ctx = parseInt($('#loadCtx').value,10)||4096;
      const threads = parseInt($('#loadThreads').value,10)||4;
      $('#modalOk').disabled = true; $('#modalOk').textContent = 'Loading…';
      $('#loadLog').textContent = 'Starting engine…';
      call('loadModel', path, ctx, threads);
    };
  }

  function toggleAddMenu() {
    const fab = $('#fabAdd');
    if (S.addMenu) { S.addMenu=false; $('.add-menu')?.remove(); fab.innerHTML='<svg class="ico"><use href="#i-plus"/></svg>'; return; }
    S.addMenu = true;
    fab.innerHTML = '<svg class="ico"><use href="#i-x"/></svg>';
    const menu = document.createElement('div');
    menu.className = 'add-menu glass';
    menu.innerHTML = `
      <button class="add-close" id="addClose">×</button>
      <h4>ADD MODEL</h4>
      <button class="add-item" id="addHf">
        <div class="left"><strong>Add from Hugging Face</strong><span>Search and download GGUF / LiteRT</span></div>
        <div class="right-ico"><svg class="ico"><use href="#i-cloud"/></svg></div>
      </button>
      <button class="add-item" id="addLocal">
        <div class="left"><strong>Add Local Model</strong><span>Pick a file already on your phone</span></div>
        <div class="right-ico"><svg class="ico"><use href="#i-folder"/></svg></div>
      </button>
      <button class="add-item" id="addRemote">
        <div class="left"><strong>Add Remote Model</strong><span>Paste a direct download URL</span></div>
        <div class="right-ico"><svg class="ico"><use href="#i-link"/></svg></div>
      </button>`;
    $('#screen-models').appendChild(menu);
    $('#addClose').onclick = toggleAddMenu;
    $('#addHf').onclick = () => { toggleAddMenu(); openHfSheet(); };
    $('#addLocal').onclick = () => { toggleAddMenu(); call('pickModelFile'); };
    $('#addRemote').onclick = () => { toggleAddMenu(); openRemoteSheet(); };
  }

  function openRemoteSheet(imageOnly) {
    showSheet(`<h3>Add remote model</h3><p>Paste a direct download link to a model file (${imageOnly ? 'a diffusion GGUF for image generation' : '.gguf or .litertlm'}).</p>
      <label class="field-label">Model name</label>
      <input id="remoteName" type="text" placeholder="my-model.gguf">
      <label class="field-label">Model URL</label>
      <input id="remoteUrl" type="url" placeholder="https://huggingface.co/.../model.gguf?download=true">
      <div class="row" style="margin-top:16px"><button class="ghost-btn" id="sheetCancel">Cancel</button><button class="primary-btn" id="sheetOk"><svg class="ico"><use href="#i-download"/></svg> Download</button></div>`);
    $('#sheetCancel').onclick = closeSheet;
    $('#remoteUrl').addEventListener('input', () => {
      const u = $('#remoteUrl').value.trim();
      if (!$('#remoteName').value.trim() && u) {
        try { const name = decodeURIComponent(u.split('/').pop().split('?')[0]); $('#remoteName').value = name; } catch {}
      }
    });
    $('#sheetOk').onclick = () => {
      const url = $('#remoteUrl').value.trim();
      let name = $('#remoteName').value.trim();
      if (!url) { toast('Enter a URL'); return; }
      if (!name) { try { name = decodeURIComponent(url.split('/').pop().split('?')[0]); } catch { name='model.gguf'; } }
      call('startDownload', url, name, imageOnly ? 'image' : ''); closeSheet(); toast('Download started');
    };
  }
  function openHfSheet(imageOnly) {
    S.hfImageOnly = !!imageOnly;
    refreshModels(true);
    showSheet(`<h3>Add ${S.hfImageOnly ? 'image model ' : ''}from Hugging Face</h3><p>${S.hfImageOnly ? 'Only image-capable (diffusion) models are shown. Search, then pick a GGUF file to download.' : 'Search for a model, then pick a GGUF or LiteRT file to download.'}</p>
      <div style="display:flex;gap:10px"><input id="hfQuery" type="text" placeholder="${S.hfImageOnly ? 'Search diffusion models, e.g. stable diffusion gguf…' : 'Search Hugging Face models…'}" style="flex:1"><button class="primary-btn" id="hfSearchBtn"><svg class="ico"><use href="#i-search"/></svg></button></div>
      <div class="hf-results" id="hfResults"><div class="tiny" style="padding:12px 4px">${S.hfImageOnly ? 'Try: <b>stable diffusion gguf</b>, <b>sdxl gguf</b>, <b>flux gguf</b>' : 'Try: <b>qwen coder gguf</b>, <b>llama 3.2 gguf</b>, <b>gemma litert</b>'}</div></div>`);
    $('#hfSearchBtn').onclick = doHfSearch;
    $('#hfQuery').addEventListener('keydown', e => { if (e.key==='Enter') doHfSearch(); });
    $('#hfQuery').focus();
  }
  function doHfSearch() {
    const q = $('#hfQuery').value.trim();
    if (!q) return;
    $('#hfResults').innerHTML = `<div class="tiny" style="padding:16px 4px">Searching Hugging Face…</div>`;
    call(S.hfImageOnly ? 'hfSearchImages' : 'hfSearch', q);
  }
  function renderHfResults(payload) {
    const list = (payload && payload.results) || [];
    const box = $('#hfResults'); if (!box) return;
    if (!list.length) { box.innerHTML = `<div class="tiny" style="padding:16px 4px">No models found. Try a different search.</div>`; return; }
    box.innerHTML = list.map(r => `
      <div class="hf-item" data-hf="${esc(r.id)}">
        <strong>${esc(r.id)}</strong>
        <span>⬇ ${Number(r.downloads||0).toLocaleString()} · ❤ ${Number(r.likes||0).toLocaleString()} ${r.gated?'<span class="badge litert">gated</span>':''}</span>
        <div class="tiny" style="margin-top:6px;color:var(--muted2)">${esc((r.tags||'').split(',').slice(0,6).join(', '))}</div>
      </div>`).join('');
    box.querySelectorAll('[data-hf]').forEach(el => el.onclick = () => {
      $('#hfResults').innerHTML = `<div class="tiny" style="padding:16px 4px">Loading files for ${esc(el.dataset.hf)}…</div>`;
      call(S.hfImageOnly ? 'hfFilesImages' : 'hfFiles', el.dataset.hf);
    });
  }
  function renderHfFiles(payload) {
    const box = $('#hfResults'); if (!box) return;
    const files = (payload && payload.files) || [];
    if (!files.length) {
      box.innerHTML = `<div class="tiny" style="padding:16px 4px">No GGUF or LiteRT files found in this repo. ${payload && payload.gated ? 'This model may be gated on Hugging Face.' : ''}</div>
        <button class="ghost-btn" id="hfBack">Back</button>`;
      $('#hfBack').onclick = doHfSearch;
      return;
    }
    box.innerHTML = `<div class="tiny" style="padding:6px 2px 10px">Pick a file to download. Smaller quantizations (Q4) use less RAM.</div>` +
      files.map(f => {
        const exists = (S.models || []).some(x => x.name === f.name) || (S.downloads || []).some(d => d.name === f.name && d.state !== 'error' && d.state !== 'cancelled');
        return `<div class="hf-item hf-file">
        <div class="grow">
          <strong title="${esc(f.name)}">${esc(f.name)}</strong>
          <span><span class="badge ${f.format==='GGUF'?'gguf':'litert'}">${esc(f.format)}</span> ${esc(f.sizeText||fmtBytes(f.size))}</span>
        </div>
        ${exists ? '<button class="ghost-btn" disabled>Downloaded</button>' : `<button class="primary-btn" data-hfdl="${esc(f.url)}" data-hfname="${esc(f.name)}">Download</button>`}
      </div>`;
      }).join('') + `<div style="margin-top:10px"><button class="ghost-btn" id="hfBack">Back</button></div>`;
    box.querySelectorAll('[data-hfdl]').forEach(btn => btn.onclick = () => {
      call('startDownload', btn.dataset.hfdl, btn.dataset.hfname, S.hfImageOnly ? 'image' : '');
      closeSheet(); toast('Download started: ' + btn.dataset.hfname);
    });
    $('#hfBack').onclick = doHfSearch;
  }

  // Filename hints for diffusion/image models — keep in sync with
  // Bridge.isImageFileJava() so the Image Studio download panel never shows
  // text/LLM downloads (and vice versa).
  const IMAGE_FILE_HINTS = ['stable-diffusion','stable_diffusion','sdxl','sd1','sd2','sd3','sd-v1','sd-v2','sd-v3','v1-5-pruned','v2-1','flux','diffusion','qwen-image','qwen_image','pixart','kolors','hidream','z-image','z_image','wan2','dreamshaper','realistic-vision','juggernaut','epicrealism'];
  function isImageFileName(name) {
    const n = (name || '').toLowerCase();
    return IMAGE_FILE_HINTS.some(h => n.includes(h));
  }
  function isImageDownload(d) {
    if (d && typeof d.image === 'boolean') return d.image;
    // Old persisted tasks predate the flag: fall back to the filename.
    return isImageFileName(d.name) || isImageFileName(d.url);
  }
  function renderDownloadCards(list) {
    return list.length ? `<div class="section-row"><h3>Downloads</h3><span>${list.length}</span></div>` + list.map(d => {
      const pct = d.total > 0 ? Math.min(100, (d.done/d.total)*100) : 0;
      const running = d.state === 'downloading';
      const paused = d.state === 'paused';
      const done = d.state === 'done';
      const err = d.state === 'error';
      return `<div class="download-card">
        <div class="dl-top"><div><h4>${esc(d.name)}</h4><span>${esc(d.state)}${err && d.error ? ' · '+esc(d.error):''}</span></div><span>${esc(d.doneText||fmtBytes(d.done))} / ${esc(d.totalText|| (d.total?fmtBytes(d.total):'…'))}</span></div>
        <div class="progress"><div style="width:${pct}%"></div></div>
        <div class="dl-meta"><span>${pct.toFixed(1)}%</span><span>${d.speed ? fmtBytes(d.speed)+'/s' : ''}</span></div>
        <div class="dl-actions">
          ${running?`<button class="ghost-btn" data-dlpause="${esc(d.id)}">Pause</button>`:''}
          ${paused||err?`<button class="ghost-btn" data-dlresume="${esc(d.id)}">Resume</button>`:''}
          ${!done?`<button class="ghost-btn" data-dlcancel="${esc(d.id)}">Cancel</button>`:''}
          ${done?`<button class="ghost-btn" data-dlremove="${esc(d.id)}">Dismiss</button>`:''}
        </div>
      </div>`;
    }).join('') : '';
  }
  function renderDownloads() {
    const list = S.downloads || [];
    // Image Studio shows only image-capable downloads; Models shows text/
    // LiteRT downloads plus image models (so nothing disappears entirely).
    const panels = [
      { box: $('#downloadsPanel'), items: list },
      { box: $('#imageDownloadsPanel'), items: list.filter(isImageDownload) }
    ].filter(p => p.box);
    if (!panels.length) return;
    panels.forEach(({box, items}) => {
      box.innerHTML = renderDownloadCards(items);
      box.querySelectorAll('[data-dlpause]').forEach(b=>b.onclick=()=>call('pauseDownload', b.dataset.dlpause));
      box.querySelectorAll('[data-dlresume]').forEach(b=>b.onclick=()=>call('resumeDownload', b.dataset.dlresume));
      box.querySelectorAll('[data-dlcancel]').forEach(b=>b.onclick=()=>call('cancelDownload', b.dataset.dlcancel));
      box.querySelectorAll('[data-dlremove]').forEach(b=>b.onclick=()=>{ S.downloads=S.downloads.filter(x=>x.id!==b.dataset.dlremove); renderDownloads(); });
    });
  }
  // ---------- chat ----------
  function renderPersonas() {
    const box = $('#personas');
    box.innerHTML = Object.keys(PERSONAS).map(k => `<button class="persona ${S.settings.persona===k?'active':''}" data-persona="${k}">${PERSONAS[k].name}</button>`).join('');
    box.querySelectorAll('[data-persona]').forEach(b => b.onclick = () => { S.settings.persona=b.dataset.persona; saveSettings({persona:S.settings.persona}); renderPersonas(); });
  }

  function loadChats() {
    S.chats = listChatsFromDir(CHAT_DIR);
    if (!S.chats.length) {
      // migrate any legacy localStorage chats into device storage
      try {
        const old = JSON.parse(localStorage.getItem('vs_chats')||'[]') || [];
        if (old.length) {
          for (const c of old) saveChatToFile('chat', c);
          S.chats = listChatsFromDir(CHAT_DIR);
          localStorage.removeItem('vs_chats');
        }
      } catch {}
      if (!S.chats.length) {
        try {
          const old = JSON.parse(localStorage.getItem('vs_chat')||'[]');
          if (old && old.length) {
            const c = {id:uid(), title:titleFrom(old), messages:old, updated:Date.now(), kind:'chat'};
            saveChatToFile('chat', c);
            S.chats = listChatsFromDir(CHAT_DIR);
          }
        } catch {}
      }
    }
    if (!S.activeChatId && !S.chats.length) {
      const c = newChatObj('chat', 'New Chat', []);
      saveChatToFile('chat', c);
      S.chats = listChatsFromDir(CHAT_DIR);
    }
    if (!S.activeChatId && S.chats.length) S.activeChatId = S.chats[0].id;
    renderChatListCount();
  }

  function listChatsFromDir(dir) {
    const r = jcall('listDir', dir) || {};
    const files = (r.entries || []).filter(f => !f.dir && (f.name||'').toLowerCase().endsWith('.json'));
    const chats = [];
    for (const f of files) {
      const content = jcall('readFile', f.path);
      if (content && content.content) {
        try {
          const c = JSON.parse(content.content);
          if (c && c.id) chats.push(c);
        } catch {}
      }
    }
    chats.sort((a,b) => (b.updated||0) - (a.updated||0));
    return chats;
  }

  function titleFrom(messages) {
    const first = (messages||[]).find(m=>m.role==='user');
    if (!first) return 'New Chat';
    return String(first.content||'New Chat').replace(/\s+/g,' ').trim().slice(0,48) || 'New Chat';
  }

  function newChatObj(kind, title, messages) {
    return {id:uid(), title, messages:messages||[], updated:Date.now(), kind};
  }

  function saveChatToFile(kind, chat) {
    const dir = kind === 'mc' ? MC_CHAT_DIR : CHAT_DIR;
    call('createDir', dir);
    call('writeFile', dir + '/' + chat.id + '.json', JSON.stringify(chat));
  }

  function persistChats() {
    if (!S.activeChatId) return;
    const c = S.chats.find(x=>x.id===S.activeChatId);
    if (!c) return;
    c.messages = (S.messages||[]).slice(-80);
    c.title = titleFrom(c.messages);
    c.updated = Date.now();
    saveChatToFile('chat', c);
    S.chats = listChatsFromDir(CHAT_DIR);
    renderChatListCount();
  }

  function loadBuiltinSkills() {
    try { return JSON.parse(N.assetText('skills-manifest.json') || '[]') || []; } catch { return []; }
  }
  function loadBuiltinPlugins() {
    try { return JSON.parse(N.assetText('plugins-manifest.json') || '[]') || []; } catch { return []; }
  }
  function loadSkills() {
    const builtin = loadBuiltinSkills();
    let user = [];
    try { user = JSON.parse(localStorage.getItem('vs_user_skills')||'[]') || []; } catch {}
    const seen = new Set();
    S.skills = [];
    for (const it of [...user, ...builtin]) {
      const key = (it.id || it.name || '').toLowerCase();
      if (!key || seen.has(key)) continue;
      seen.add(key);
      S.skills.push(it);
    }
  }
  function saveUserSkills() {
    try { localStorage.setItem('vs_user_skills', JSON.stringify(S.skills.filter(s=>!s.builtin).slice(0,200))); } catch {}
  }
  function loadPlugins() {
    const builtin = loadBuiltinPlugins();
    let user = [];
    try { user = JSON.parse(localStorage.getItem('vs_user_plugins')||'[]') || []; } catch {}
    const seen = new Set();
    S.plugins = [];
    for (const it of [...user, ...builtin]) {
      const key = (it.id || it.name || '').toLowerCase();
      if (!key || seen.has(key)) continue;
      seen.add(key);
      S.plugins.push(it);
    }
  }
  function saveUserPlugins() {
    try { localStorage.setItem('vs_user_plugins', JSON.stringify(S.plugins.filter(s=>!s.builtin).slice(0,200))); } catch {}
  }
  function loadActiveSkillPlugin() {
    try {
      const raw = localStorage.getItem('vs_active_skill_ids');
      S.activeSkillIds = raw ? JSON.parse(raw) : [];
      if (!Array.isArray(S.activeSkillIds)) S.activeSkillIds = [];
    } catch { S.activeSkillIds = []; }
    try {
      const raw = localStorage.getItem('vs_active_plugin_ids');
      S.activePluginIds = raw ? JSON.parse(raw) : [];
      if (!Array.isArray(S.activePluginIds)) S.activePluginIds = [];
    } catch { S.activePluginIds = []; }
    // migrate old single-select keys
    try {
      const oldS = localStorage.getItem('vs_active_skill_id');
      if (oldS && !S.activeSkillIds.includes(oldS)) S.activeSkillIds.push(oldS);
      localStorage.removeItem('vs_active_skill_id');
      const oldP = localStorage.getItem('vs_active_plugin_id');
      if (oldP && !S.activePluginIds.includes(oldP)) S.activePluginIds.push(oldP);
      localStorage.removeItem('vs_active_plugin_id');
    } catch {}
  }
  function saveActiveSkillPlugin() {
    try { localStorage.setItem('vs_active_skill_ids', JSON.stringify(S.activeSkillIds||[])); } catch {}
    try { localStorage.setItem('vs_active_plugin_ids', JSON.stringify(S.activePluginIds||[])); } catch {}
  }
  function isSkillActive(id) { return (S.activeSkillIds||[]).includes(id); }
  function isPluginActive(id) { return (S.activePluginIds||[]).includes(id); }
  function toggleSkillActive(id) {
    if (!id) return;
    if (isSkillActive(id)) S.activeSkillIds = S.activeSkillIds.filter(x=>x!==id);
    else S.activeSkillIds = [...(S.activeSkillIds||[]), id];
    saveActiveSkillPlugin();
    renderSkills(); renderActiveSkillBar();
  }
  function togglePluginActive(id) {
    if (!id) return;
    if (isPluginActive(id)) S.activePluginIds = S.activePluginIds.filter(x=>x!==id);
    else S.activePluginIds = [...(S.activePluginIds||[]), id];
    saveActiveSkillPlugin();
    renderPlugins(); renderActiveSkillBar();
  }
  function setAllActive(kind, on) {
    if (kind === 'skill') {
      S.activeSkillIds = on ? S.skills.map(s=>s.id) : [];
      saveActiveSkillPlugin(); renderSkills(); renderActiveSkillBar();
      toast(on ? `All ${S.skills.length} skills active` : 'All skills turned off');
    } else {
      S.activePluginIds = on ? S.plugins.map(p=>p.id) : [];
      saveActiveSkillPlugin(); renderPlugins(); renderActiveSkillBar();
      toast(on ? `All ${S.plugins.length} plugins active` : 'All plugins turned off');
    }
  }
  function itemText(it, kind) {
    if (!it) return '';
    try {
      if (it.builtin) {
        if (kind === 'plugin' && it.readme) { const t = N && N.assetText(it.readme); if (t) return t; }
        return (N && N.assetText(it.path||'')) || '';
      }
      return (N && N.readUserFile(it.path||'')) || '';
    } catch { return ''; }
  }

  // Conservative token estimate used only for budgeting prompts. English/code
  // averages around 3-4 chars per token; 3.2 keeps us safely under the model ctx.
  const CHARS_PER_TOKEN = 3.2;
  function estimateTokens(text) {
    return Math.ceil(String(text || '').length / CHARS_PER_TOKEN);
  }
  function tokensToChars(tokens) {
    return Math.max(0, Math.floor(tokens * CHARS_PER_TOKEN));
  }
  function clipTokens(text, maxTokens) {
    const s = String(text || '');
    const max = tokensToChars(maxTokens);
    return s.length <= max ? s : s.slice(0, Math.max(0, max - 1)) + '…';
  }
  function queryWords(text) {
    const stop = new Set(('the a an and or for with this that from your you are can how what when where why use using make me my our is are to of in on at it as be do does not no yes hello hi please').split(' '));
    return Array.from(new Set(String(text || '').toLowerCase().match(/[a-z0-9_+.#-]{3,}/g) || []))
      .filter(w => !stop.has(w)).slice(0, 24);
  }
  function relevanceScore(it, words) {
    if (!words.length) return 0;
    const hay = ((it.name || '') + ' ' + (it.id || '') + ' ' + (it.description || '')).toLowerCase();
    let score = 0;
    for (const w of words) if (hay.includes(w)) score += (it.name || '').toLowerCase().includes(w) ? 4 : 2;
    return score;
  }
  /**
   * Builds a context-aware skills/plugins block. All enabled items stay listed in a
   * compact catalog, while full instruction bodies are loaded for the most relevant
   * items only. This lets "All on" work without blowing the model context.
   */
  function activeInstructionsBlock(activeSkills, activePlugins, budgetTokens, userText) {
    const words = queryWords(userText);
    const out = [];
    let remaining = Math.max(0, budgetTokens);
    const groups = [
      { kind: 'skill', items: activeSkills, label: 'SKILLS', share: 0.68, open: '### Skill: ', bodyHint: 'skill' },
      { kind: 'plugin', items: activePlugins, label: 'PLUGINS', share: 0.32, open: '### Plugin: ', bodyHint: 'plugin' }
    ];
    for (const g of groups) {
      if (!g.items.length) continue;
      let groupBudget = Math.floor(remaining * (g.kind === 'plugin' && !activeSkills.length ? 1 : g.share));
      if (g.kind === 'skill' && !activePlugins.length) groupBudget = remaining;
      if (g.kind === 'plugin' && !activeSkills.length) groupBudget = remaining;
      groupBudget = Math.min(groupBudget, remaining);
      if (groupBudget < 60) break;
      const header = `[ACTIVE ${g.label} — ${g.items.length} enabled]\n` +
        `Every ${g.kind} below is enabled. Use the matching full instructions when relevant; the compact catalog keeps all of them visible without overflowing the model context.`;
      // Reserve roughly 55% of the group budget for the compact catalog and 45%
      // for full bodies of the most relevant entries.
      const catalogBudget = Math.floor(groupBudget * 0.55);
      const bodyBudget = groupBudget - catalogBudget;
      let catalogUsed = 0;
      const cat = [];
      for (const it of g.items) {
        const desc = String(it.description || '').replace(/\s+/g, ' ').trim();
        let line = `- ${it.name || it.id}${desc ? ': ' + clipTokens(desc, 18) : ''}`;
        const cost = estimateTokens(line);
        if (catalogUsed + cost > catalogBudget) {
          const left = g.items.length - cat.length;
          if (left > 0) cat.push(`- … plus ${left} more ${g.kind}${left === 1 ? '' : 's'} (enabled)`);
          break;
        }
        cat.push(line);
        catalogUsed += cost;
      }
      const ranked = g.items.map(it => ({ it, score: relevanceScore(it, words) }))
        .sort((a, b) => b.score - a.score);
      const bodies = [];
      let bodyUsed = 0;
      for (const r of ranked) {
        if (bodyBudget <= 0 || bodyUsed >= bodyBudget) break;
        // If nothing matched the query, don't dump every full skill body; the
        // compact catalog is enough and keeps simple chats fast.
        if (words.length && r.score <= 0) continue;
        if (!words.length && r.score <= 0) continue;
        const raw = itemText(r.it, g.bodyHint) || '';
        if (!raw.trim()) continue;
        const maxForOne = Math.min(bodyBudget - bodyUsed, Math.min(900, Math.max(180, Math.floor(bodyBudget / 4))));
        if (maxForOne < 80) break;
        const body = clipTokens(raw, maxForOne);
        const chunk = `${g.open}${r.it.name || r.it.id}\n${body}`;
        bodies.push(chunk);
        bodyUsed += estimateTokens(chunk);
      }
      const block = header + '\n' + cat.join('\n') +
        (bodies.length ? `\n\n[Full instructions for relevant ${g.kind}s]\n` + bodies.join('\n\n') : '');
      const cost = estimateTokens(block);
      if (cost > groupBudget) {
        out.push(clipTokens(block, groupBudget));
        remaining -= groupBudget;
      } else {
        out.push(block);
        remaining -= cost;
      }
    }
    return out.join('\n\n');
  }
  function renderActiveSkillBar() {
    const bar = $('#activeSkillBar'); if (!bar) return;
    const skills = (S.skills||[]).filter(s => isSkillActive(s.id));
    const plugins = (S.plugins||[]).filter(p => isPluginActive(p.id));
    if (!skills.length && !plugins.length) { bar.classList.add('hidden'); bar.innerHTML=''; return; }
    bar.classList.remove('hidden');
    const chips = [];
    for (const s of skills.slice(0, 8)) chips.push(`<span class="active-chip"><svg class="ico"><use href="#i-spark"/></svg>${esc(s.name||s.id)} <button data-clearskill="${esc(s.id)}" aria-label="Remove skill">×</button></span>`);
    if (skills.length > 8) chips.push(`<span class="active-chip">+${skills.length-8} more skills</span>`);
    for (const p of plugins.slice(0, 6)) chips.push(`<span class="active-chip plugin"><svg class="ico"><use href="#i-puzzle"/></svg>${esc(p.name||p.id)} <button data-clearplugin="${esc(p.id)}" aria-label="Remove plugin">×</button></span>`);
    if (plugins.length > 6) chips.push(`<span class="active-chip plugin">+${plugins.length-6} more plugins</span>`);
    chips.push(`<button class="mini-btn" id="clearAllActive" style="margin-left:auto">Clear all</button>`);
    bar.innerHTML = chips.join('');
    bar.querySelectorAll('[data-clearskill]').forEach(b=>b.onclick=()=>toggleSkillActive(b.dataset.clearskill));
    bar.querySelectorAll('[data-clearplugin]').forEach(b=>b.onclick=()=>togglePluginActive(b.dataset.clearplugin));
    const clear = $('#clearAllActive'); if (clear) clear.onclick = () => { S.activeSkillIds=[]; S.activePluginIds=[]; saveActiveSkillPlugin(); renderSkills(); renderPlugins(); renderActiveSkillBar(); };
  }
  function promptGithubImport(kind) {
    showModal(`<h3>Add ${kind==='plugin'?'plugin':'skill'} from GitHub</h3>
      <p class="muted">Paste a public GitHub repository URL or <code>owner/repo</code>. VenomStudio will import ${kind==='plugin'?'plugin.json files':'SKILL.md files'} from it. Everything stays on-device.</p>
      <p class="muted" style="margin-top:6px">Examples: <code>anthropics/skills</code> (skills) · <code>obra/superpowers</code> (plugins). You can also paste a <code>.../tree/branch/folder</code> link to import just that folder.</p>
      <label>GitHub repository</label>
      <input id="ghRepoUrl" type="text" placeholder="https://github.com/owner/repo" spellcheck="false">
      <div class="row" style="margin-top:14px">
        <button class="primary-btn" id="ghImportGo">Import</button>
        <button class="ghost-btn" id="modalCancel">Cancel</button>
      </div>
      <div class="muted" id="ghImportStatus" style="margin-top:10px"></div>`);
    $('#modalCancel').onclick = closeModal;
    const doImport = () => {
      const url = $('#ghRepoUrl').value.trim();
      if (!url) { $('#ghImportStatus').textContent = 'Paste a GitHub repo first.'; return; }
      const btn = $('#ghImportGo'); btn.disabled = true; btn.textContent = 'Importing…';
      $('#ghImportStatus').textContent = 'Importing from GitHub…';
      call('githubImport', url, kind);
    };
    $('#ghImportGo').onclick = doImport;
    $('#ghRepoUrl').addEventListener('keydown', (e)=>{ if (e.key === 'Enter') { e.preventDefault(); doImport(); } });
    setTimeout(()=>{ try { $('#ghRepoUrl').focus(); } catch {} }, 60);
  }
  function renderSkills() {
    const box = $('#skillsList'); if (!box) return;
    const q = ($('#skillSearch')?.value||'').toLowerCase().trim();
    const items = S.skills.filter(s => !q || (s.name||'').toLowerCase().includes(q) || (s.description||'').toLowerCase().includes(q) || (s.source||'').toLowerCase().includes(q));
    $('#skillCount').textContent = items.length + ' skills';
    const ac = $('#skillActiveCount'); if (ac) ac.textContent = (S.activeSkillIds||[]).length + ' active';
    if (!items.length) { box.innerHTML = '<div class="muted">No skills match.</div>'; return; }
    box.innerHTML = items.map(s => {
      const on = isSkillActive(s.id);
      return `
      <div class="skill-card ${on?'active-card':''}" data-skill="${esc(s.id)}">
        <div class="skill-card-top">
          <div class="skill-badge"><svg class="ico"><use href="#i-spark"/></svg></div>
          <div class="grow">
            <strong>${esc(s.name||s.id)}</strong>
            <span class="muted">${esc(s.builtin ? 'Built-in' : ('GitHub: ' + (s.source||'imported')))}</span>
          </div>
          ${on?'<span class="badge gguf" style="margin-left:auto">Active</span>':''}
        </div>
        <p>${esc((s.description||'').slice(0,160))}</p>
        <div class="row" style="margin-top:10px">
          <button class="mini-btn" data-skillopen="${esc(s.id)}">Open</button>
          <button class="mini-btn ${on?'primary-btn':'ghost-btn'}" data-skilluse="${esc(s.id)}">${on?'Active ✓':'Use in chat'}</button>
          ${!s.builtin ? `<button class="mini-btn danger" data-skilldel="${esc(s.id)}">Remove</button>` : ''}
        </div>
      </div>`; }).join('');
    box.querySelectorAll('[data-skillopen]').forEach(b=>b.onclick=()=>openSkill(b.dataset.skillopen));
    box.querySelectorAll('[data-skilluse]').forEach(b=>b.onclick=()=>toggleSkillActive(b.dataset.skilluse));
    box.querySelectorAll('[data-skilldel]').forEach(b=>b.onclick=()=>{
      const id=b.dataset.skilldel;
      S.skills=S.skills.filter(x=>x.id!==id);
      S.activeSkillIds=(S.activeSkillIds||[]).filter(x=>x!==id);
      saveUserSkills(); saveActiveSkillPlugin(); renderSkills(); renderActiveSkillBar();
    });
  }
  function openSkill(id) {
    const it = S.skills.find(x=>x.id===id); if (!it) return;
    const text = itemText(it, 'skill');
    const active = isSkillActive(id);
    showModal(`<h3>${esc(it.name||id)}</h3>
      <p class="muted">${esc(it.description||'')}</p>
      <pre class="skill-view">${esc((text||'No content').slice(0,12000))}</pre>
      <div class="row" style="margin-top:14px">
        <button class="primary-btn" id="modalUseSkill">${active?'Active ✓ — tap to turn off':'Use in chat'}</button>
        <button class="ghost-btn" id="modalCancel">Close</button>
      </div>`);
    $('#modalUseSkill').onclick = () => { closeModal(); toggleSkillActive(id); };
    $('#modalCancel').onclick = closeModal;
  }
  function renderPlugins() {
    const box = $('#pluginsList'); if (!box) return;
    const q = ($('#pluginSearch')?.value||'').toLowerCase().trim();
    const items = S.plugins.filter(s => !q || (s.name||'').toLowerCase().includes(q) || (s.description||'').toLowerCase().includes(q));
    $('#pluginCount').textContent = items.length + ' plugins';
    const ac = $('#pluginActiveCount'); if (ac) ac.textContent = (S.activePluginIds||[]).length + ' active';
    if (!items.length) { box.innerHTML = '<div class="muted">No plugins match.</div>'; return; }
    box.innerHTML = items.map(s => {
      const on = isPluginActive(s.id);
      return `
      <div class="skill-card ${on?'active-card':''}" data-plugin="${esc(s.id)}">
        <div class="skill-card-top">
          <div class="skill-badge plugin"><svg class="ico"><use href="#i-puzzle"/></svg></div>
          <div class="grow">
            <strong>${esc(s.name||s.id)}</strong>
            <span class="muted">${esc(s.builtin ? 'Built-in' : ('GitHub: ' + (s.source||'imported')))}</span>
          </div>
          ${on?'<span class="badge gguf" style="margin-left:auto">Active</span>':''}
        </div>
        <p>${esc((s.description||'No description').slice(0,160))}</p>
        <div class="row" style="margin-top:10px">
          <button class="mini-btn" data-pluginopen="${esc(s.id)}">Open</button>
          <button class="mini-btn ${on?'primary-btn':'ghost-btn'}" data-pluginuse="${esc(s.id)}">${on?'Active ✓':'Use in chat'}</button>
          ${!s.builtin ? `<button class="mini-btn danger" data-plugindel="${esc(s.id)}">Remove</button>` : ''}
        </div>
      </div>`; }).join('');
    box.querySelectorAll('[data-pluginopen]').forEach(b=>b.onclick=()=>openPlugin(b.dataset.pluginopen));
    box.querySelectorAll('[data-pluginuse]').forEach(b=>b.onclick=()=>togglePluginActive(b.dataset.pluginuse));
    box.querySelectorAll('[data-plugindel]').forEach(b=>b.onclick=()=>{
      const id=b.dataset.plugindel;
      S.plugins=S.plugins.filter(x=>x.id!==id);
      S.activePluginIds=(S.activePluginIds||[]).filter(x=>x!==id);
      saveUserPlugins(); saveActiveSkillPlugin(); renderPlugins(); renderActiveSkillBar();
    });
  }
  function openPlugin(id) {
    const it = S.plugins.find(x=>x.id===id); if (!it) return;
    const text = itemText(it, 'plugin');
    const active = isPluginActive(id);
    showModal(`<h3>${esc(it.name||id)}</h3>
      <p class="muted">${esc(it.description||'')}</p>
      <pre class="skill-view">${esc((text||'No content').slice(0,12000))}</pre>
      <div class="row" style="margin-top:14px">
        <button class="primary-btn" id="modalUsePlugin">${active?'Active ✓ — tap to turn off':'Use in chat'}</button>
        <button class="ghost-btn" id="modalCancel">Close</button>
      </div>`);
    $('#modalUsePlugin').onclick = () => { closeModal(); togglePluginActive(id); };
    $('#modalCancel').onclick = closeModal;
  }

  function loadChat() {
    loadChats();
    if (!S.activeChatId) S.activeChatId = S.chats[0]?.id || uid();
    let c = S.chats.find(x=>x.id===S.activeChatId);
    if (!c) { c=newChatObj('chat','New Chat',[]); saveChatToFile('chat', c); S.chats=listChatsFromDir(CHAT_DIR); S.activeChatId=c.id; }
    S.messages = c.messages || [];
    renderChatListCount();
  }
  function saveChat() {
    persistChats();
  }
  function newChat() {
    if (S.messages && S.messages.length) saveChat();
    const c = newChatObj('chat','New Chat',[]);
    saveChatToFile('chat', c);
    S.chats = listChatsFromDir(CHAT_DIR);
    S.activeChatId = c.id;
    S.messages = [];
    saveChat(); renderChat(); renderChatList(); renderChatListCount(); go('chat');
    setTimeout(()=>$('#chatInput').focus(), 120);
  }
  function openChat(id) {
    if (S.messages && S.messages.length) saveChat();
    const c = S.chats.find(x=>x.id===id);
    if (!c) return;
    S.activeChatId = id;
    S.messages = c.messages || [];
    renderChat(); go('chat');
  }
  function relTime(ts) {
    const s = Math.max(0, Math.floor((Date.now()-Number(ts||0))/1000));
    if (s < 60) return 'now';
    if (s < 3600) return Math.floor(s/60)+'m';
    if (s < 86400) return Math.floor(s/3600)+'h';
    const d = new Date(Number(ts||Date.now()));
    const today = new Date(); today.setHours(0,0,0,0);
    if (d >= today) return 'Today';
    const yest = new Date(today.getTime()-86400000);
    if (d >= yest) return 'Yesterday';
    return d.toLocaleDateString();
  }
  function chatGroup(ts) {
    const d = new Date(Number(ts||Date.now()));
    const today = new Date(); today.setHours(0,0,0,0);
    if (d >= today) return 'Today';
    const yest = new Date(today.getTime()-86400000);
    if (d >= yest) return 'Yesterday';
    if (d >= new Date(today.getTime()-7*86400000)) return 'Previous 7 days';
    return 'Older';
  }
  function renderChatListCount() {
    const n = (S.chats||[]).length;
    const b = $('#chatCountBadge'); if (b) b.textContent = n + (n===1?' chat':' chats');
  }
  function renderChatList() {
    const box = $('#chatListItems'); if (!box) return;
    const q = ($('#chatListSearch')?.value||'').toLowerCase().trim();
    const chats = S.chats.slice().sort((a,b)=>(b.updated||0)-(a.updated||0)).filter(c=>!q || (c.title||'').toLowerCase().includes(q));
    if (!chats.length) {
      box.innerHTML = `<div class="empty-models" style="margin-top:40px"><svg class="ghost-big"><use href="#i-ghost"/></svg><h3>No chats yet</h3><p>Tap New chat to start a local conversation.</p></div>`;
      return;
    }
    let html='', lastGroup='';
    for (const c of chats) {
      const g = chatGroup(c.updated);
      if (g !== lastGroup) { html += `<div class="chat-group">${esc(g)}</div>`; lastGroup=g; }
      const active = c.id===S.activeChatId;
      html += `<div class="chat-row ${active?'active':''}" data-chat="${esc(c.id)}">
        <svg class="ico"><use href="#i-chat"/></svg>
        <div class="grow"><strong>${esc(c.title||'New Chat')}</strong><span>${esc(PERSONAS[c.persona||'builder']?.name||'Builder')} · ${(c.messages||[]).length} messages</span></div>
        <span class="time">${esc(relTime(c.updated))}</span>
        <button class="mini-btn del" data-chatdel="${esc(c.id)}" title="Delete"><svg class="ico"><use href="#i-trash"/></svg></button>
      </div>`;
    }
    box.innerHTML = html;
    box.querySelectorAll('[data-chat]').forEach(el=>el.onclick=(e)=>{
      if (e.target.closest('[data-chatdel]')) return;
      openChat(el.dataset.chat);
    });
    box.querySelectorAll('[data-chatdel]').forEach(b=>b.onclick=(e)=>{
      e.stopPropagation();
      const id=b.dataset.chatdel;
      confirmModal('Delete chat?', 'This conversation will be removed from this phone.', ()=>{
        S.chats = S.chats.filter(x=>x.id!==id);
        try { call('deletePath', CHAT_DIR + '/' + id + '.json'); } catch {}
        if (S.activeChatId===id) {
          S.activeChatId = S.chats[0]?.id || uid();
          S.messages = S.chats[0]?.messages || [];
          if (S.activeChatId) saveChat(); else { const c=newChatObj('chat','New Chat',[]); saveChatToFile('chat',c); S.chats=listChatsFromDir(CHAT_DIR); S.activeChatId=c.id; }
        }
        renderChatList(); renderChat(); renderChatListCount();
      });
    });
  }

  function renderChat() {
    if (!S.messages.length) loadChat();
    const list = $('#chatList');
    if (!S.messages.length) {
      list.innerHTML = `<div class="welcome">
        <img class="hero-logo" src="icon.png" alt="">
        <h2>Build something.</h2>
        <p>Your local model runs on this phone. No cloud, no tokens, no login. Pick a model in Models, then start chatting.</p>
        <div class="suggest">
          <button data-suggest="Build a simple todo app in HTML, CSS and JavaScript in one file."><strong>Build an app</strong><span>Create a small project from scratch.</span></button>
          <button data-suggest="Explain this code and point out bugs:\n\n"><strong>Debug code</strong><span>Paste code and find the problem.</span></button>
          <button data-suggest="Refactor this code to be cleaner and safer:\n\n"><strong>Refactor</strong><span>Improve structure without breaking it.</span></button>
          <button data-suggest="Write a Python script that "><strong>Write a script</strong><span>Generate a quick utility.</span></button>
        </div>
      </div>`;
      list.querySelectorAll('[data-suggest]').forEach(b=>b.onclick=()=>{ $('#chatInput').value=b.dataset.suggest; $('#chatInput').focus(); autosizeChat(); });
      return;
    }
    list.innerHTML = S.messages.map((m,i)=>renderMsg(m,i)).join('');
    bindMsgActions();
    scrollChat();
  }

  function renderMsg(m, i) {
    const user = m.role === 'user';
    const avatar = user ? '' : `<div class="avatar"><svg class="ico"><use href="#i-spark"/></svg></div>`;
    const content = user ? `<p>${esc(m.content)}</p>` : (m.content ? renderMarkdown(m.content) : (m.streaming ? '<span class="muted">Thinking…</span>' : '<span class="muted">No response</span>'));
    const meta = !user && m.stats ? `<div class="meta"><span>${Number(m.stats.tokPerSec||0).toFixed(1)} tok/s</span><span>${m.stats.tokens||0} tokens</span><span>TTFT ${m.stats.ttftMs||0}ms</span></div>` : '';
    const actions = !user && !m.streaming ? `<div class="actions">
      <button data-copy="${i}"><svg class="ico" style="width:13px;height:13px"><use href="#i-copy"/></svg>Copy</button>
      <button data-speak="${i}"><svg class="ico" style="width:13px;height:13px"><use href="#i-speaker"/></svg>Speak</button>
      ${i===S.messages.length-1?`<button data-retry="${i}"><svg class="ico" style="width:13px;height:13px"><use href="#i-retry"/></svg>Retry</button>`:''}
      <button data-delmsg="${i}"><svg class="ico" style="width:13px;height:13px"><use href="#i-trash"/></svg>Delete</button>
    </div>` : (user && !S.generating ? `<div class="actions"><button data-edit="${i}"><svg class="ico" style="width:13px;height:13px"><use href="#i-edit"/></svg>Edit</button></div>` : '');
    return `<div class="msg ${user?'user':'assistant'}">${avatar}<div class="bubble">${content}${meta}${actions}</div></div>`;
  }

  function bindMsgActions() {
    $$('#chatList [data-copy]').forEach(b=>b.onclick=()=>{ const m=S.messages[+b.dataset.copy]; copyText(m?.content||''); });
    $$('#chatList [data-speak]').forEach(b=>b.onclick=()=>{ const m=S.messages[+b.dataset.speak]; if (m && m.content) call('speak', m.content); });
    $$('#chatList [data-delmsg]').forEach(b=>b.onclick=()=>{ S.messages.splice(+b.dataset.delmsg,1); saveChat(); renderChat(); });
    $$('#chatList [data-retry]').forEach(b=>b.onclick=()=>retryLast());
    $$('#chatList [data-edit]').forEach(b=>b.onclick=()=>{ const m=S.messages[+b.dataset.edit]; if(m){ $('#chatInput').value=m.content; autosizeChat(); $('#chatInput').focus(); } });
    $$('#chatList [data-apply]').forEach(b=>b.onclick=()=>applyCodeBlock(b.dataset.apply));
    $$('#chatList [data-copycode]').forEach(b=>b.onclick=()=>copyText(decodeURIComponent(b.dataset.copycode)));
  }

  function scrollChat() { const el=$('#chatScroll'); el.scrollTop = el.scrollHeight; }
  function autosizeChat() { const t=$('#chatInput'); t.style.height='auto'; t.style.height=Math.min(220,t.scrollHeight)+'px'; }

  function onSend() {
    if (S.generating) { S.agent.stopped = true; S.agent.running = false; call('stopChat'); return; }
    if (S.mc.generating) { toast('The Minecraft chat is still replying'); return; }
    const text = $('#chatInput').value.trim();
    if (!text) return;
    if (!S.server.running) { toast('Load a model first (Models tab)'); go('models'); return; }
    call('stopSpeak');
    if (toolsActive()) { S.agent.running = true; S.agent.stopped = false; S.agent.steps = 0; }
    $('#chatInput').value=''; autosizeChat(); localStorage.removeItem('vs_draft');
    S.lastUser = text;
    S.messages.push({role:'user', content:text, ts:now()});
    S.messages.push({role:'assistant', content:'', ts:now(), streaming:true});
    saveChat(); renderChat(); setGenerating(true);
    sendToModel();
  }

  function retryLast() {
    if (S.generating) return;
    // find last user
    let last = '';
    for (let i=S.messages.length-1;i>=0;i--) if (S.messages[i].role==='user') { last=S.messages[i].content; break; }
    if (!last) return;
    // remove trailing assistant
    if (S.messages.length && S.messages[S.messages.length-1].role==='assistant') S.messages.pop();
    S.messages.push({role:'assistant', content:'', ts:now(), streaming:true});
    S.lastUser = last; saveChat(); renderChat(); setGenerating(true); sendToModel();
  }

  // Ask the local model to answer in the app's chosen UI language.
  // Use plain English language names in prompts: small models sometimes echo
  // the native-script name (e.g. "বাংলা:") back as a prefix if it appears there.
  const REPLY_LANG_NAMES = {
    en:'English',
    es:'Spanish', pt:'Portuguese', fr:'French', de:'German',
    hi:'Hindi', ar:'Arabic', id:'Indonesian', ru:'Russian',
    zh:'Simplified Chinese', ja:'Japanese', ko:'Korean', it:'Italian',
    tr:'Turkish', vi:'Vietnamese', th:'Thai', bn:'Bengali',
    ur:'Urdu', fa:'Persian', pl:'Polish'
  };
  // Native-language reminders anchor weak local models (e.g. 0.6B) to the
  // chosen reply language much more reliably than English-only instructions.
  const REPLY_LANG_REMINDERS = {
    en:'Answer in English only. No language label. Do not repeat this note.',
    es:'Responde solo en español. Sin etiqueta de idioma. No repitas esta nota.',
    pt:'Responda apenas em português. Sem rótulo de idioma. Não repita esta nota.',
    fr:'Réponds uniquement en français. Sans étiquette de langue. Ne répète pas cette note.',
    de:'Antworte nur auf Deutsch. Keine Sprachbezeichnung voranstellen. Wiederhole diesen Hinweis nicht.',
    hi:'केवल हिंदी में उत्तर दें। भाषा का लेबल न लगाएं। इस निर्देश को दोहराएं नहीं।',
    ar:'أجب بالعربية فقط. بدون تسمية للغة. لا تكرر هذه الملاحظة.',
    id:'Jawab hanya dalam bahasa Indonesia. Tanpa label bahasa. Jangan ulangi catatan ini.',
    ru:'Отвечай только на русском. Без подписи языка. Не повторяй эту инструкцию.',
    zh:'只用简体中文回答。不要加语言标签。不要重复这条说明。',
    ja:'必ず日本語だけで答えてください。言語名のラベルは付けないでください。この指示を繰り返さないでください。',
    ko:'한국어로만 답하세요. 언어 이름을 붙이지 마세요. 이 지시를 반복하지 마세요.',
    it:'Rispondi solo in italiano. Senza etichetta della lingua. Non ripetere questa nota.',
    tr:'Yalnızca Türkçe yanıtla. Dil etiketi kullanma. Bu notu tekrarlama.',
    vi:'Chỉ trả lời bằng tiếng Việt. Không ghi nhãn ngôn ngữ. Không lặp lại ghi chú này.',
    th:'ตอบเป็นภาษาไทยเท่านั้น ห้ามใส่ป้ายชื่อภาษา ห้ามพูดซ้ำข้อความนี้',
    bn:'শুধু বাংলায় উত্তর দিন। ভাষার নামের লেবেল দেবেন না। এই নির্দেশটি পুনরাবৃত্তি করবেন না।',
    ur:'صرف اردو میں جواب دیں۔ زبان کا لیبل نہ لگائیں۔ اس ہدایت کو دہرائیں نہیں۔',
    fa:'فقط به فارسی پاسخ بده. برچسب نام زبان را اضافه نکن. این دستور را تکرار نکن.',
    pl:'Odpowiadaj tylko po polsku. Bez etykiety języka. Nie powtarzaj tej uwagi.'
  };
  // Single source of truth: the rendered UI language. Keep the saved setting
  // and the DOM/i18n layer in sync so the model gets the same language the
  // user sees, even after upgrades or invalid/old saved values.
  function appLanguage() {
    const known = (window.I18N ? I18N.languages : Object.keys(REPLY_LANG_NAMES)).map(l => l.code || l);
    let code = S.settings && S.settings.language;
    if (!code || known.indexOf(code) < 0) code = window.I18N ? I18N.current() : 'en';
    if (known.indexOf(code) < 0) code = 'en';
    if (window.I18N && I18N.current() !== code) { try { I18N.setLanguage(code); } catch (e) {} }
    if (S.settings && S.settings.language !== code) S.settings.language = code;
    return code;
  }
  function replyLanguageDirective() {
    const code = appLanguage();
    const name = REPLY_LANG_NAMES[code];
    const nativeRule = REPLY_LANG_REMINDERS[code];
    if (!name) return '';
    return 'Reply language: ALWAYS write your entire reply in ' + name + ' only, even if the user, earlier messages or attached files use another language, unless the user explicitly asks for a different language.'
      + (code === 'en' ? '' : ' Do not answer in English by default; the selected reply language is ' + name + '.')
      + ' Never begin with a language name. Keep code, commands, file paths and technical identifiers unchanged.'
      + (nativeRule ? ' ' + nativeRule : '');
  }
  // Small models (especially 0.6B) follow an instruction much better when it
  // appears in the newest turn too, and the tail of the message survives
  // context trimming in both ChatClient and LiteRTClient.
  function appendLanguageReminder(msgs, useNative) {
    const code = appLanguage();
    const name = REPLY_LANG_NAMES[code];
    if (!name || !msgs || !msgs.length) return;
    const reminder = useNative && REPLY_LANG_REMINDERS[code]
      ? REPLY_LANG_REMINDERS[code]
      : 'Answer in ' + name + ' only. No language label. Do not repeat this note.';
    for (let i = msgs.length - 1; i >= 0; i--) {
      const m = msgs[i];
      if (m && m.role === 'user') {
        m.content = String(m.content || '') + '\n\n[' + reminder + ']';
        break;
      }
    }
  }

  function sendToModel() {
    const persona = PERSONAS[S.settings.persona] || PERSONAS.builder;
    const ctx = Math.max(1024, Number(S.settings.ctx) || 4096);
    const imgs = S.attachments.filter(a=>a.kind==='image' && a.dataUrl).map(a=>a.dataUrl);
    let maxOut = Number(S.settings.maxTokens ?? 512);
    // Leave enough room for the prompt. If the user asked for a huge response,
    // cap it so the request can never exceed the loaded context.
    maxOut = Math.max(64, Math.min(maxOut, Math.max(128, Math.floor(ctx * 0.45))));
    if (imgs.length) maxOut = Math.max(64, Math.min(maxOut, Math.floor(ctx * 0.35)));
    // Vision images consume context tokens too; keep room for them.
    const imageReserve = imgs.length ? Math.min(Math.floor(ctx * 0.45), 1200 * Math.min(2, imgs.length)) : 0;
    let promptBudget = Math.max(256, ctx - maxOut - 96 - imageReserve); // safety margin for template tokens
    const lastUser = [...S.messages].reverse().find(m => m.role === 'user');
    const userText = lastUser ? lastUser.content : '';

    let sys = persona.prompt;
    if (S.settings.systemPrompt && S.settings.systemPrompt.trim()) sys += "\n\nUser instructions:\n" + S.settings.systemPrompt.trim();

    // Cap persona/user instructions and optional open-file context.
    const baseCap = Math.max(180, Math.floor(promptBudget * 0.18));
    sys = clipTokens(sys, baseCap);
    if (S.agent.on) {
      // After a tool result the agent loop must keep its tool manual even if
      // the result text is short or has no task keyword (e.g. "(empty folder)").
      const continuing = S.agent.running && /^\[Tool result\]/.test(String(userText || ''));
      if (continuing || agentNeedsTools(userText)) sys += '\n\n' + agentManual();
      else sys += '\n\nThis message is a greeting or casual question. Answer it directly in plain text. Do NOT call any tools.';
    }
    // The language rule is appended at the very end of the system prompt
    // (after skills, attached files and open-file context) so small models
    // weight it last, but reserve its tokens up front so trimming keeps room.
    const langRule = replyLanguageDirective();
    const langRuleCost = langRule ? estimateTokens(langRule) + 2 : 0;
    const tab = activeTab();
    if (tab && tab.path) {
      const fileCap = Math.max(120, Math.floor(promptBudget * 0.16));
      const snippet = clipTokens((tab.content||'').slice(0, 6000), fileCap);
      sys += `\n\nCurrent open file: ${tab.path}\nLanguage: ${tab.lang||'plaintext'}\nContent:\n\`\`\`\n${snippet}\n\`\`\``;
    }

    const docs = S.attachments.filter(a=>a.kind==='file');
    if (docs.length) {
      const docsBudget = Math.max(80, Math.floor(promptBudget * 0.12));
      // Text files are inlined; binary files are listed by name (content not included).
      const parts = docs.map(a => (a.text && a.text.trim()) ? `--- ${a.name} ---\n${a.text}` : `--- ${a.name} ---\n(binary file, content not included)`);
      sys += '\n\nAttached files:\n' + clipTokens(parts.join('\n\n'), docsBudget);
    }

    // Budget history for roughly 35% of the prompt, newest messages first.
    let historyBudget = Math.floor(promptBudget * 0.35);
    const msgs = [];
    const hist = S.messages.filter(m=>!m.streaming);
    for (let i = hist.length - 1; i >= 0; i--) {
      const m = hist[i];
      if (!m || !m.content) continue;
      const cost = estimateTokens(m.content) + 12;
      if (cost > historyBudget) break;
      historyBudget -= cost;
      msgs.unshift({role:m.role, content:m.content});
    }
    if (!msgs.length && lastUser) msgs.push({role:'user', content:lastUser.content});

    const used = estimateTokens(sys) + msgs.reduce((n,m)=>n + estimateTokens(m.content) + 12, 0) + 96 + langRuleCost;
    const activeSkills = (S.skills||[]).filter(x => isSkillActive(x.id));
    const activePlugins = (S.plugins||[]).filter(x => isPluginActive(x.id));
    let activeBudget = Math.max(0, promptBudget - used);
    if ((activeSkills.length || activePlugins.length) && activeBudget > 80) {
      const block = activeInstructionsBlock(activeSkills, activePlugins, activeBudget, userText);
      if (block) sys += '\n\n' + block;
    }

    // Final guard: if we are still over budget (long user message, unusual
    // tokenizer), drop the active-skill bodies first, then oldest history.
    let total = estimateTokens(sys) + msgs.reduce((n,m)=>n + estimateTokens(m.content) + 12, 0) + langRuleCost;
    if (total > promptBudget - 32) {
      const activeBlockStart = sys.indexOf('\n\n[ACTIVE ');
      if (activeBlockStart >= 0) sys = sys.slice(0, activeBlockStart);
      total = estimateTokens(sys) + msgs.reduce((n,m)=>n + estimateTokens(m.content) + 12, 0) + langRuleCost;
    }
    while (msgs.length > 1 && total > promptBudget - 32) {
      msgs.shift();
      total = estimateTokens(sys) + msgs.reduce((n,m)=>n + estimateTokens(m.content) + 12, 0) + langRuleCost;
    }
    if (langRule) sys += '\n\n' + langRule;
    // Reinforce the chosen reply language on the newest user turn so small
    // models and trimmed prompts still answer in the app's language.
    appendLanguageReminder(msgs, false);

    const req = {
      messages: msgs,
      temp: Number(S.settings.temp ?? 0.7),
      topP: Number(S.settings.topP ?? 0.9),
      maxTokens: maxOut,
      ctx: ctx,
      template: S.settings.template || 'auto',
      systemPrompt: sys,
      model: S.server.name || '',
      images: imgs
    };
    S.attachments = [];
    renderAttachmentChips();
    if (imgs.length && !(S.server.running && S.server.vision)) {
      const textOnly = S.server.runtime === 'LiteRT' ? 'this LiteRT model is text-only' : 'this model has no vision projector';
      setTimeout(() => toast('Image attached, but ' + textOnly + '. Load SmolVLM / Qwen2.5-VL in Models to let the AI see images.'), 60);
    }
    call('chat', JSON.stringify(req));
  }

  function setGenerating(v) {
    S.generating = v;
    const btn = $('#sendBtn');
    btn.classList.toggle('stop', v);
    btn.innerHTML = v ? '<svg class="ico"><use href="#i-stop"/></svg>' : '<svg class="ico"><use href="#i-spark"/></svg>';
    $('#chatStats').classList.toggle('hidden', !v);
    if (!v) { /* keep last stats visible briefly */ }
  }

  function appendToken(text) {
    const last = S.messages[S.messages.length-1];
    if (!last || last.role !== 'assistant') return;
    last.content += text;
    // lightweight update: re-render only last bubble
    const list = $('#chatList');
    const bubbles = list.querySelectorAll('.msg.assistant');
    const lastBubble = bubbles[bubbles.length-1];
    if (lastBubble) {
      const body = lastBubble.querySelector('.bubble');
      body.innerHTML = renderMarkdown(last.content || '') + (last.streaming ? '' : '');
      bindMsgActions();
      scrollChat();
    } else {
      renderChat();
    }
  }

  // ---------- agent mode (local model tool loop) ----------
  const AGENT_MAX_STEPS = 10;
  function renderAgentToggle() {
    const b = $('#agentToggle'); if (!b) return;
    b.textContent = 'Agent: ' + (S.agent.on ? 'ON' : 'OFF');
    b.classList.toggle('on', !!S.agent.on);
  }
  function toggleAgent() {
    S.agent.on = !S.agent.on;
    saveSettings({agent: S.agent.on});
    if (!S.agent.on) { S.agent.running = false; S.agent.stopped = true; }
    renderAgentToggle();
    toast(S.agent.on ? 'Agent mode ON — the model can use files, shell and downloads' : 'Agent mode OFF');
  }
  function toolsActive() { return !!S.agent.on; }
  // Agent mode should only use tools for real tasks. Greetings and casual
  // chat must get a normal answer instead of a file/shell loop. Task words
  // include all UI languages so non-English requests still trigger tools.
  const AGENT_TASK_WORDS = /(file|folder|dir|list|read|open|write|edit|create|delete|remove|move|rename|run|execute|shell|terminal|command|download|upload|install|git|commit|push|pull|build|compile|test|debug|fix|code|script|project|workspace|model|models|gguf|litert|search|find|scan|inspect|zip|extract|copy|make|app|website|server|mod|plugin|pack|world|minecraft|component|function|refactor|archivo|carpeta|directorio|lista|listar|leer|lee|abrir|abre|escribir|escribe|crear|crea|borrar|borra|eliminar|elimina|mover|mueve|renombrar|renombra|ejecutar|ejecuta|comando|descargar|descarga|subir|sube|instalar|instala|proyecto|c[oó]digo|modelo|buscar|busca|encontrar|encuentra|revisar|revisa|inspecciona|comprimir|extraer|extrae|copiar|copia|hacer|haz|sitio|p[aá]gina|servidor|arquivo|pasta|diret[oó]rio|leia|ler|abra|escrever|escreva|crie|criar|apagar|apague|excluir|exclua|mover|mova|renomear|renomeie|executar|execute|baixar|baixe|enviar|envie|instale|projeto|procure|procurar|busque|verifique|extraia|copie|fa[cç]a|fichier|dossier|r[eé]pertoire|liste|lister|lire|lis|ouvrir|ouvre|[eé]crire|[eé]cris|cr[eé]er|cr[eé]e|supprimer|supprime|d[eé]placer|d[eé]place|renommer|renomme|ex[eé]cuter|ex[eé]cute|commande|t[eé]l[eé]charger|t[eé]l[eé]charge|t[eé]l[eé]verser|installer|installe|projet|mod[eè]le|chercher|cherche|trouver|trouve|v[eé]rifier|v[eé]rifie|extraire|extrais|copier|copie|fais|faire|site|serveur|datei|ordner|verzeichnis|auflisten|lies|lesen|[oö]ffnen|[oö]ffne|schreib|schreiben|erstelle|erstellen|l[oö]sche|l[oö]schen|entferne|verschiebe|umbenennen|benenne|ausf[uü]hren|f[uü]hre|befehl|herunterladen|hochladen|installiere|projekt|modell|suche|suchen|finde|finden|pr[uü]fe|pr[uü]fen|entpacke|entpacken|kopiere|kopieren|mach|machen|seite|website|cartella|elenco|leggi|apri|scrivi|elimina|cancella|sposta|rinomina|esegui|scarica|carica|installa|progetto|codice|modello|cerca|trova|controlla|estrai|copia|fai|sito|pagina|dosya|klas[oö]r|dizin|listele|oku|a[cç]|yaz|olu[sş]tur|sil|kald[iı]r|ta[sş][iı]|yeniden adland[iı]r|adland[iı]r|[cç]al[iı][sş]t[iı]r|komut|indir|y[uü]kle|kur|proje|kod|model|ara|bul|kontrol|[cç][iı]kar|kopyala|yap|sunucu|berkas|daftar|tampilkan|baca|buka|tulis|buat|hapus|pindah|ganti nama|jalankan|perintah|unduh|unggah|pasang|instal|proyek|kode|cari|temukan|periksa|ekstrak|salin|lakukan|situs|t[eệ]p|t[aậ]p tin|th[uư] m[uụ]c|danh s[aá]ch|[dđ][oọ]c|m[oở]|vi[eế]t|t[aạ]o|x[oó]a|di chuy[eể]n|[dđ][oổ]i t[eê]n|ch[aạ]y|l[eệ]nh|t[aả]i xu[oố]ng|t[aả]i l[eê]n|c[aà]i [dđ][aặ]t|d[uự] [aá]n|m[aã]|m[oô] h[iì]nh|t[iì]m|ki[eể]m tra|gi[aả]i n[eé]n|sao ch[eé]p|l[aà]m|trang|m[aá]y ch[uủ]|файл|папк|каталог|список|перечисл|покаж|прочит|открой|запис|созда|удал|переме|переимен|запуст|выполн|команд|скача|загруз|установ|проект|модел|поиск|найди|провер|распаку|скопир|сдела|сайт|сервер|plik|katalog|wylistuj|poka[zż]|odczytaj|czytaj|otw[oó]rz|zapisz|utw[oó]rz|usu[nń]|przenie[sś]|zmie[nń] nazw[eę]|uruchom|polecenie|komenda|pobierz|wgraj|zainstaluj|projekt|kod|model|szukaj|znajd[zź]|sprawd[zź]|wypakuj|skopiuj|zr[oó]b|strona|serwer|फ़ाइल|फाइल|फ़ोल्डर|फोल्डर|सूची|सूचीबद|दिखाओ|पढ़|पढ|खोलो|लिखो|लिख|बनाओ|बना|हटाओ|मिटाओ|नाम बदलो|चलाओ|चला|कमांड|आदेश|डाउनलोड|अपलोड|इंस्टॉल|प्रोजेक्ट|कोड|मॉडल|खोज|ढूंढ|जांच|जाँच|निकालो|कॉपी|करो|वेबसाइट|सर्वर|ফাইল|ফোল্ডার|ডিরেক্টরি|তালিকা|দেখাও|দেখ|পড়|খোলো|লেখো|লেখ|তৈরি|বানাও|বানা|মুছো|মুছে|সরাও|নাম বদল|চালাও|চালা|কমান্ড|নির্দেশ|ডাউনলোড|আপলোড|ইনস্টল|প্রজেক্ট|কোড|মডেল|খুঁজ|খোঁজ|যাচাই|বের করো|কপি|করো|ওয়েবসাইট|সার্ভার|ملف|مجلد|دليل|قائمة|اعرض|اقرأ|افتح|اكتب|أنشئ|انشئ|احذف|انقل|أعد تسمية|شغل|أمر|نزل|حمل|رفع|ثبت|مشروع|كود|نموذج|ابحث|تحقق|استخرج|انسخ|افعل|موقع|خادم|فائل|فولڈر|ڈائریکٹری|فہرست|دکھاؤ|دکھائیں|پڑھو|پڑھیں|کھولو|کھولیں|لکھو|لکھیں|بناؤ|بنائیں|ہٹاؤ|حذف|منتقل|نام بدلیں|چلائیں|کمانڈ|حکم|ڈاؤن لوڈ|اپ لوڈ|انسٹال|پروجیکٹ|کوڈ|ماڈل|تلاش|ڈھونڈو|چیک|نکالو|کاپی|کرو|ویب سائٹ|سرور|فایل|پوشه|پوشہ|دایرکتوری|فهرست|لیست|نمایش|نشان|بخوان|باز کن|بنویس|بساز|حذف|پاک|انتقال|تغییر نام|اجرا|دستور|فرمان|دانلود|بارگذاری|نصب|پروژه|کد|مدل|جستجو|پیدا|بررسی|استخراج|کپی|انجام|وب سایت|سایت|سرور|文件|文件夹|目录|列表|列出|显示|读取|打开|写入|创建|新建|删除|移除|移动|重命名|运行|执行|命令|下载|上传|安装|项目|代码|模型|搜索|查找|检查|解压|复制|网站|服务器|ファイル|フォルダ|ディレクトリ|一覧|リスト|表示|読んで|読み|開いて|開く|書いて|書き|作成|作って|削除|消して|移動|名前を変更|実行|コマンド|ダウンロード|アップロード|インストール|プロジェクト|コード|モデル|検索|探して|確認|解凍|コピー|ウェブサイト|サーバー|파일|폴더|디렉터리|목록|나열|보여|읽어|읽기|열어|열기|작성|만들어|생성|삭제|지워|이동|이름 변경|실행|명령|다운로드|업로드|설치|프로젝트|코드|모델|검색|찾아|확인|압축 해제|복사|웹사이트|서버|ไฟล์|โฟลเดอร์|รายการ|แสดง|อ่าน|เปิด|เขียน|สร้าง|ลบ|ย้าย|เปลี่ยนชื่อ|รัน|เรียกใช้|คำสั่ง|ดาวน์โหลด|อัปโหลด|ติดตั้ง|โปรเจกต์|โค้ด|โมเดล|ค้นหา|ตรวจสอบ|แตกไฟล์|คัดลอก|ทำ|เว็บไซต์|เซิร์ฟเวอร์)/i;
  const AGENT_GREETING_WORDS = ['hi','hello','hey','yo','hola','buenas','bonjour','salut','hallo','ciao','olá','ola','oi','привет','здравствуйте','नमस्ते','नमस्कार','হ্যালো','হাই','নমস্কার','سلام','درود','ہیلو','مرحبا','أهلا','اهلا','你好','您好','こんにちは','こんばんは','안녕','안녕하세요','merhaba','selam','chào','สวัสดี','cześć','siema','thanks','thank','gracias','merci','danke','obrigado','obrigada','спасибо','благодарю','धन्यवाद','শুক্রিয়া','ধন্যবাদ','شكرا','شکرا','متشکرم','谢谢','多谢','ありがとう','감사합니다','고마워','teşekkürler','teşekkür','cảm ơn','ขอบคุณ','dziękuję'];
  function agentNeedsTools(text) {
    const t = String(text || '').trim();
    if (!t) return false;
    if (AGENT_TASK_WORDS.test(t)) return true;
    const lower = t.toLowerCase();
    for (let i = 0; i < AGENT_GREETING_WORDS.length; i++) {
      if (lower.startsWith(AGENT_GREETING_WORDS[i])) return false;
    }
    // Short greetings and casual questions are answered directly.
    if (lower.length <= 24) return false;
    // Longer general questions still don't need tools unless they mention a task.
    if (/[?？؟]\s*$/.test(t)) return false;
    return !/^(what|why|how|who|when|where|which|can you explain|tell me|explain|define|what's|whats)\b/i.test(t);
  }

  function agentManual() {
    const ws = S.settings.workspace || '/storage/emulated/0/VenomStudio';
    const term = S.linux.mode === 'linux'
      ? 'Termux bash (pkg, apt, curl, python3 may be available)'
      : 'Android shell (/system/bin/sh only; for pkg/curl/python the user must switch the Terminal tab to Linux mode first)';
    return 'YOU ARE THE VENOMSTUDIO AGENT: a coding assistant running OFFLINE on the user\'s phone, with tools.\n'
      + 'RULES:\n'
      + '- Use a tool ONLY when the user asks you to inspect, read, write, run or download something. For greetings, thanks, casual chat or questions you can answer from knowledge, reply directly with NO tool block.\n'
      + '- Never inspect or read model files (.gguf, .litertlm), the models folder, or your own configuration unless the user explicitly asks about them.\n'
      + '- Reply with AT MOST ONE tool call. Format it EXACTLY as one fenced block:\n'
      + '```tool\n{"tool":"shell","command":"ls -la","cwd":"' + ws + '"}\n```\n'
      + '- Tools: shell{command,cwd?} | listDir{path} | readFile{path} | writeFile{path,content} | download{url,name,kind?}\n'
      + '- In Termux mode cwd is ignored (commands start in the Termux home folder): prefix with cd <folder> && <command>, e.g. "cd /storage/emulated/0/VenomStudio && ls".\n'
      + '- After each tool result, continue the task OR finish with a plain-text answer and NO tool block.\n'
      + '- If a tool returns "File not found" or another error, do NOT retry the same path. Try a different path at most once, then explain the problem and ask the user.\n'
      + '- Keep all files inside the workspace unless the user says otherwise.\n'
      + '- NEVER delete the user\'s model files or chats.\n'
      + '- Be brief. One clear step at a time.\n'
      + 'WORKSPACE: ' + ws + '\n'
      + 'Models live in ' + ws + '/models/GGUF and ' + ws + '/models/LiteRT-LM. Chats live in ' + ws + '/Chat. Projects live in the workspace; if a project has build.sh, run it with the shell tool to build.\n'
      + 'TERMINAL: ' + term;
  }

  function parseToolCall(content) {
    const s = String(content || '');
    const fence = s.indexOf('```tool');
    if (fence !== -1) {
      const start = s.indexOf('\n', fence);
      const end = s.indexOf('```', start + 1);
      const body = (start === -1 ? s.slice(fence + 7) : s.slice(start + 1, end === -1 ? undefined : end)).trim();
      try { const o = JSON.parse(body); if (o && typeof o.tool === 'string') return {call: o, textBefore: s.slice(0, fence).trim()}; }
      catch (e) { return {call: null, invalid: true, textBefore: s.slice(0, fence).trim()}; }
      return {call: null, invalid: true, textBefore: s.slice(0, fence).trim()};
    }
    const a = s.indexOf('{'), b = s.lastIndexOf('}');
    if (a !== -1 && b > a && s.slice(a, b + 1).includes('"tool"')) {
      try { const o = JSON.parse(s.slice(a, b + 1)); if (o && typeof o.tool === 'string') return {call: o, textBefore: s.slice(0, a).trim()}; } catch (e) {}
    }
    return {call: null};
  }
  function agentToolLabel(c) {
    if (!c) return 'tool';
    if (c.tool === 'shell') return 'shell: ' + String(c.command || '').slice(0, 80);
    if (c.tool === 'readFile' || c.tool === 'listDir') return c.tool + ': ' + String(c.path || '');
    if (c.tool === 'writeFile') return 'writeFile: ' + String(c.path || '');
    if (c.tool === 'download') return 'download: ' + String(c.name || c.url || '');
    return c.tool;
  }
  function agentExecAsync(command, cwd) {
    return new Promise((resolve) => {
      const id = 'ag' + Date.now() + '_' + Math.floor(Math.random() * 99999);
      S._agentPending[id] = resolve;
      call('agentExec', command, cwd || S.settings.workspace || '', id);
      setTimeout(() => {
        if (S._agentPending[id]) { delete S._agentPending[id]; resolve({output: '', code: -1, timedOut: true, error: 'local timeout'}); }
      }, 135000);
    });
  }
  async function runAgentTool(c) {
    const tool = c && c.tool;
    try {
      if (tool === 'shell') {
        const cmd = String(c.command || '');
        if (!cmd.trim()) return 'ERROR: empty shell command.';
        if (!confirm('Agent wants to run a shell command:\n\n' + cmd + '\n\nAllow?')) return 'USER DENIED this shell command. Do not retry it; ask the user or choose another approach.';
        const r = await agentExecAsync(cmd, String(c.cwd || ''));
        return 'exit code: ' + (r.code != null ? r.code : '?') + (r.timedOut ? ' (timed out)' : '') + (r.error ? '\nerror: ' + r.error : '') + '\noutput:\n' + String(r.output || '').slice(-6000);
      }
      if (tool === 'listDir') {
        const r = jcall('listDir', String(c.path || S.settings.workspace || '/storage/emulated/0/VenomStudio')) || {};
        if (r.error) return 'ERROR: ' + r.error;
        const lines = (r.entries || []).map(f2 => (f2.dir ? '[dir] ' : '[file] ') + f2.name + (f2.dir ? '' : ' (' + (f2.sizeText || fmtBytes(f2.size)) + ')'));
        return lines.length ? lines.join('\n') : '(empty folder)';
      }
      if (tool === 'readFile') {
        const r = jcall('readFile', String(c.path || '')) || {};
        if (r.error) return 'ERROR: ' + r.error;
        return String(r.content || '').slice(0, 12000);
      }
      if (tool === 'writeFile') {
        const p = String(c.path || ''), content = String(c.content || '');
        if (!p) return 'ERROR: writeFile needs a path.';
        if (!confirm('Agent wants to write a file:\n\n' + p + '\n(' + content.length + ' characters)\n\nAllow?')) return 'USER DENIED this file write. Do not retry it; ask the user.';
        const r = jcall('writeFile', p, content) || {};
        return r.error ? 'ERROR: ' + r.error : 'wrote ' + (r.size != null ? r.size + ' bytes' : '') + ' to ' + (r.path || p);
      }
      if (tool === 'download') {
        const url = String(c.url || ''), name = String(c.name || '');
        if (!url || !name) return 'ERROR: download needs url and name.';
        if (!confirm('Agent wants to download a file:\n\n' + name + '\n' + url + '\n\nAllow?')) return 'USER DENIED this download. Do not retry it; ask the user.';
        call('startDownload', url, name, String(c.kind || ''));
        return 'download started for ' + name + ' (watch the downloads panel; it will appear in Models when done)';
      }
      return 'ERROR: unknown tool "' + tool + '". Valid tools: shell, listDir, readFile, writeFile, download.';
    } catch (e) {
      return 'ERROR running tool: ' + (e && e.message ? e.message : e);
    }
  }
  function agentMaybeContinue() {
    if (!toolsActive() || !S.agent.running || S.agent.stopped) { S.agent.running = false; return false; }
    const last = S.messages[S.messages.length - 1];
    if (!last || last.role !== 'assistant' || !last.content) { S.agent.running = false; return false; }
    const parsed = parseToolCall(last.content);
    if (!parsed.call && !parsed.invalid) { S.agent.running = false; return false; }
    if (S.agent.steps >= AGENT_MAX_STEPS) {
      last.content += '\n\n(Agent stopped: step limit reached. Tap send with a new message to continue.)';
      S.agent.running = false;
      return false;
    }
    S.agent.steps++;
    const label = parsed.invalid ? 'tool call (invalid JSON)' : agentToolLabel(parsed.call);
    last.content = (parsed.textBefore ? parsed.textBefore + '\n\n' : '') + '🔧 **' + label + '** (step ' + S.agent.steps + '/' + AGENT_MAX_STEPS + ')';
    saveChat(); renderChat();
    const done = (resultText) => {
      if (S.agent.stopped || !toolsActive()) { S.agent.running = false; return; }
      S.messages.push({role: 'user', content: '[Tool result]\n' + resultText, ts: now()});
      S.messages.push({role: 'assistant', content: '', ts: now(), streaming: true});
      saveChat(); renderChat(); setGenerating(true);
      sendToModel();
    };
    if (parsed.invalid || !parsed.call) {
      done('ERROR: your last reply had a tool block that was not valid JSON. Reply again with EXACTLY one block like:\n```tool\n{"tool":"listDir","path":"/storage/emulated/0/VenomStudio"}\n```');
    } else {
      runAgentTool(parsed.call).then(done);
    }
    return true;
  }

  function finishChat(stats) {
    const last = S.messages[S.messages.length-1];
    if (last && last.role === 'assistant') { last.streaming = false; last.stats = stats || last.stats; }
    setGenerating(false);
    if (stats) renderStats(stats);
    if (agentMaybeContinue()) return;
    saveChat(); renderChat();
    if (S.settings.speakReplies && last && last.content && last.content.trim()) call('speak', last.content);
  }

  function renderStats(stats) {
    const box = $('#chatStats');
    box.classList.remove('hidden');
    box.innerHTML = `<span><strong>${Number(stats.tokPerSec||0).toFixed(1)}</strong> tok/s</span>
      <span><strong>${stats.tokens||0}</strong> tokens</span>
      <span><strong>${stats.ttftMs||0}</strong> ms to first token</span>
      <span><strong>${((stats.totalMs||0)/1000).toFixed(1)}s</strong> total</span>
      <span>${esc(stats.model || S.server.name || '')}</span>`;
  }
  // ---------- markdown / code blocks ----------
  function escapeHtml(s){ return esc(s); }
  function renderMarkdown(src) {
    if (!src) return '';
    // code fences
    let out = '';
    let i = 0;
    const s = String(src).replace(/\r\n/g,'\n');
    while (i < s.length) {
      const fence = s.indexOf('```', i);
      if (fence === -1) { out += renderInlineMd(s.slice(i)); break; }
      out += renderInlineMd(s.slice(i, fence));
      let j = fence + 3;
      let lang = '';
      while (j < s.length && s[j] !== '\n') { lang += s[j]; j++; }
      if (j < s.length) j++;
      const end = s.indexOf('```', j);
      const code = end === -1 ? s.slice(j) : s.slice(j, end);
      out += renderCodeBlock(code, lang.trim());
      i = end === -1 ? s.length : end + 3;
      if (i < s.length && s[i] === '\n') i++;
    }
    return out;
  }
  function renderInlineMd(text) {
    // split into paragraphs/lines
    const lines = text.split('\n');
    let html = '';
    let inList = false;
    for (let idx=0; idx<lines.length; idx++) {
      let line = lines[idx];
      if (/^\s*[-*]\s+/.test(line)) {
        if (!inList) { html += '<ul>'; inList = true; }
        html += '<li>' + inlineFmt(line.replace(/^\s*[-*]\s+/,'')) + '</li>';
        continue;
      } else if (inList) { html += '</ul>'; inList = false; }
      if (/^\s*$/.test(line)) { html += ''; continue; }
      if (/^###\s+/.test(line)) { html += '<p><strong>' + inlineFmt(line.replace(/^###\s+/,'')) + '</strong></p>'; continue; }
      if (/^##\s+/.test(line)) { html += '<p><strong>' + inlineFmt(line.replace(/^##\s+/,'')) + '</strong></p>'; continue; }
      if (/^#\s+/.test(line)) { html += '<p><strong>' + inlineFmt(line.replace(/^#\s+/,'')) + '</strong></p>'; continue; }
      html += '<p>' + inlineFmt(line) + '</p>';
    }
    if (inList) html += '</ul>';
    return html;
  }
  function inlineFmt(s) {
    s = esc(s);
    s = s.replace(/`([^`]+)`/g, '<code class="inline">$1</code>');
    s = s.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>');
    s = s.replace(/\*([^*\n]+)\*/g, '<em>$1</em>');
    return s;
  }
  function renderCodeBlock(code, lang) {
    const id = 'cb_' + Math.random().toString(36).slice(2);
    const encoded = encodeURIComponent(code);
    const langLabel = esc(lang || 'code');
    const canApply = !!activeTab()?.path;
    return `<div class="code-block" data-codeid="${id}">
      <div class="code-head"><span>${langLabel}</span><div class="code-actions">
        <button data-copycode="${encoded}">Copy</button>
        ${canApply?`<button data-apply="${encoded}">Apply</button>`:''}
      </div></div>
      <pre class="code"><code>${esc(code)}</code></pre>
    </div>`;
  }
  function copyText(text) {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(()=>toast('Copied')).catch(()=>fallbackCopy(text));
    } else fallbackCopy(text);
  }
  function fallbackCopy(text) {
    const ta = document.createElement('textarea'); ta.value=text; ta.style.position='fixed'; ta.style.opacity='0'; document.body.appendChild(ta); ta.select();
    try { document.execCommand('copy'); toast('Copied'); } catch { toast('Copy failed'); }
    ta.remove();
  }

  // ---------- apply / diff ----------
  function applyCodeBlock(encoded) {
    const code = decodeURIComponent(encoded || '');
    const tab = activeTab();
    if (!tab) { toast('Open a file in the editor first'); go('editor'); return; }
    const old = tab.content || '';
    if (old === code) { toast('No changes to apply'); return; }
    showDiffModal(tab.path, old, code, (accepted) => {
      if (!accepted) return;
      tab.content = code; tab.dirty = true; tab.lang = langOf(tab.path);
      renderTabs(); renderEditor(); go('editor');
      toast('Applied to editor — review then Save');
    });
  }
  function showDiffModal(path, oldText, newText, cb) {
    const diff = makeDiff(oldText, newText);
    let rows = '';
    let adds=0,dels=0;
    for (const d of diff) {
      if (d.t==='add') adds++; if (d.t==='del') dels++;
      const cls = d.t==='add'?'add':d.t==='del'?'del':'ctx';
      const sign = d.t==='add'?'+':d.t==='del'?'-':' ';
      rows += `<div class="diff-row ${cls}"><span>${sign}</span><span>${esc(d.s)}</span></div>`;
      if (rows.length > 120000) { rows += `<div class="diff-row ctx"><span> </span><span>… diff truncated …</span></div>`; break; }
    }
    showModal(`<h3>Review changes</h3>
      <p><b>${esc(basename(path))}</b> · <span style="color:#7ee39a">+${adds}</span> <span style="color:#ff9a9a">-${dels}</span></p>
      <div class="diff-wrap" style="max-height:50vh;overflow:auto">${rows || '<div class="diff-row ctx"><span> </span><span>No visible diff</span></div>'}</div>
      <div class="row">
        <button class="ghost-btn" id="diffReject">Reject</button>
        <button class="primary-btn" id="diffApprove">Approve & Apply</button>
      </div>`);
    $('#diffReject').onclick = () => { closeModal(); cb(false); };
    $('#diffApprove').onclick = () => { closeModal(); cb(true); };
  }
  function makeDiff(oldText, newText) {
    const a = String(oldText).split('\n');
    const b = String(newText).split('\n');
    // simple LCS diff, limited for mobile
    const max = 400;
    if (a.length > max || b.length > max) {
      // fallback: show removed then added
      const out=[]; a.forEach(l=>out.push({t:'del',s:l})); b.forEach(l=>out.push({t:'add',s:l})); return out;
    }
    const n=a.length,m=b.length;
    const dp = Array(n+1).fill(0).map(()=>Array(m+1).fill(0));
    for(let i=n-1;i>=0;i--) for(let j=m-1;j>=0;j--) dp[i][j]=a[i]===b[j]?dp[i+1][j+1]+1:Math.max(dp[i+1][j],dp[i][j+1]);
    const out=[]; let i=0,j=0;
    while(i<n && j<m){
      if(a[i]===b[j]){ out.push({t:'ctx',s:a[i]}); i++; j++; }
      else if(dp[i+1][j]>=dp[i][j+1]){ out.push({t:'del',s:a[i++]}); }
      else { out.push({t:'add',s:b[j++]}); }
    }
    while(i<n) out.push({t:'del',s:a[i++]});
    while(j<m) out.push({t:'add',s:b[j++]});
    // collapse long context
    const compact=[]; let ctxRun=[];
    const flushCtx=()=>{
      if(ctxRun.length<=6){ compact.push(...ctxRun); }
      else { compact.push(...ctxRun.slice(0,2)); compact.push({t:'ctx',s:'…'}); compact.push(...ctxRun.slice(-2)); }
      ctxRun=[];
    };
    for(const d of out){ if(d.t==='ctx') ctxRun.push(d); else { flushCtx(); compact.push(d); } }
    flushCtx();
    return compact;
  }
  // ---------- editor / files ----------
  function langOf(name) {
    const e = (name||'').split('.').pop().toLowerCase();
    const map = {js:'javascript',mjs:'javascript',cjs:'javascript',ts:'typescript',jsx:'jsx',tsx:'tsx',py:'python',java:'java',kt:'kotlin',html:'html',htm:'html',css:'css',scss:'scss',json:'json',md:'markdown',sh:'bash',bash:'bash',zsh:'bash',c:'c',h:'cpp',cpp:'cpp',cc:'cpp',hpp:'cpp',go:'go',rs:'rust',rb:'ruby',php:'php',sql:'sql',xml:'xml',svg:'xml',yml:'yaml',yaml:'yaml',toml:'ini',ini:'ini',gradle:'groovy',dart:'dart',swift:'swift',lua:'lua'};
    return map[e] || 'plaintext';
  }

  function activeTab() { return S.tabs.find(t=>t.path===S.activeTab) || S.tabs[0] || null; }
  function openFile(path) {
    if (!path) return;
    const existing = S.tabs.find(t=>t.path===path);
    if (existing) { S.activeTab = path; renderTabs(); renderEditor(); go('editor'); return; }
    const r = jcall('readFile', path);
    if (!r || r.error) { toast(r && r.error ? r.error : 'Could not open file'); return; }
    const tab = {path:r.path, name:r.name||basename(r.path), content:r.content||'', saved:r.content||'', lang:r.lang||langOf(r.path), dirty:false};
    S.tabs.push(tab);
    S.activeTab = tab.path;
    renderTabs(); renderEditor(); go('editor');
  }
  function renderTabs() {
    const box = $('#editorTabs');
    box.innerHTML = S.tabs.map(t=>`<div class="tab ${t.path===S.activeTab?'active':''}" data-tab="${esc(t.path)}"><span class="name">${esc(t.name)}${t.dirty?' •':''}</span><span class="close" data-closetab="${esc(t.path)}">×</span></div>`).join('');
    box.querySelectorAll('[data-tab]').forEach(el=>el.onclick=(e)=>{ if(e.target.dataset.closetab) return; S.activeTab=el.dataset.tab; renderTabs(); renderEditor(); });
    box.querySelectorAll('[data-closetab]').forEach(el=>el.onclick=(e)=>{ e.stopPropagation(); closeTab(el.dataset.closetab); });
  }
  function closeTab(path) {
    const i = S.tabs.findIndex(t=>t.path===path); if (i<0) return;
    const t = S.tabs[i];
    if (t.dirty && !confirm(`Discard unsaved changes in ${t.name}?`)) return;
    S.tabs.splice(i,1);
    if (S.activeTab===path) S.activeTab = S.tabs[Math.max(0,i-1)]?.path || '';
    renderTabs(); renderEditor();
  }
  function renderEditor() {
    const tab = activeTab();
    $('#editorCrumb').textContent = tab ? tab.path : 'No file';
    $('#editorEmpty').classList.toggle('hidden', !!tab);
    $('#codeWrap').classList.toggle('hidden', !tab);
    if (!tab) { $('#editorStatus').innerHTML='<span>No file</span><span></span><span></span>'; return; }
    $('#editorLang').textContent = tab.lang || 'plaintext';
    $('#editorDirty').textContent = tab.dirty ? 'unsaved' : 'saved';
    const input = $('#codeInput');
    if (input.dataset.path !== tab.path) {
      input.dataset.path = tab.path;
      input.value = tab.content || '';
      syncEditor();
    } else if (input.value !== tab.content && document.activeElement !== input) {
      input.value = tab.content || ''; syncEditor();
    } else {
      syncEditor();
    }
  }

  function syncEditor() {
    const tab = activeTab(); if (!tab) return;
    const input = $('#codeInput');
    const val = input.value;
    $('#highlight').innerHTML = highlightCode(val, tab.lang);
    const lines = val.split('\n').length;
    let g=''; for(let i=1;i<=lines;i++) g += `<div>${i}</div>`;
    $('#gutter').innerHTML = g;
    // size textarea to content so viewport scrolls naturally
    $('#highlight').style.minHeight = '100%';
    const h = Math.max(input.scrollHeight, $('#codeViewport').clientHeight);
    input.style.height = h + 'px';
    $('#highlight').style.height = h + 'px';
    updateCursorStatus();
  }
  function updateCursorStatus() {
    const tab = activeTab(); if (!tab) return;
    const input = $('#codeInput');
    const pos = input.selectionStart || 0;
    const before = input.value.slice(0,pos).split('\n');
    const ln = before.length, col = before[before.length-1].length + 1;
    $('#editorStatus').innerHTML = `<span>Ln ${ln}, Col ${col}</span><span>${esc(tab.lang||'plaintext')}</span><span>${tab.dirty?'● unsaved':'saved'}</span>`;
  }
  function bindEditorInput() {
    const input = $('#codeInput');
    input.addEventListener('input', () => {
      const tab = activeTab(); if (!tab) return;
      tab.content = input.value;
      tab.dirty = tab.content !== tab.saved;
      syncEditor();
      if (S.settings.liveReload) schedulePreviewReload();
    });
    input.addEventListener('scroll', () => { $('#gutter').scrollTop = input.scrollTop; });
    $('#codeViewport').addEventListener('scroll', () => { $('#gutter').scrollTop = $('#codeViewport').scrollTop; });
    input.addEventListener('keyup', updateCursorStatus);
    input.addEventListener('click', updateCursorStatus);
    input.addEventListener('keydown', (e) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase()==='s') { e.preventDefault(); saveActiveFile(); }
      if (e.key === 'Tab') {
        e.preventDefault();
        const start=input.selectionStart, end=input.selectionEnd;
        const spaces=' '.repeat(Number(S.settings.tabSize)||4);
        input.value = input.value.substring(0,start) + spaces + input.value.substring(end);
        input.selectionStart = input.selectionEnd = start + spaces.length;
        input.dispatchEvent(new Event('input'));
      }
    });
  }

  function saveActiveFile() {
    const tab = activeTab(); if (!tab) { toast('No file to save'); return; }
    const r = jcall('writeFile', tab.path, tab.content);
    if (r && r.ok) { tab.saved = tab.content; tab.dirty=false; renderTabs(); renderEditor(); toast('Saved ' + tab.name); refreshTree(); refreshFiles(); }
    else toast((r && r.error) || 'Save failed');
  }
  function runActiveFile() {
    const tab = activeTab(); if (!tab) { toast('Open a file first'); return; }
    const p = tab.path; const lang = tab.lang;
    let cmd = '';
    if (lang==='python') cmd = `python3 ${shq(p)}`;
    else if (lang==='javascript') cmd = `node ${shq(p)}`;
    else if (lang==='bash') cmd = `sh ${shq(p)}`;
    else if (lang==='html') { previewActiveFile(); return; }
    else { toast('No runner for ' + lang + '. Use Terminal.'); go('terminal'); return; }
    go('terminal'); queueTermCommand(cmd);
  }
  function shq(s){ return "'" + String(s).replace(/'/g,"'\\''") + "'"; }
  function previewActiveFile() {
    const tab = activeTab(); if (!tab) { toast('Open an HTML file first'); return; }
    if (!/\.html?$/i.test(tab.path)) { toast('Preview works for HTML files'); return; }
    if (tab.dirty) saveActiveFile();
    S.previewPath = tab.path;
    $('#previewPath').value = tab.path;
    go('preview');
    loadPreview(tab.path, true);
  }

  function highlightCode(code, lang) {
    code = esc(code || '');
    if (!code) return '\n';
    // simple tokeniser
    const placeholders=[];
    const ph = (html)=>{ placeholders.push(html); return `\u0000${placeholders.length-1}\u0000`; };
    // comments / strings
    if (lang !== 'plaintext' && lang !== 'markdown') {
      code = code.replace(/(\/\*[\s\S]*?\*\/|\/\/[^\n]*|#[^\n]*)/g, m=>ph(`<span class="tok-c">${m}</span>`));
      code = code.replace(/("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|`(?:\\.|[^`\\])*`)/g, m=>ph(`<span class="tok-s">${m}</span>`));
    }
    // numbers
    code = code.replace(/\b(0x[\da-fA-F]+|\d+\.?\d*)\b/g, '<span class="tok-n">$1</span>');
    // keywords
    const kw = {
      common:'if|else|for|while|return|break|continue|switch|case|default|try|catch|finally|throw|new|class|extends|import|from|export|const|let|var|function|async|await|yield|in|of|and|or|not|is|def|lambda|with|as|pass|raise|True|False|None|null|undefined|true|false|void|int|float|double|char|long|short|public|private|protected|static|final|package|interface|implements|this|super|self|elif|do|then|end|begin|select|where|insert|update|delete|create|drop|alter',
      html:'html|head|body|div|span|script|style|link|meta|title|section|main|header|footer|nav|form|input|button|label|img|a|p|h1|h2|h3|h4|ul|li|ol|table|tr|td|th|pre|code'
    };
    const words = (kw.common).split('|');
    const re = new RegExp('\\b(' + words.join('|') + ')\\b','g');
    code = code.replace(re, '<span class="tok-k">$1</span>');
    // restore
    code = code.replace(/\u0000(\d+)\u0000/g, (_,n)=>placeholders[+n]);
    return code + '\n';
  }
  function renderFiles() { return refreshFiles(); }
  function refreshFiles() {
    const root = S.filePath || S.settings.workspace || '/storage/emulated/0/VenomStudio';
    const r = jcall('listDir', root);
    if (!r || r.error) { $('#filesList').innerHTML = `<div class="empty-models"><h3>Can’t open folder</h3><p>${esc(r?.error||'Unknown error')}</p></div>`; return; }
    S.filePath = r.path;
    $('#filesCrumb').textContent = r.path;
    const entries = r.entries || [];
    $('#filesList').innerHTML = entries.map(e => fileRow(e)).join('') || `<div class="empty-models"><h3>Empty folder</h3><p>Create a file or folder to get started.</p></div>`;
    bindFileRows($('#filesList'), false);
  }
  function fileRow(e) {
    const icon = e.dir ? 'folder' : 'file';
    return `<div class="file-row ${e.dir?'dir':''}" data-path="${esc(e.path)}" data-dir="${e.dir?'1':'0'}">
      <div class="icon"><svg class="ico"><use href="#i-${icon}"/></svg></div>
      <div class="name">${esc(e.name)}</div>
      <div class="right"><span class="meta">${esc(e.dir?'':(e.sizeText||''))}</span>
        <button class="mini-btn" data-delpath="${esc(e.path)}" title="Delete"><svg class="ico"><use href="#i-trash"/></svg></button>
      </div>
    </div>`;
  }
  function bindFileRows(root, treeMode) {
    root.querySelectorAll('[data-path]').forEach(row => {
      row.onclick = (e) => {
        if (e.target.closest('[data-delpath]')) return;
        const p = row.dataset.path; const isDir = row.dataset.dir==='1';
        if (isDir) { if (treeMode) { S.treePath=p; refreshTree(); } else { S.filePath=p; refreshFiles(); } }
        else if (!treeMode && S.attachFromFile) { S.attachFromFile=false; call('attachFilePath', p); toast('Attaching ' + basename(p)); }
        else if (!treeMode && S.mcAttachFromFile) { S.mcAttachFromFile=false; call('attachFilePath', p); toast('Attaching to Minecraft chat: ' + basename(p)); }
        else openFile(p);
      };
    });
    root.querySelectorAll('[data-delpath]').forEach(btn => btn.onclick = (e) => {
      e.stopPropagation();
      const p = btn.dataset.delpath;
      confirmModal('Delete?', `Delete ${basename(p)}?`, () => { jcall('deletePath', p); refreshFiles(); refreshTree(); });
    });
  }

  function renderTree() { return refreshTree(); }
  function refreshTree() {
    const root = S.treePath || S.settings.workspace || '/storage/emulated/0/VenomStudio';
    const r = jcall('listDir', root);
    if (!r || r.error) { $('#fileTree').innerHTML = `<div class="tiny" style="padding:10px">${esc(r?.error||'Cannot open folder')}</div>`; return; }
    S.treePath = r.path;
    $('#treeRootLabel').textContent = basename(r.path) || r.path;
    const entries = (r.entries||[]).slice(0,200);
    const up = parentDir(r.path);
    let html = '';
    if (up && up !== r.path) html += `<div class="tree-item dir" data-path="${esc(up)}" data-dir="1"><svg class="ico"><use href="#i-folder"/></svg><span class="name">..</span></div>`;
    html += entries.map(e => `<div class="tree-item ${e.dir?'dir':'file'} ${S.activeTab===e.path?'active':''}" data-path="${esc(e.path)}" data-dir="${e.dir?'1':'0'}">
      <svg class="ico"><use href="#i-${e.dir?'folder':'file'}"/></svg><span class="name">${esc(e.name)}</span>
    </div>`).join('');
    $('#fileTree').innerHTML = html || `<div class="tiny" style="padding:10px">Empty folder</div>`;
    bindFileRows($('#fileTree'), true);
  }
  function newFileIn(dir) {
    promptModal('New file', 'Create a new file in: ' + dir, 'untitled.txt', (name) => {
      if (!name) return;
      const p = joinPath(dir, name.trim());
      const r = jcall('createFile', p);
      if (r && r.ok) { refreshFiles(); refreshTree(); openFile(p); }
      else toast((r&&r.error)||'Could not create file');
    }, 'Create');
  }
  function newDirIn(dir) {
    promptModal('New folder', 'Create a folder in: ' + dir, 'new-folder', (name) => {
      if (!name) return;
      const r = jcall('createDir', joinPath(dir, name.trim()));
      if (r && r.ok) { refreshFiles(); refreshTree(); }
      else toast((r&&r.error)||'Could not create folder');
    }, 'Create');
  }
  // ---------- terminal ----------
  function renderTerm() {
    const tabs = $('#termTabs');
    tabs.innerHTML = S.termTabs.map(t=>`<button class="term-tab ${t.id===S.activeTerm?'active':''}" data-termtab="${t.id}">${esc(t.name)}</button>`).join('') + `<button class="term-tab" id="termNew">+</button>`;
    tabs.querySelectorAll('[data-termtab]').forEach(b=>b.onclick=()=>{ S.activeTerm=b.dataset.termtab; renderTerm(); });
    $('#termNew').onclick = () => { const id='t'+(S.termTabs.length+1); S.termTabs.push({id,name:'Terminal '+(S.termTabs.length+1),out:'',cwd:S.settings.workspace||''}); S.activeTerm=id; renderTerm(); };
    const t = S.termTabs.find(x=>x.id===S.activeTerm) || S.termTabs[0];
    $('#termOutput').textContent = t.out || '';
    $('#termOutput').scrollTop = $('#termOutput').scrollHeight;
    $('#termCwd').textContent = shortPath(t.cwd || S.settings.workspace || '~');
    renderTermMode();
  }
  function refreshLinuxStatus() {
    setTimeout(() => {
      try {
        const st = jcall('linuxStatus') || {};
        S.linux = { installed: !!st.installed, mode: st.mode === 'linux' ? 'linux' : 'android', busy: !!st.installing };
        renderTermMode();
      } catch (e) {}
    }, 0);
  }
  function renderTermMode() {
    const b = $('#termLinux'); if (!b) return;
    if (!S.linux) S.linux = { installed:false, mode:'android', busy:false };
    const on = S.linux.mode === 'linux';
    b.textContent = S.linux.busy ? 'Installing…' : (on ? 'Linux' : 'Android');
    b.classList.toggle('on', on);
    b.title = on ? 'Commands run in Termux (real Termux packages)' : 'Commands run in the Android shell';
  }
  function termAppend(text) {
    const t = S.termTabs.find(x=>x.id===S.activeTerm) || S.termTabs[0];
    if (!t) return;
    t.out += text + '\n';
    if (t.out.length > 120000) t.out = t.out.slice(-90000);
    const o = $('#termOutput');
    if (o && t.id === S.activeTerm) { o.textContent = t.out; o.scrollTop = o.scrollHeight; }
  }
  function toggleTermLinux() {
    if (!S.linux) S.linux = { installed:false, mode:'android', busy:false };
    if (S.linux.mode === 'linux') {
      S.linux.mode = 'android';
      call('setShellMode', 'android');
      renderTermMode();
      toast('Terminal: Android shell');
      return;
    }
    if (S.linux.installed) {
      S.linux.mode = 'linux';
      call('setShellMode', 'linux');
      renderTermMode();
      termAppend('Linux ready. Try: apk add python3 · pip install <pkg> · ls ~/workspace');
      return;
    }
    if (S.linux.busy) { toast('Linux is still installing…'); return; }
    S.linux.busy = true;
    termAppend('Setting up Termux (one-time, bundled — no download needed)…');
    call('linuxInstall');
    renderTermMode();
  }
  function queueTermCommand(cmd) {
    $('#termInput').value = cmd;
    runTerm();
  }
  function runTerm() {
    const input = $('#termInput');
    const cmd = input.value;
    if (!cmd.trim()) return;
    input.value = '';
    const t = S.termTabs.find(x=>x.id===S.activeTerm) || S.termTabs[0];
    t.out += `\n$ ${cmd}\n`;
    $('#termOutput').textContent = t.out;
    $('#termOutput').scrollTop = $('#termOutput').scrollHeight;
    call('exec', cmd, t.cwd || S.settings.workspace || '', t.id);
  }

  // ---------- git ----------
  function refreshGitSummary() { call('gitSummary', S.settings.workspace || ''); }
  function renderGitSummary(g) {
    S.git = g || {};
    const box = $('#gitSummary');
    if (!g || !g.repo) {
      box.innerHTML = `<div class="stat"><strong>Not a git repository</strong><span>${esc(g?.workspace || S.settings.workspace || '')}</span></div>
        <div class="stat"><strong>Action</strong><span>Open a repo folder or use Clone / Init.</span></div>`;
      return;
    }
    box.innerHTML = `
      <div class="stat"><strong>Branch</strong><span>${esc(g.branch||'(detached)')}</span></div>
      <div class="stat"><strong>Changes</strong><span>${esc(String(g.changes ?? 0))}</span></div>
      <div class="stat"><strong>Last commit</strong><span>${esc(g.lastCommit||'—')}</span></div>
      <div class="stat"><strong>Root</strong><span>${esc(g.root||'')}</span></div>`;
  }
  function gitAction(action) {
    const cwd = S.settings.workspace || '';
    if (action==='summary') { refreshGitSummary(); return; }
    if (action==='pull') return gitRun(['pull']);
    if (action==='push') return gitRun(['push']);
    if (action==='diff') return gitRun(['diff']);
    if (action==='init') return gitRun(['init']);
    if (action==='branch') {
      promptModal('Switch/create branch', 'Enter branch name. It will be created if missing.', '', (name)=>{
        if(!name) return;
        // try checkout, else create
        gitRun(['checkout', name.trim()]);
      }, 'Checkout');
      return;
    }
    if (action==='commit') {
      promptModal('Commit', 'Commit message', '', (msg)=>{
        if(!msg) return;
        gitRun(['add', '-A'], true, () => gitRun(['commit', '-m', msg]));
      }, 'Commit');
      return;
    }
  }
  function gitRun(args, keep, next) {
    S._gitNext = next || null;
    S._gitKeep = !!keep;
    appendGit('$ git ' + args.join(' '));
    call('gitRun', JSON.stringify(args), S.settings.workspace || '');
  }
  function cloneRepo() {
    const url = $('#cloneUrl').value.trim();
    if (!url) { toast('Enter a repository URL'); return; }
    const name = basename(url.replace(/\.git$/,''));
    const target = joinPath(S.settings.workspace || '/storage/emulated/0/VenomStudio', name || 'repo');
    appendGit('$ git clone ' + url + ' ' + target);
    call('gitRun', JSON.stringify(['clone', url, target]), S.settings.workspace || '');
  }
  function appendGit(line) {
    const el = $('#gitConsole');
    el.textContent += (el.textContent.endsWith('\n')?'':'\n') + line + '\n';
    el.scrollTop = el.scrollHeight;
  }

  // ---------- preview ----------
  let previewTimer = null;
  function loadPreview(path, force) {
    path = (path || '').trim();
    if (!path) return;
    S.previewPath = path;
    $('#previewPath').value = path;
    const frame = $('#previewFrame');
    const url = 'file://' + path + (force ? '?t=' + Date.now() : '');
    frame.src = url;
  }
  function schedulePreviewReload() {
    if (!S.settings.liveReload) return;
    const tab = activeTab(); if (!tab || !/\.html?$/i.test(tab.path)) return;
    clearTimeout(previewTimer);
    previewTimer = setTimeout(() => {
      // save silently? no, just reload if file on disk; better write temp? keep simple: save then reload
      if (tab.dirty) {
        const r = jcall('writeFile', tab.path, tab.content);
        if (r && r.ok) { tab.saved = tab.content; tab.dirty=false; renderTabs(); updateCursorStatus(); loadPreview(tab.path, true); }
      } else {
        loadPreview(tab.path, true);
      }
    }, 900);
  }

  // ---------- settings ----------
  // ---------- Wifey (floating companions) ----------
  const WIFEY_CHARACTERS = [
    {id:'mochi', name:'Mochi', accent:'#FF6FA5', blurb:'Pink bunny'},
    {id:'luna', name:'Luna', accent:'#8B5CF6', blurb:'Lavender cat'},
    {id:'ember', name:'Ember', accent:'#FF7A45', blurb:'Coral fox'}
  ];
  const WIFEY_BEHAVIORS = [
    {id:'idle', label:'Idle'},
    {id:'wander', label:'Wander'},
    {id:'bounce', label:'Bounce'}
  ];
  const WIFEY_MODES = [
    {id:'file', label:'Animated file', pick:'Choose animation',
      hint:'Pick an animated GIF, WebP, APNG or a still image.'},
    {id:'sheet', label:'Sprite sheet', pick:'Choose sprite sheet',
      hint:'Pick one image containing all animation frames.'},
    {id:'sequence', label:'Frame folder', pick:'Choose frame folder',
      hint:'Pick a folder of numbered PNG, WebP or JPEG frames.'}
  ];
  function wifeyChar(id) {
    return WIFEY_CHARACTERS.find(c => c.id === String(id)) || WIFEY_CHARACTERS[0];
  }
  function legacyWifeyCharacter(look) {
    const l = parseInt(String(look || '0'), 10) || 0;
    if (l === 2) return 'ember';
    if (l === 3 || l === 4) return 'luna';
    return 'mochi';
  }
  function legacyWifeyAccent(look) {
    const l = parseInt(String(look || '0'), 10) || 0;
    if (l === 1) return '#FF4D7D';
    if (l === 2) return '#E63946';
    if (l === 3) return '#8B5CF6';
    if (l === 4) return '#10B981';
    return '#FF5C8A';
  }
  function wifeySheetOptions(o) {
    o = o || {};
    return {
      kind: 'sheet',
      cols: Math.max(1, Math.min(64, parseInt(o.cols, 10) || 4)),
      rows: Math.max(1, Math.min(64, parseInt(o.rows, 10) || 4)),
      fps: Math.max(1, Math.min(60, parseInt(o.fps, 10) || 8)),
      frames: Math.max(0, Math.min(300, parseInt(o.frames, 10) || 0))
    };
  }
  function wifeySequenceOptions(o) {
    o = o || {};
    return {kind:'sequence', fps: Math.max(1, Math.min(60, parseInt(o.fps, 10) || 8))};
  }
  /** Upgrade legacy look/image records to the character + animation schema. */
  function normalizeWifeyRecord(w) {
    if (!w || typeof w !== 'object') return null;
    const out = Object.assign({}, w);
    out.id = String(w.id || '');
    if (!out.id) return null;
    out.name = String(w.name || 'Wifey').trim().slice(0, 24) || 'Wifey';
    let size = Number(w.size);
    if (!isFinite(size)) size = 100;
    out.size = Math.max(60, Math.min(200, size));
    out.shown = !!w.shown;
    let beh = String(w.behavior || 'idle').toLowerCase();
    if (!['idle', 'wander', 'bounce'].includes(beh)) beh = 'idle';
    out.behavior = beh;
    const modern = Object.prototype.hasOwnProperty.call(w, 'assetMode')
      || Object.prototype.hasOwnProperty.call(w, 'character')
      || Object.prototype.hasOwnProperty.call(w, 'asset');
    if (modern) {
      let ch = String(w.character || '');
      if (!['mochi', 'luna', 'ember'].includes(ch)) ch = '';
      let mode = String(w.assetMode || '');
      const asset = String(w.asset || '').trim();
      if (!mode) mode = asset ? 'file' : 'builtin';
      if (mode !== 'builtin' && asset && ['file', 'sheet', 'sequence'].includes(mode)) {
        out.character = '';
        out.asset = asset;
        out.assetMode = mode;
        const opts = (w.assetOptions && typeof w.assetOptions === 'object') ? w.assetOptions : {};
        out.assetOptions = mode === 'sheet' ? wifeySheetOptions(opts)
          : (mode === 'sequence' ? wifeySequenceOptions(opts) : {});
        out.preview = String(w.preview || (mode === 'file' ? asset : ''));
        out.accent = /^#[0-9a-fA-F]{6}$/.test(String(w.accent || '')) ? String(w.accent) : '#FF6FA5';
      } else {
        if (!ch) ch = legacyWifeyCharacter(w.look);
        out.character = ch;
        out.asset = '';
        out.assetMode = 'builtin';
        out.assetOptions = {};
        out.preview = '';
        out.accent = /^#[0-9a-fA-F]{6}$/.test(String(w.accent || '')) ? String(w.accent) : wifeyChar(ch).accent;
      }
    } else {
      const image = String(w.image || '').trim();
      const look = String(w.look || '0');
      if (image) {
        out.character = '';
        out.asset = image;
        out.assetMode = 'file';
        out.assetOptions = {};
        out.preview = image;
        out.accent = legacyWifeyAccent(look);
      } else {
        const ch = legacyWifeyCharacter(look);
        out.character = ch;
        out.asset = '';
        out.assetMode = 'builtin';
        out.assetOptions = {};
        out.preview = '';
        out.accent = legacyWifeyAccent(look);
      }
    }
    delete out.look;
    delete out.image;
    return out;
  }
  function migrateWifeyes() {
    const raw = Array.isArray(S.settings.wifeyes) ? S.settings.wifeyes : [];
    const list = raw.map(normalizeWifeyRecord).filter(Boolean);
    const changed = JSON.stringify(raw) !== JSON.stringify(list);
    S.settings.wifeyes = list;
    if (changed) {
      try { saveSettings({wifeyes: list}); } catch (e) {}
    }
  }
  function getWifeyes() {
    return (Array.isArray(S.settings.wifeyes) ? S.settings.wifeyes : [])
      .map(normalizeWifeyRecord).filter(w => w && w.id);
  }
  function persistWifeyes(list) {
    const clean = (list || []).map(normalizeWifeyRecord).filter(w => w && w.id);
    S.settings.wifeyes = clean;
    saveSettings({wifeyes: clean});
    try { call('syncWifeyes'); } catch (e) {}
  }
  function wifeyFileUrl(p) {
    return 'file://' + String(p || '').replace(/'/g, '%27');
  }
  function wifeyPreviewUrl(w) {
    if (!w) return '';
    if (w.assetMode === 'file' && w.asset) return wifeyFileUrl(w.asset);
    if (w.preview) return wifeyFileUrl(w.preview);
    if (!w.assetMode || w.assetMode === 'builtin') {
      return 'wifey/' + wifeyChar(w.character).id + '/preview.png';
    }
    return '';
  }
  function wifeyInfoText(info) {
    if (!info || typeof info !== 'object') return '';
    const parts = [];
    if (info.width && info.height) parts.push(info.width + '×' + info.height);
    if (info.frameCount) parts.push(info.frameCount + 'f');
    if (info.kind) parts.push(String(info.kind));
    return parts.join(' · ');
  }
  function wifeyDraftCustom() {
    return !!(S.wifey.asset && S.wifey.assetMode && S.wifey.assetMode !== 'builtin');
  }
  function wifeyScheduleProbe() {
    if (!S.wifey.asset || (S.wifey.assetMode !== 'sheet' && S.wifey.assetMode !== 'sequence')) return;
    clearTimeout(S.wifey._probeTimer);
    S.wifey._probeTimer = setTimeout(() => {
      if (!S.wifey.asset) return;
      const tok = 'wp' + Date.now() + '_' + Math.random().toString(36).slice(2, 6);
      S.wifey._probeToken = tok;
      S.wifey._probeError = '';
      const opts = S.wifey.assetMode === 'sheet'
        ? wifeySheetOptions(S.wifey.assetOptions)
        : wifeySequenceOptions(S.wifey.assetOptions);
      try { call('probeWifeyAsset', S.wifey.asset, JSON.stringify(opts), tok); } catch (e) {}
    }, 280);
  }
  function wifeyRefreshPreviewDom() {
    const img = $('#wifeyCustomPreview');
    if (img) {
      const url = wifeyPreviewUrl({
        asset: S.wifey.asset, assetMode: S.wifey.assetMode,
        preview: S.wifey.preview, character: S.wifey.character
      });
      if (url) img.src = url;
    }
    const meta = $('#wifeyCustomMeta');
    if (meta) {
      if (S.wifey._probeError) {
        meta.textContent = S.wifey._probeError;
        meta.classList.add('error');
      } else {
        meta.textContent = wifeyInfoText(S.wifey.info);
        meta.classList.remove('error');
      }
    }
  }
  // ---------- Device Monitor (local CPU / GPU / RAM telemetry) ----------
  // ---------- Device Monitor (local CPU / GPU / RAM telemetry) ----------
  function monitorStop() {
    try { if (S.monitor && S.monitor.timer) { clearInterval(S.monitor.timer); S.monitor.timer = null; } } catch (e) {}
  }
  function monitorStart() {
    monitorStop();
    S.monitor.timer = setInterval(monitorTick, 1000);
    monitorTick();
    if (!S.monitor.rafActive) {
      S.monitor.rafActive = true;
      S.monitor.fpsAt = 0; S.monitor.frames = 0;
      requestAnimationFrame(monitorFpsLoop);
    }
  }
  function monitorFpsLoop(ts) {
    if (S.screen !== 'monitor') { S.monitor.rafActive = false; return; }
    const m = S.monitor;
    if (!m.fpsAt) { m.fpsAt = ts; m.frames = 0; }
    m.frames++;
    const dt = ts - m.fpsAt;
    if (dt >= 1000) {
      m.fps = Math.round(m.frames * 1000 / dt);
      m.frames = 0; m.fpsAt = ts;
      const el = $('#monFps'); if (el) el.textContent = String(m.fps);
    }
    requestAnimationFrame(monitorFpsLoop);
  }
  function monitorTick() {
    if (S.screen !== 'monitor') { monitorStop(); return; }
    let d = null;
    try { d = jcall('monitorSnapshot'); } catch (e) { d = null; }
    if (!d || typeof d !== 'object') return;
    S.monitor.data = d;
    const h = S.monitor.hist;
    const pv = (v) => (typeof v === 'number' && isFinite(v) && v >= 0) ? Math.max(0, Math.min(100, Math.round(v))) : -1;
    h.cpu.push(pv(d.cpuPercent)); h.gpu.push(pv(d.gpuPercent)); h.ram.push(pv(d.ramPercent));
    for (const k of ['cpu','gpu','ram']) if (h[k].length > 60) h[k].shift();
    monitorRenderValues(d);
  }
  function monitorSpark(arr) {
    const n = arr.length, off = 60 - n, out = [];
    for (let i = 0; i < n; i++) {
      const v = arr[i]; if (v < 0) continue;
      const x = ((off + i) / 59) * 300;
      const y = 96 - (v / 100) * 96;
      out.push(x.toFixed(1) + ',' + y.toFixed(1));
    }
    return out.join(' ');
  }
  function monitorHudRefresh() {
    const btn = $('#monHudBtn'), st = $('#monHudState'), stTxt = $('#monHudStateTxt');
    if (!btn || !st || !stTxt) return;
    const wanted = jcall('isMonitorHudEnabled') === true;
    const ok = jcall('hasOverlayPermission') === true;
    S.monitor.overlayOk = ok;
    const active = wanted && ok;
    btn.textContent = active ? T('Turn off') : T('Turn on');
    btn.classList.toggle('on', active);
    st.classList.toggle('on', active);
    st.classList.toggle('warn', wanted && !ok);
    stTxt.textContent = active ? T('On') : (wanted ? T('Overlay permission needed') : T('Off'));
  }
  function fmtGB(b) {
    if (typeof b !== 'number' || !isFinite(b) || b <= 0) return '—';
    return (b / 1073741824).toFixed(b >= 10737418240 ? 1 : 2) + ' GB';
  }
  function fmtRate(bps) {
    if (typeof bps !== 'number' || !isFinite(bps) || bps < 0) return '—';
    if (bps < 1024) return Math.round(bps) + ' B/s';
    if (bps < 1048576) return (bps / 1024).toFixed(bps < 10240 ? 1 : 0) + ' KB/s';
    return (bps / 1048576).toFixed(1) + ' MB/s';
  }
  function fmtClock(mhz) {
    if (typeof mhz !== 'number' || !isFinite(mhz) || mhz <= 0) return '—';
    return mhz + ' MHz';
  }
  function fmtTemp(c) {
    if (typeof c !== 'number' || !isFinite(c) || c <= 0) return '—';
    return c + ' °C';
  }
  function fmtUptime(sec) {
    if (typeof sec !== 'number' || sec < 0) return '—';
    const d = Math.floor(sec / 86400), h = Math.floor((sec % 86400) / 3600), m = Math.floor((sec % 3600) / 60);
    const hh = String(h).padStart(2, '0'), mm = String(m).padStart(2, '0');
    return d > 0 ? (d + 'd ' + hh + ':' + mm) : (hh + ':' + mm);
  }
  function monitorRenderValues(d) {
    const set = (id, text) => { const el = $('#' + id); if (el) el.textContent = text; };
    const setSub = (id, text) => { const el = $('#' + id); if (el) el.textContent = text; };
    const num = (v) => (typeof v === 'number' && isFinite(v)) ? v : null;
    const pct = (v) => { const n = num(v); return n == null || n < 0 ? null : Math.round(n); };
    const ring = (ringId, valId, p) => {
      const r = $('#' + ringId), v = $('#' + valId);
      const n = pct(p);
      if (r) r.style.setProperty('--p', String(n == null ? 0 : n));
      if (v) v.textContent = n == null ? '—' : (n + '%');
    };
    const cpuP = pct(d.cpuPercent), gpuP = pct(d.gpuPercent), ramP = pct(d.ramPercent);
    ring('monCpuRing', 'monCpuVal', cpuP);
    ring('monGpuRing', 'monGpuVal', gpuP);
    ring('monRamRing', 'monRamVal', ramP);
    const cSub = [fmtClock(d.cpuClockMhz), fmtTemp(d.cpuTempC)].filter(x => x !== '—');
    setSub('monCpuSub', cSub.length ? cSub.join(' · ') : '—');
    const gSub = [fmtClock(d.gpuClockMhz), fmtTemp(d.gpuTempC)].filter(x => x !== '—');
    setSub('monGpuSub', gSub.length ? gSub.join(' · ') : '—');
    const ramTot = num(d.ramTotal) || 0, ramUsed = num(d.ramUsed) || 0;
    setSub('monRamSub', ramTot > 0 ? (fmtGB(ramUsed) + ' / ' + fmtGB(ramTot)) : '—');
    // history chart
    const line = (id, arr) => { const el = $('#' + id); if (el) el.setAttribute('points', monitorSpark(arr)); };
    line('monLineCpu', S.monitor.hist.cpu);
    line('monLineGpu', S.monitor.hist.gpu);
    line('monLineRam', S.monitor.hist.ram);

    set('monCpuClock', fmtClock(d.cpuClockMhz));
    set('monCpuTemp', fmtTemp(d.cpuTempC));
    set('monGpuClock', fmtClock(d.gpuClockMhz));
    set('monGpuTemp', fmtTemp(d.gpuTempC));
    // VRAM
    if (num(d.vramUsed) != null) {
      const vu = d.vramUsed, vt = num(d.vramTotal);
      set('monVram', vt ? (fmtGB(vu) + ' / ' + fmtGB(vt)) : fmtGB(vu));
      setSub('monVramSub', vt ? Math.round(vu * 100 / vt) + '%' : T('Used by GPU'));
    } else { set('monVram', '—'); setSub('monVramSub', T('Not exposed by this device')); }
    // Swap
    if (num(d.swapUsed) != null && num(d.swapTotal) != null && d.swapTotal > 0) {
      set('monSwap', fmtGB(d.swapUsed) + ' / ' + fmtGB(d.swapTotal));
      setSub('monSwapSub', Math.round(d.swapUsed * 100 / d.swapTotal) + '%');
    } else { set('monSwap', '—'); setSub('monSwapSub', T('Not exposed by this device')); }
    // Battery
    const bp = pct(d.batteryPercent);
    set('monBat', bp == null ? '—' : (bp + '%'));
    const bst = String(d.batteryStatus || '');
    setSub('monBatSub', bst === 'charging' ? T('Charging') : bst === 'full' ? T('Full') : bst === 'discharging' ? T('Discharging') : '—');
    set('monPower', num(d.batteryWatts) != null ? (Number(d.batteryWatts).toFixed(1) + ' W') : '—');
    setSub('monPowerSub', num(d.batteryVoltageMv) != null ? ((d.batteryVoltageMv / 1000).toFixed(2) + ' V') : '—');
    set('monBatTemp', fmtTemp(d.batteryTempC));
    // Network
    if (num(d.netDownBps) != null) {
      set('monNet', '↓ ' + fmtRate(d.netDownBps));
      setSub('monNetSub', '↑ ' + fmtRate(d.netUpBps == null ? 0 : d.netUpBps));
    } else { set('monNet', '—'); setSub('monNetSub', '—'); }
    // Display / FPS / thermal / uptime
    set('monRefresh', num(d.refreshHz) ? (Number(d.refreshHz).toFixed(Number(d.refreshHz) % 1 ? 1 : 0) + ' Hz') : '—');
    set('monFps', String(S.monitor.fps || 0));
    const hr = num(d.thermalHeadroom);
    set('monThermal', (d.thermalStatus ? String(d.thermalStatus) : '—') + (hr != null ? ' · ' + Number(hr).toFixed(2) : ''));
    set('monUptime', fmtUptime(d.uptimeSec));
    // Per-core rows
    const cores = Array.isArray(d.cores) ? d.cores : [];
    const box = $('#monCores');
    if (box) {
      if (S.monitor.coreShown !== cores.length) {
        S.monitor.coreShown = cores.length;
        box.innerHTML = cores.map((c, i) =>
          `<div class="mon-core" id="monCore${i}"><div class="mon-core-top"><b>C${i}</b><span class="no-i18n" id="monCore${i}Txt">—</span></div><div class="mon-bar"><i id="monCore${i}Bar"></i></div></div>`).join('');
        set('monCoreCount', String(cores.length) + ' ' + T('cores').toLowerCase());
      }
      cores.forEach((c, i) => {
        const p = pct(c.pct), mhz = num(c.mhz);
        set('monCore' + i + 'Txt', (p == null ? '—' : p + '%') + (mhz ? ' · ' + mhz + ' MHz' : ''));
        const bar = $('#monCore' + i + 'Bar'); if (bar) bar.style.width = (p == null ? 0 : p) + '%';
        const row = $('#monCore' + i); if (row) row.classList.toggle('hot', p != null && p >= 85);
      });
    }
    set('monDevice', [d.device, d.android ? ('Android ' + d.android) : '', d.soc, d.gpuName].filter(Boolean).join(' · '));
  }
  function renderMonitor() {
    const box = $('#monitorBody'); if (!box) return;
    S.monitor = S.monitor || {};
    S.monitor.hist = S.monitor.hist || { cpu: [], gpu: [], ram: [] };
    S.monitor.coreShown = -1;
    box.innerHTML = `
      <div class="mon-head">
        <div>
          <h2>Monitor</h2>
          <p>Live device usage from local Android sensors and /proc. Everything stays on-device.</p>
        </div>
        <span class="mon-live"><i></i>LIVE</span>
      </div>
      <div class="mon-hero">
        <div class="mon-hero-card" style="--c:#58A6FF">
          <div class="mon-ring" id="monCpuRing" style="--p:0"><b id="monCpuVal" class="no-i18n">—</b></div>
          <strong class="mon-name"><i class="mon-dot"></i>CPU usage</strong>
          <span class="mon-sub no-i18n" id="monCpuSub">—</span>
        </div>
        <div class="mon-hero-card" style="--c:#5EE08A">
          <div class="mon-ring" id="monGpuRing" style="--p:0"><b id="monGpuVal" class="no-i18n">—</b></div>
          <strong class="mon-name"><i class="mon-dot"></i>GPU load</strong>
          <span class="mon-sub no-i18n" id="monGpuSub">—</span>
        </div>
        <div class="mon-hero-card" style="--c:#FF7BC0">
          <div class="mon-ring" id="monRamRing" style="--p:0"><b id="monRamVal" class="no-i18n">—</b></div>
          <strong class="mon-name"><i class="mon-dot"></i>Memory</strong>
          <span class="mon-sub no-i18n" id="monRamSub">—</span>
        </div>
      </div>
      <div class="mon-chart-card">
        <div class="mon-chart-head">
          <strong>History</strong>
          <span class="mon-legend">
            <span><i style="background:#58A6FF"></i>CPU</span>
            <span><i style="background:#5EE08A"></i>GPU</span>
            <span><i style="background:#FF7BC0"></i>RAM</span>
          </span>
        </div>
        <svg class="mon-chart" viewBox="0 0 300 96" preserveAspectRatio="none" aria-hidden="true">
          <line class="grid" x1="0" y1="24" x2="300" y2="24"></line>
          <line class="grid" x1="0" y1="48" x2="300" y2="48"></line>
          <line class="grid" x1="0" y1="72" x2="300" y2="72"></line>
          <polyline id="monLineRam" stroke="#FF7BC0" points=""></polyline>
          <polyline id="monLineGpu" stroke="#5EE08A" points=""></polyline>
          <polyline id="monLineCpu" stroke="#58A6FF" points=""></polyline>
        </svg>
      </div>
      <div class="mon-tiles">
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#58A6FF"></i>CPU clock</div><div class="v no-i18n" id="monCpuClock">—</div></div>
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#58A6FF"></i>CPU temp</div><div class="v no-i18n" id="monCpuTemp">—</div></div>
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#5EE08A"></i>GPU clock</div><div class="v no-i18n" id="monGpuClock">—</div></div>
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#5EE08A"></i>GPU temp</div><div class="v no-i18n" id="monGpuTemp">—</div></div>
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#C98BFF"></i>VRAM</div><div class="v no-i18n" id="monVram">—</div><div class="s no-i18n" id="monVramSub"></div></div>
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#FF7BC0"></i>Swap</div><div class="v no-i18n" id="monSwap">—</div><div class="s no-i18n" id="monSwapSub"></div></div>
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#FFAB5E"></i>Battery</div><div class="v no-i18n" id="monBat">—</div><div class="s no-i18n" id="monBatSub"></div></div>
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#FFAB5E"></i>Power</div><div class="v no-i18n" id="monPower">—</div><div class="s no-i18n" id="monPowerSub"></div></div>
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#FFAB5E"></i>Battery temp</div><div class="v no-i18n" id="monBatTemp">—</div></div>
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#1A9FFF"></i>Network</div><div class="v no-i18n" id="monNet">—</div><div class="s no-i18n" id="monNetSub"></div></div>
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#4DD0E1"></i>Display</div><div class="v no-i18n" id="monRefresh">—</div></div>
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#1A9FFF"></i>UI FPS</div><div class="v no-i18n" id="monFps">0</div></div>
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#FFD54F"></i>Thermal</div><div class="v no-i18n" id="monThermal">—</div></div>
        <div class="mon-tile"><div class="k"><i class="mon-dot" style="--c:#9AA4B2"></i>Uptime</div><div class="v no-i18n" id="monUptime">—</div></div>
      </div>
      <div class="mon-section">
        <div class="mon-section-head"><h3>Per-core</h3><span id="monCoreCount"></span></div>
        <div class="mon-cores" id="monCores"></div>
      </div>
      <div class="mon-hud">
        <div class="mon-hud-info">
          <strong>Floating HUD</strong>
          <span class="mon-hud-desc">Show a small draggable CPU, GPU and RAM panel over other apps. Tap it to expand or collapse; drag it anywhere.</span>
          <span class="mon-hud-state" id="monHudState"><i></i><span id="monHudStateTxt">Off</span></span>
        </div>
        <button class="mon-hud-btn" id="monHudBtn">Turn on</button>
      </div>
      <div class="mon-foot" id="monDevice"></div>`;
    $('#monHudBtn').onclick = () => {
      const wanted = jcall('isMonitorHudEnabled') === true;
      const ok = jcall('hasOverlayPermission') === true;
      if (wanted && ok) {
        call('setMonitorHud', false);
        monitorHudRefresh();
        toast(T('Floating HUD off'));
        return;
      }
      const res = call('setMonitorHud', true);
      monitorHudRefresh();
      if (res === false) toast(T('Allow display over other apps first'));
      else toast(T('Floating HUD on'));
    };
    if (window.I18N && I18N.current() !== 'en') { try { I18N.apply(box); } catch (e) {} }
    monitorHudRefresh();
    monitorRenderValues(S.monitor.data || {});
  }

  function renderWifey() {
    const box = $('#wifeyBody'); if (!box) return;
    S.wifey.overlayOk = !!jcall('hasOverlayPermission');
    const list = getWifeyes();
    const shown = list.filter(w => w.shown).length;
    const draftChar = wifeyChar(S.wifey.character);
    const custom = wifeyDraftCustom();
    const mode = S.wifey.importMode || 'file';
    const modeDef = WIFEY_MODES.find(m => m.id === mode) || WIFEY_MODES[0];
    const draftAsset = custom ? {
      asset: S.wifey.asset, assetMode: S.wifey.assetMode,
      preview: S.wifey.preview, character: S.wifey.character || 'mochi'
    } : null;
    const customPreview = custom ? wifeyPreviewUrl(draftAsset) : '';
    const opt = custom && S.wifey.assetMode === 'sheet' ? wifeySheetOptions(S.wifey.assetOptions)
      : (custom && S.wifey.assetMode === 'sequence' ? wifeySequenceOptions(S.wifey.assetOptions)
        : {cols: 4, rows: 4, fps: 8, frames: 0});
    const probeErr = S.wifey._probeError || '';
    const customModeLabel = S.wifey.assetMode === 'sheet' ? 'Sprite sheet'
      : (S.wifey.assetMode === 'sequence' ? 'Frame folder' : 'Animated file');
    box.innerHTML = `
      <div class="wifey-hero">
        <div>
          <h2>Wifey</h2>
          <p>Create wifey companions that stay on your screen like a pet. Tap one to chat — she can talk with you and open any app on your phone.</p>
        </div>
        <div class="row" style="display:flex;gap:8px;flex-wrap:wrap">
          <span class="pill">${shown} on screen</span>
          <span class="pill">${list.length} wifeyes</span>
        </div>
      </div>

      ${!S.wifey.overlayOk ? `
      <div class="setting-card wifey-perm">
        <h3>Allow display over other apps</h3>
        <p>Wifey needs this permission to stay on your screen while you use other apps.</p>
        <div class="setting-row">
          <div><label>Overlay permission</label><span class="hint">Tap Allow, then turn on VenomStudio in the list.</span></div>
          <div class="control"><button class="primary-btn" id="wifeyPermBtn">Allow</button></div>
        </div>
      </div>` : ''}

      <div class="setting-card">
        <h3>New Wifey</h3>
        <p>Give her a name and style. She will appear on your screen right away.</p>
        <div class="wifey-form" style="--w-accent:${custom ? '#FF6FA5' : draftChar.accent}">
          <label class="field-label" for="wifeyName">Name</label>
          <input id="wifeyName" type="text" maxlength="24" placeholder="e.g. Lily" spellcheck="false" value="${esc(S.wifey.draftName || '')}">

          <label class="field-label">Character</label>
          <div class="wifey-chars" id="wifeyChars">
            ${WIFEY_CHARACTERS.map(c => `
              <button type="button" class="wifey-char ${!custom && c.id === draftChar.id ? 'active' : ''}" data-wchar="${c.id}" style="--w-accent:${c.accent}">
                <span class="wifey-char-art"><img src="wifey/${c.id}/preview.png" alt=""></span>
                <span class="wifey-char-name">${esc(c.name)}</span>
                <span class="wifey-char-blurb">${esc(c.blurb)}</span>
              </button>`).join('')}
          </div>

          <label class="field-label">Custom animation</label>
          <div class="wifey-modes" id="wifeyModes">
            ${WIFEY_MODES.map(m => `<button type="button" class="wifey-mode ${m.id === mode ? 'active' : ''}" data-wmode="${m.id}">${esc(m.label)}</button>`).join('')}
          </div>
          <div class="wifey-custom-row">
            <button class="ghost-btn wifey-pick-btn" id="wifeyPickAsset" type="button"><svg class="ico"><use href="#i-image"/></svg>${esc(modeDef.pick)}</button>
            ${custom ? '<button class="ghost-btn" id="wifeyClearAsset" type="button">Remove</button>' : ''}
          </div>
          <span class="hint">${esc(modeDef.hint)}</span>
          ${custom ? `
          <div class="wifey-custom-preview">
            <div class="wifey-custom-thumb"><img id="wifeyCustomPreview" src="${esc(customPreview)}" alt=""></div>
            <div class="wifey-custom-info">
              <strong>${esc(customModeLabel)}</strong>
              <span id="wifeyCustomMeta" class="wifey-status ${probeErr ? 'error' : ''}">${esc(probeErr || wifeyInfoText(S.wifey.info))}</span>
            </div>
          </div>` : ''}
          ${custom && S.wifey.assetMode === 'sheet' ? `
          <div class="wifey-sheet-grid">
            <label><span>Columns</span><input id="wifeyCols" type="number" min="1" max="64" step="1" value="${opt.cols}"></label>
            <label><span>Rows</span><input id="wifeyRows" type="number" min="1" max="64" step="1" value="${opt.rows}"></label>
            <label><span>FPS</span><input id="wifeyFps" type="number" min="1" max="60" step="1" value="${opt.fps}"></label>
            <label><span>Frames</span><input id="wifeyFrames" type="number" min="0" max="300" step="1" value="${opt.frames}"></label>
          </div>
          <span class="hint">Frames 0 = every cell in the grid.</span>` : ''}
          ${custom && S.wifey.assetMode === 'sequence' ? `
          <div class="wifey-sheet-grid wifey-grid-one">
            <label><span>FPS</span><input id="wifeyFps" type="number" min="1" max="60" step="1" value="${opt.fps}"></label>
          </div>` : ''}

          <div class="wifey-pair">
            <div class="wifey-pair-item">
              <label class="field-label" for="wifeyBehavior">Behavior</label>
              <select id="wifeyBehavior">
                ${WIFEY_BEHAVIORS.map(b => `<option value="${b.id}" ${b.id === (S.wifey.behavior || 'idle') ? 'selected' : ''}>${esc(b.label)}</option>`).join('')}
              </select>
            </div>
            <div class="wifey-pair-item wifey-pair-grow">
              <label class="field-label" for="wifeySize">Size</label>
              <div class="wifey-size-row"><input id="wifeySize" type="range" min="60" max="200" step="10" value="${Number(S.wifey.size||100)}"><span id="wifeySizeVal" class="tiny">${Number(S.wifey.size||100)}%</span></div>
            </div>
          </div>
          <button class="primary-btn" id="wifeyCreate"><svg class="ico"><use href="#i-plus"/></svg> Create Wifey</button>
        </div>
      </div>

      <div class="setting-card">
        <h3>Screen &amp; voice</h3>
        <div class="setting-row">
          <div><label>Speak replies aloud</label><span class="hint">Wifey reads her replies aloud in your selected app language.</span></div>
          <div class="control"><label class="switch-label"><input type="checkbox" id="wifeySpeak" ${S.settings.wifeySpeak !== false ? 'checked' : ''}><span>On</span></label></div>
        </div>
      </div>

      <div class="section-row"><h3>Your Wifeyes</h3><span>${list.length ? (shown + ' on screen') : ''}</span></div>
      ${list.length ? `<div class="wifey-grid">${list.map(w => {
        const isCustom = w.assetMode !== 'builtin' && !!w.asset;
        const pUrl = wifeyPreviewUrl(w);
        return `
        <div class="wifey-card ${w.shown ? 'onscreen' : ''}" data-id="${esc(w.id)}" style="--w-accent:${esc(w.accent || '#FF6FA5')}">
          <div class="wifey-card-top">
            <div class="wifey-face ${pUrl ? 'has-photo' : ''}">${pUrl ? `<img class="wifey-avatar-img" src="${esc(pUrl)}" alt="" aria-hidden="true">` : ''}</div>
            <div class="wifey-meta">
              <strong>${esc(w.name)}</strong>
              <span class="wifey-status"><span>${w.shown ? 'On screen' : 'Hidden'}</span> · ${Number(w.size||100)}%${isCustom ? ' · <span>Custom animation</span>' : ''}</span>
            </div>
          </div>
          <label class="wifey-mini-field"><span>Behavior</span>
            <select data-wifey-behavior="${esc(w.id)}">
              ${WIFEY_BEHAVIORS.map(b => `<option value="${b.id}" ${b.id === (w.behavior || 'idle') ? 'selected' : ''}>${esc(b.label)}</option>`).join('')}
            </select>
          </label>
          <div class="wifey-size-row"><span class="tiny">Size</span><input type="range" min="60" max="200" step="10" value="${Number(w.size||100)}" data-wifey-size="${esc(w.id)}"><span class="tiny" data-wifey-size-val="${esc(w.id)}">${Number(w.size||100)}%</span></div>
          <div class="wifey-card-actions">
            <button class="mini-btn" data-wifey-talk="${esc(w.id)}" title="Talk with her"><svg class="ico"><use href="#i-chat"/></svg> Talk</button>
            <button class="mini-btn" data-wifey-toggle="${esc(w.id)}">${w.shown ? 'Hide' : 'Show'}</button>
            <button class="mini-btn danger" data-wifey-del="${esc(w.id)}" title="Delete"><svg class="ico"><use href="#i-trash"/></svg></button>
          </div>
        </div>`;
      }).join('')}</div>` : `
      <div class="empty-models">
        <svg class="ghost-big"><use href="#i-ghost"/></svg>
        <h3>No wifey yet</h3>
        <p>Create your first wifey above. She will stay on your screen and can open any app for you.</p>
      </div>`}`;

    const nameInp = $('#wifeyName');
    if (nameInp) nameInp.oninput = () => { S.wifey.draftName = nameInp.value; };
    $$('#wifeyChars [data-wchar]').forEach(b => {
      b.onclick = () => {
        S.wifey.character = b.dataset.wchar;
        S.wifey.importMode = 'file';
        S.wifey.asset = '';
        S.wifey.assetMode = 'builtin';
        S.wifey.preview = '';
        S.wifey.info = null;
        S.wifey._probeError = '';
        renderWifey();
      };
    });
    $$('#wifeyModes [data-wmode]').forEach(b => {
      b.onclick = () => {
        const m = b.dataset.wmode;
        if ((S.wifey.importMode || 'file') === m && !wifeyDraftCustom()) return;
        S.wifey.importMode = m;
        S.wifey.asset = '';
        S.wifey.assetMode = 'builtin';
        S.wifey.preview = '';
        S.wifey.info = null;
        S.wifey._probeError = '';
        renderWifey();
      };
    });
    const pickAsset = $('#wifeyPickAsset');
    if (pickAsset) pickAsset.onclick = () => {
      if (mode === 'sheet') call('pickWifeySheet');
      else if (mode === 'sequence') call('pickWifeyFolder');
      else call('pickWifeyAnimation');
    };
    const clearAsset = $('#wifeyClearAsset');
    if (clearAsset) clearAsset.onclick = () => {
      S.wifey.asset = '';
      S.wifey.assetMode = 'builtin';
      S.wifey.preview = '';
      S.wifey.info = null;
      S.wifey._probeError = '';
      renderWifey();
    };
    const bindSheetNum = (id, key, min, max, fallback) => {
      const el = $('#' + id); if (!el) return;
      const apply = (finalize) => {
        let raw = parseInt(el.value, 10);
        if (!isFinite(raw)) raw = fallback;
        const v = Math.max(min, Math.min(max, raw));
        const opts = (S.wifey.assetOptions && typeof S.wifey.assetOptions === 'object') ? Object.assign({}, S.wifey.assetOptions) : {};
        opts[key] = v;
        S.wifey.assetOptions = opts;
        if (finalize) el.value = v;
        wifeyScheduleProbe();
      };
      el.oninput = () => apply(false);
      el.onchange = () => apply(true);
    };
    if (custom && S.wifey.assetMode === 'sheet') {
      bindSheetNum('wifeyCols', 'cols', 1, 64, 4);
      bindSheetNum('wifeyRows', 'rows', 1, 64, 4);
      bindSheetNum('wifeyFps', 'fps', 1, 60, 8);
      bindSheetNum('wifeyFrames', 'frames', 0, 300, 0);
    } else if (custom && S.wifey.assetMode === 'sequence') {
      bindSheetNum('wifeyFps', 'fps', 1, 60, 8);
    }
    const behaviorInp = $('#wifeyBehavior');
    if (behaviorInp) behaviorInp.onchange = () => { S.wifey.behavior = behaviorInp.value; };
    const sizeInp = $('#wifeySize');
    if (sizeInp) sizeInp.oninput = () => { S.wifey.size = Number(sizeInp.value)||100; const v=$('#wifeySizeVal'); if(v) v.textContent = S.wifey.size + '%'; };
    const createBtn = $('#wifeyCreate');
    if (createBtn) createBtn.onclick = createWifey;
    const permBtn = $('#wifeyPermBtn');
    if (permBtn) permBtn.onclick = () => { call('requestOverlayPermission'); };
    const speakChk = $('#wifeySpeak');
    if (speakChk) speakChk.onchange = e => { S.settings.wifeySpeak = e.target.checked; saveSettings({wifeySpeak: e.target.checked}); };
    $$('#wifeyBody [data-wifey-talk]').forEach(b => { b.onclick = () => talkToWifey(b.dataset.wifeyTalk); });
    $$('#wifeyBody [data-wifey-toggle]').forEach(b => { b.onclick = () => toggleWifeyShown(b.dataset.wifeyToggle); });
    $$('#wifeyBody [data-wifey-del]').forEach(b => { b.onclick = () => deleteWifey(b.dataset.wifeyDel); });
    $$('#wifeyBody [data-wifey-behavior]').forEach(sel => {
      sel.onchange = () => {
        const id = sel.dataset.wifeyBehavior, behavior = sel.value;
        persistWifeyes(getWifeyes().map(w => w.id === id ? Object.assign({}, w, { behavior }) : w));
        renderWifey();
      };
    });
    $$('#wifeyBody [data-wifey-size]').forEach(r => {
      r.oninput = () => { const v = $('#wifeyBody [data-wifey-size-val="' + r.dataset.wifeySize + '"]'); if (v) v.textContent = r.value + '%'; };
      r.onchange = () => {
        const id = r.dataset.wifeySize, size = Number(r.value)||100;
        persistWifeyes(getWifeyes().map(w => w.id === id ? Object.assign({}, w, { size }) : w));
        renderWifey();
      };
    });
  }
  function createWifey() {
    const inp = $('#wifeyName');
    const raw = String(inp ? inp.value : (S.wifey.draftName || '')).trim().slice(0, 24);
    const name = raw || 'Wifey';
    const custom = wifeyDraftCustom();
    const size = Math.max(60, Math.min(200, Number(S.wifey.size)||100));
    const ch = wifeyChar(S.wifey.character);
    const behavior = ['idle', 'wander', 'bounce'].includes(S.wifey.behavior) ? S.wifey.behavior : 'idle';
    const rec = custom ? {
      id: uid(), name, character: '', asset: String(S.wifey.asset), assetMode: S.wifey.assetMode,
      assetOptions: S.wifey.assetMode === 'sheet' ? wifeySheetOptions(S.wifey.assetOptions)
        : (S.wifey.assetMode === 'sequence' ? wifeySequenceOptions(S.wifey.assetOptions) : {}),
      preview: String(S.wifey.preview || ''), accent: '#FF6FA5', behavior, size, shown: true
    } : {
      id: uid(), name, character: ch.id, asset: '', assetMode: 'builtin', assetOptions: {},
      preview: '', accent: ch.accent, behavior, size, shown: true
    };
    const list = getWifeyes();
    list.push(rec);
    S.wifey.draftName = '';
    S.wifey.importMode = 'file';
    S.wifey.asset = '';
    S.wifey.assetMode = 'builtin';
    S.wifey.preview = '';
    S.wifey.info = null;
    S.wifey._probeError = '';
    S.wifey.assetOptions = {cols: 4, rows: 4, fps: 8, frames: 0};
    S.wifey.size = 100;
    S.wifey.behavior = 'idle';
    const overlayOk = !!jcall('hasOverlayPermission');
    persistWifeyes(list);
    toast(overlayOk
      ? T('Wifey created — she is on your screen now')
      : T('Wifey created — allow display over other apps to show her on screen'));
    renderWifey();
  }
  function toggleWifeyShown(id) {
    let nowShown = false;
    const list = getWifeyes().map(w => {
      if (w.id !== id) return w;
      nowShown = !w.shown;
      return Object.assign({}, w, { shown: nowShown });
    });
    persistWifeyes(list);
    renderWifey();
    if (nowShown && !jcall('hasOverlayPermission')) {
      toast(T('Allow display over other apps first'));
      call('requestOverlayPermission');
    }
  }
  function deleteWifey(id) {
    const w = getWifeyes().find(x => x.id === id);
    if (!w) return;
    if (!confirm(T('Delete this wifey?') + '\n' + w.name)) return;
    persistWifeyes(getWifeyes().filter(x => x.id !== id));
    renderWifey();
  }
  function talkToWifey(id) {
    const w = getWifeyes().find(x => x.id === id);
    if (!w) return;
    if (!jcall('hasOverlayPermission')) {
      toast(T('Allow display over other apps first'));
      call('requestOverlayPermission');
      return;
    }
    if (!w.shown) {
      persistWifeyes(getWifeyes().map(x => x.id === id ? Object.assign({}, x, { shown: true }) : x));
    }
    call('openWifeyChat', id);
    renderWifey();
  }

  function renderSettings() {
    const s = S.settings;
    const appVer = String(jcall('appVersion') || '') || '1.9.6';
    const langOpts = (window.I18N ? I18N.languages : [{code:'en',label:'English'}]).map(l =>
      `<option value="${esc(l.code)}"${(s.language||'en')===l.code?' selected':''}>${esc(l.label)}</option>`).join('');
    $('#settingsBody').innerHTML = `
      <div class="setting-card">
        <h3>Language</h3>
        <p>Choose the language for the app, AI replies, Agent mode and Minecraft chat.</p>
        <div class="setting-row"><div><label>App language</label><span class="hint">Changes the interface, AI replies, Agent mode and Minecraft chat immediately. English is the fallback for anything not translated yet.</span></div>
          <div class="control"><select id="setLanguage">${langOpts}</select></div></div>
      </div>
      <div class="setting-card">
        <h3>Appearance</h3>
        <p>Make VenomStudio yours. Background images are stored locally.</p>
        <div class="setting-row"><div><label>Theme</label><span class="hint">Dark, light, purple, or custom background.</span></div>
          <div class="control"><div class="theme-swatches">
            <button class="swatch dark ${s.theme==='dark'?'active':''}" data-theme="dark"></button>
            <button class="swatch light ${s.theme==='light'?'active':''}" data-theme="light"></button>
            <button class="swatch purple ${s.theme==='purple'?'active':''}" data-theme="purple"></button>
            <button class="swatch custom ${s.theme==='custom'?'active':''}" data-theme="custom" title="Custom image"></button>
          </div></div></div>
        <div class="setting-row"><div><label>Background image</label><span class="hint">Pick from gallery. Used with blur/dim/transparency.</span></div>
          <div class="control"><button class="ghost-btn" id="bgPick">Choose image</button><button class="ghost-btn" id="bgClear">Remove</button></div></div>
        <div class="setting-row"><div><label>Blur</label><span class="hint">Blur the background image.</span></div><div class="control"><input type="range" id="bgBlur" min="0" max="24" value="${Number(s.blur||0)}"><span id="bgBlurVal" class="tiny">${Number(s.blur||0)}px</span></div></div>
        <div class="setting-row"><div><label>Dim</label><span class="hint">Darken/lighten overlay for readability.</span></div><div class="control"><input type="range" id="bgDim" min="0" max="85" value="${Number(s.dim||35)}"><span id="bgDimVal" class="tiny">${Number(s.dim||35)}%</span></div></div>
        <div class="setting-row"><div><label>Card transparency</label><span class="hint">Glass effect strength.</span></div><div class="control"><input type="range" id="bgAlpha" min="25" max="100" value="${Number(s.cardAlpha||62)}"><span id="bgAlphaVal" class="tiny">${Number(s.cardAlpha||62)}%</span></div></div>
        <div class="setting-row"><div><label>Font size</label><span class="hint">UI and editor base size.</span></div><div class="control"><input type="range" id="fontSize" min="12" max="20" value="${Number(s.fontSize||14)}"><span id="fontSizeVal" class="tiny">${Number(s.fontSize||14)}px</span></div></div>
      </div>

      <div class="setting-card">
        <h3>Workspace</h3>
        <p>Where projects and models are stored.</p>
        <div class="setting-row"><div style="flex:1;min-width:0"><label>Workspace folder</label><span class="hint">${esc(s.workspace||'')}</span></div>
          <div class="control"><button class="ghost-btn" id="wsChange">Change</button></div></div>
        <div class="setting-row"><div><label>Storage permission</label><span class="hint">Needed for /sdcard project access on some devices.</span></div>
          <div class="control"><button class="ghost-btn" id="permBtn">Check / Grant</button></div></div>
      </div>

      <div class="setting-card">
        <h3>Model defaults</h3>
        <p>Used for new chats. No cloud, no token limits.</p>
        <div class="setting-row"><div><label>Temperature</label><span class="hint">Lower = more focused, higher = more creative.</span></div><div class="control"><input type="number" id="setTemp" min="0" max="2" step="0.1" value="${Number(s.temp??0.7)}" style="width:110px"></div></div>
        <div class="setting-row"><div><label>Top-p</label><span class="hint">Nucleus sampling.</span></div><div class="control"><input type="number" id="setTopP" min="0" max="1" step="0.05" value="${Number(s.topP??0.9)}" style="width:110px"></div></div>
        <div class="setting-row"><div><label>Max tokens</label><span class="hint">Maximum response length.</span></div><div class="control"><input type="number" id="setMax" min="64" max="4096" step="64" value="${Number(s.maxTokens??512)}" style="width:110px"></div></div>
        <div class="setting-row"><div><label>Chat template</label><span class="hint">Auto detects from model name.</span></div><div class="control"><select id="setTemplate">
          ${['auto','chatml','llama3','llama2','gemma','phi'].map(v=>`<option value="${v}" ${s.template===v?'selected':''}>${v}</option>`).join('')}
        </select></div></div>
        <div class="setting-row"><div><label>Speak replies aloud</label><span class="hint">Uses the device's offline text-to-speech voice. You can also tap Speak on any reply.</span></div>
          <div class="control"><label class="switch-label"><input type="checkbox" id="setSpeakReplies" ${s.speakReplies?'checked':''}><span>On</span></label></div></div>
        <div class="setting-row"><div><label>Reply voice</label><span class="hint">Pick any offline voice installed on your phone. The app language chooses the default.</span></div>
          <div class="control"><select id="setVoice"><option value="">Automatic (best offline)</option></select><button class="ghost-btn" id="voiceTest">Test</button></div></div>
        <div class="setting-row" style="flex-direction:column;align-items:stretch"><div><label>System prompt</label><span class="hint">Extra instructions added to every persona.</span></div>
          <div class="control" style="width:100%"><textarea class="field" id="setSystem" placeholder="Optional. Example: Answer in short code-first steps.">${esc(s.systemPrompt||'')}</textarea></div></div>
      </div>

      <div class="setting-card">
        <h3>Engine</h3>
        <p>Local llama.cpp runtime bundled with the app.</p>
        <div class="setting-row"><div><label>Engine status</label><span class="hint" id="engineStatusText">${S.engine.installed?'Installed':'Not installed'}</span></div>
          <div class="control"><button class="ghost-btn" id="engineInstallBtn">${S.engine.installed?'Reinstall':'Install'}</button></div></div>
        <div class="setting-row"><div><label>Loaded model</label><span class="hint">${esc(S.server.name || 'None')}</span></div>
          <div class="control"><button class="ghost-btn" id="unloadModelBtn">Unload</button></div></div>
        <div class="setting-row"><div><label>Context / threads</label><span class="hint">Used when loading a model.</span></div>
          <div class="control"><input type="number" id="setCtx" min="512" max="32768" step="512" value="${Number(s.ctx||4096)}" style="width:110px"><input type="number" id="setThreads" min="1" max="16" step="1" value="${Number(s.threads||4)}" style="width:90px"></div></div>
        <div class="setting-row"><div><label>Image runtime backend</label><span class="hint">Phone GPU / CPU / both for image generation. Auto picks the best device.</span></div>
          <div class="control"><select id="setImageBackend">
            <option value="auto" ${s.imageBackend==='auto'?'selected':''}>Auto (best GPU)</option>
            <option value="vulkan" ${s.imageBackend==='vulkan'?'selected':''}>Vulkan GPU</option>
            <option value="opencl" ${s.imageBackend==='opencl'?'selected':''}>OpenCL GPU (Adreno)</option>
            <option value="both" ${s.imageBackend==='both'?'selected':''}>Both (GPU + CPU)</option>
            <option value="cpu" ${s.imageBackend==='cpu'?'selected':''}>CPU only</option>
          </select></div></div>
        <div class="setting-row"><div><label>Focus mode</label><span class="hint">Max RAM / CPU / GPU / storage for the current task. Raises threads, context and image backend.</span></div>
          <div class="control"><label class="switch-label"><input type="checkbox" id="setFocus" ${s.focus?'checked':''}><span>On</span></label></div></div>
      </div>

      <div class="setting-card">
        <h3>About</h3>
        <p>VenomStudio ${esc(appVer)} · offline AI coding studio for Android.</p>
        <div class="setting-row"><div><label>Privacy</label><span class="hint">No cloud AI. No account. No token limits. Model files stay on your device.</span></div></div>
        <div class="setting-row"><div><label>Reset onboarding</label><span class="hint">Show the setup flow again.</span></div><div class="control"><button class="ghost-btn" id="resetOb">Reset</button></div></div>
      </div>`;
    bindSettings();
  }

  function fillVoiceSelect(list) {
    const el = $('#setVoice'); if (!el) return;
    const cur = (S.settings && S.settings.ttsVoice) || '';
    const code = (appLanguage() || 'en').toLowerCase();
    let voices = (list || []).filter(v => v && v.name && !v.network);
    const matching = voices.filter(v => String(v.locale || '').toLowerCase().split('-')[0] === code);
    if (matching.length) voices = matching;
    const opts = ['<option value="">Automatic (best offline)</option>'];
    voices.forEach(v => {
      opts.push('<option value="' + esc(v.name) + '"' + (v.name === cur ? ' selected' : '') + '>' + esc(v.label || v.name) + '</option>');
    });
    el.innerHTML = opts.join('');
  }
  function loadVoiceOptions() {
    const list = jcall('listVoices');
    if (Array.isArray(list) && list.length) fillVoiceSelect(list);
    else S._voiceFill = fillVoiceSelect;
  }

  function bindSettings() {
    const langSel = $('#setLanguage');
    if (langSel) langSel.onchange = (e) => {
      const code = e.target.value;
      if (window.I18N) I18N.setLanguage(code);
      S.settings.language = code;
      saveSettings({language: code});
      if (S.screen === 'settings' && $('#setVoice')) loadVoiceOptions();
    };
    $$('#settingsBody [data-theme]').forEach(b=>b.onclick=()=>{ S.settings.theme=b.dataset.theme; saveSettings({theme:S.settings.theme}); applyTheme(); renderSettings(); });
    $('#bgPick').onclick = () => { S.settings.theme='custom'; saveSettings({theme:'custom'}); call('pickImage'); };
    $('#bgClear').onclick = () => { call('clearBackground'); S.settings.bgImage=''; setBackground(''); saveSettings({bgImage:''}); renderSettings(); };
    $('#bgBlur').oninput = (e)=>{ S.settings.blur=+e.target.value; $('#bgBlurVal').textContent=S.settings.blur+'px'; applyTheme(); saveSettings({blur:S.settings.blur}); };
    $('#bgDim').oninput = (e)=>{ S.settings.dim=+e.target.value; $('#bgDimVal').textContent=S.settings.dim+'%'; applyTheme(); saveSettings({dim:S.settings.dim}); };
    $('#bgAlpha').oninput = (e)=>{ S.settings.cardAlpha=+e.target.value; $('#bgAlphaVal').textContent=S.settings.cardAlpha+'%'; applyTheme(); saveSettings({cardAlpha:S.settings.cardAlpha}); };
    $('#fontSize').oninput = (e)=>{ S.settings.fontSize=+e.target.value; $('#fontSizeVal').textContent=S.settings.fontSize+'px'; applyTheme(); saveSettings({fontSize:S.settings.fontSize}); };
    $('#wsChange').onclick = () => promptModal('Workspace folder', 'Absolute folder path on device.', S.settings.workspace, (v)=>{ if(v){ call('setWorkspace',v); S.settings.workspace=v; $('#projectName').textContent=projectLabel(v); renderSettings(); refreshFiles(); refreshTree(); } });
    $('#permBtn').onclick = () => call('requestStorage');
    $('#setTemp').onchange = e => saveSettings({temp:parseFloat(e.target.value)||0.7});
    $('#setTopP').onchange = e => saveSettings({topP:parseFloat(e.target.value)||0.9});
    $('#setMax').onchange = e => saveSettings({maxTokens:parseInt(e.target.value,10)||512});
    $('#setTemplate').onchange = e => saveSettings({template:e.target.value});
    $('#setSystem').onchange = e => saveSettings({systemPrompt:e.target.value});
    $('#setSpeakReplies').onchange = e => { S.settings.speakReplies = e.target.checked; saveSettings({speakReplies: e.target.checked}); if (!e.target.checked) call('stopSpeak'); };
    loadVoiceOptions();
    $('#setVoice').onchange = e => {
      const name = e.target.value || '';
      S.settings.ttsVoice = name; saveSettings({ttsVoice: name});
      call('setVoice', name);
    };
    $('#voiceTest').onclick = () => call('speak', 'Hello! This is my new voice.');
    $('#setCtx').onchange = e => saveSettings({ctx:parseInt(e.target.value,10)||4096});
    $('#setThreads').onchange = e => saveSettings({threads:parseInt(e.target.value,10)||4});
    $('#setImageBackend').onchange = e => saveSettings({imageBackend:e.target.value});
    $('#setFocus').onchange = e => toggleFocus();
    $('#engineInstallBtn').onclick = () => { toast('Installing engine…'); call('installEngine'); };
    $('#unloadModelBtn').onclick = () => call('unloadModel');
    $('#resetOb').onclick = () => { call('resetOnboarding'); S.settings.onboarded=false; showOnboarding(0); };
  }
  // ---------- benchmark ----------
  function renderBenchmarkCard() {
    let card = $('#benchCard');
    if (!card) {
      card = document.createElement('div');
      card.id = 'benchCard';
      card.className = 'setting-card';
      card.style.marginTop = '18px';
      $('#screen-models .models-scroll').appendChild(card);
    }
    const r = S.lastBench;
    card.innerHTML = `
      <h3>Benchmark</h3>
      <p>Measure local model speed on this device. Runs a short coding prompt.</p>
      <div style="display:flex;gap:10px;flex-wrap:wrap;margin-bottom:12px">
        <button class="primary-btn" id="runBenchBtn"><svg class="ico"><use href="#i-play"/></svg> Run benchmark</button>
        <button class="ghost-btn" id="shareBenchBtn" ${r?'':'disabled'}><svg class="ico"><use href="#i-share"/></svg> Share result</button>
      </div>
      <div id="benchResults">${r ? benchResultsHtml(r) : '<div class="tiny">No benchmark yet. Load a model and run it.</div>'}</div>`;
    $('#runBenchBtn').onclick = () => {
      if (!S.server.running) { toast('Load a GGUF model first'); return; }
      $('#benchResults').innerHTML = '<div class="tiny">Running benchmark…</div>';
      call('benchmark');
    };
    $('#shareBenchBtn').onclick = () => {
      if (!S.lastBench) return;
      const r=S.lastBench;
      const text = `VenomStudio benchmark\nModel: ${r.model||S.server.name||'unknown'}\nTokens/sec: ${Number(r.tokPerSec||0).toFixed(1)}\nTime to first token: ${r.ttftMs||0} ms\nPrompt eval: ${Number(r.promptPerSec||0).toFixed(1)} tok/s\nTokens: ${r.tokens||0}\nRAM used: ${r.ramUsedMb||'?'} MB / ${r.ramTotalMb||'?'} MB\nDevice: ${S.device?.model||'Android'}\nOffline local inference`;
      call('share', text);
    };
  }
  function benchResultsHtml(r) {
    const item = (label,val,sub) => `<div style="padding:16px;border-radius:16px;border:1px solid var(--line);background:rgba(255,255,255,.04);min-width:140px;flex:1"><div class="tiny" style="margin-bottom:6px">${esc(label)}</div><div style="font-size:26px;font-weight:800;letter-spacing:-.02em">${esc(val)}</div>${sub?`<div class="tiny" style="margin-top:6px">${esc(sub)}</div>`:''}</div>`;
    return `<div style="display:flex;gap:10px;flex-wrap:wrap">
      ${item('Tokens/sec', Number(r.tokPerSec||0).toFixed(1), 'generation speed')}
      ${item('Time to first token', (r.ttftMs||0)+' ms', 'prompt latency')}
      ${item('Prompt eval', Number(r.promptPerSec||0).toFixed(1)+' t/s', (r.promptTokens||0)+' prompt tokens')}
      ${item('RAM used', (r.ramUsedMb||'?')+' MB', 'of '+(r.ramTotalMb||'?')+' MB total')}
    </div>
    <div class="tiny" style="margin-top:10px">Model: ${esc(r.model||S.server.name||'')} · ${r.tokens||0} tokens · ${((r.totalMs||0)/1000).toFixed(1)}s</div>`;
  }

  // ---------- minecraft chats (device storage) ----------
  const MC_KEY = 'vs_mc_chat';
  const MC_GROUPS = [
    ['worlds', 'Worlds', '#i-folder'],
    ['resourcePacks', 'Resource packs', '#i-image'],
    ['behaviorPacks', 'Behavior packs', '#i-file'],
    ['addons', 'Addons / saved worlds', '#i-download'],
    ['mods', 'Mods & plugins', '#i-puzzle'],
    ['settings', 'World settings', '#i-settings']
  ];

  function loadMc() {
    S.mc.chats = listChatsFromDir(MC_CHAT_DIR);
    if (!S.mc.chats.length) {
      // migrate legacy localStorage mc chats into device storage
      try {
        const old = JSON.parse(localStorage.getItem(MC_KEY) || '[]') || [];
        if (old.length) {
          for (const c of old) saveMcChatToFile(c);
          S.mc.chats = listChatsFromDir(MC_CHAT_DIR);
          localStorage.removeItem(MC_KEY);
        }
      } catch {}
    }
    if (!S.mc.activeMcId && !S.mc.chats.length) {
      const c = newChatObj('mc', 'New Minecraft chat', []);
      saveMcChatToFile(c);
      S.mc.chats = listChatsFromDir(MC_CHAT_DIR);
    }
    if (!S.mc.activeMcId && S.mc.chats.length) S.mc.activeMcId = S.mc.chats[0].id;
    renderMcChatCount();
  }

  function saveMcChatToFile(chat) {
    call('createDir', MC_CHAT_DIR);
    call('writeFile', MC_CHAT_DIR + '/' + chat.id + '.json', JSON.stringify(chat));
  }

  function persistMcChat() {
    if (!S.mc.activeMcId) return;
    const c = S.mc.chats.find(x=>x.id===S.mc.activeMcId);
    if (!c) return;
    c.messages = (S.mc.messages||[]).slice(-80);
    c.title = titleFrom(c.messages);
    c.updated = Date.now();
    saveMcChatToFile(c);
    S.mc.chats = listChatsFromDir(MC_CHAT_DIR);
    renderMcChatCount();
  }

  function renderMcChatCount() {
    const n = (S.mc.chats||[]).length;
    const b = $('#mcChatCount'); if (b) b.textContent = n + (n===1?' chat':' chats');
    const l = $('#mcChatListCount'); if (l) l.textContent = n + (n===1?' chat':' chats');
  }

  function renderMinecraft() {
    const inp = $('#mcPath');
    if (inp && document.activeElement !== inp) inp.value = S.mc.path || S.settings.workspace || '';
    const lbl = $('#mcSourceLabel');
    if (lbl) lbl.textContent = S.mc.path ? basename(S.mc.path) : 'no source';
    renderMcReport();
    renderMcChatList();
    renderMcChatCount();
  }

  function renderMcReport() {
    const box = $('#mcReport'); if (!box) return;
    const r = S.mc.report;
    if (!r || !r.ok) {
      box.innerHTML = r && r.error
        ? `<div class="mc-report"><div class="mc-summary">⚠️ ${esc(r.error)}</div></div>`
        : '';
      return;
    }
    const models = Array.isArray(r.aiModels) ? r.aiModels : [];
    const mc = r.minecraft || {};
    const modelHtml = models.length
      ? models.map(m => {
          const det = Array.isArray(m.details) ? m.details : [];
          return `<div class="mc-model">
            <div class="mc-model-top">
              <strong>${esc(m.name || 'model')}</strong>
              <span class="badge ${String(m.format||'').toUpperCase()==='GGUF'?'gguf':'litert'}">${esc(m.format || 'model')}</span>
            </div>
            <div class="mc-kv">
              <span><b>${esc(m.sizeText || fmtBytes(m.size || 0))}</b> size</span>
              ${det.map(d => `<span>${esc(d.label)}: <b>${esc(String(d.value))}</b></span>`).join('')}
            </div>
          </div>`;
        }).join('')
      : `<div class="mc-summary">No AI model files were found in this source.</div>`;

    const groupHtml = MC_GROUPS
      .filter(g => Array.isArray(mc[g[0]]) && mc[g[0]].length)
      .map(g => `<div class="mc-group">
          <h4><svg class="ico"><use href="${g[2]}"/></svg>${g[1]}<span class="count">${mc[g[0]].length}</span></h4>
          <ul>${mc[g[0]].slice(0, 40).map(p => `<li>${esc(p)}</li>`).join('')}</ul>
        </div>`).join('');

    const other = Array.isArray(r.other) ? r.other : [];
    box.innerHTML = `<div class="mc-report">
      <div class="mc-summary">${esc(r.text || '')}</div>
      <div class="section-row"><h3>AI models</h3><span>${models.length} found</span></div>
      <div class="mc-report-models">${modelHtml}</div>
      <div class="section-row"><h3>Minecraft content</h3><span>${Number(mc.total || 0)} items</span></div>
      ${groupHtml || `<div class="mc-summary">No Minecraft worlds, packs or mods detected in this source.</div>`}
      <div class="section-row"><h3>Other files</h3><span>${Number(r.files || 0)} total</span></div>
      ${other.length ? `<div class="mc-group"><ul>${other.slice(0, 60).map(p => `<li>${esc(p)}</li>`).join('')}</ul></div>` : ''}
    </div>`;
  }

  function renderMcChatList() {
    const box = $('#mcChatsList'); if (!box) return;
    const chats = (S.mc.chats||[]).slice();
    if (!chats.length) {
      box.innerHTML = `<div class="empty-models" style="margin-top:8px"><svg class="ghost-big"><use href="#i-ghost"/></svg><h3>No Minecraft chats yet</h3><p>Tap + New Minecraft chat to start.</p></div>`;
      return;
    }
    let html='';
    for (const c of chats) {
      const active = c.id===S.mc.activeMcId;
      html += `<div class="chat-row ${active?'active':''}" data-mcchat="${esc(c.id)}">
        <svg class="ico"><use href="#i-cube"/></svg>
        <div class="grow"><strong>${esc(c.title||'New Minecraft chat')}</strong><span>${(c.messages||[]).length} messages · ${esc(relTime(c.updated))}</span></div>
        <button class="mini-btn del" data-mcchatdel="${esc(c.id)}" title="Delete"><svg class="ico"><use href="#i-trash"/></svg></button>
      </div>`;
    }
    box.innerHTML = html;
    box.querySelectorAll('[data-mcchat]').forEach(el=>el.onclick=(e)=>{
      if (e.target.closest('[data-mcchatdel]')) return;
      openMcChat(el.dataset.mcchat);
    });
    box.querySelectorAll('[data-mcchatdel]').forEach(b=>b.onclick=(e)=>{
      e.stopPropagation();
      const id=b.dataset.mcchatdel;
      confirmModal('Delete Minecraft chat?', 'This conversation will be removed from this phone.', ()=>{
        S.mc.chats = S.mc.chats.filter(x=>x.id!==id);
        try { call('deletePath', MC_CHAT_DIR + '/' + id + '.json'); } catch {}
        if (S.mc.activeMcId===id) { S.mc.activeMcId = S.mc.chats[0]?.id || null; S.mc.messages = []; }
        saveMcChatCountPersist(); renderMinecraft(); renderMcChatCount();
      });
    });
  }

  function saveMcChatCountPersist() {
    if (!S.mc.activeMcId) return;
    persistMcChat();
  }

  function openMcChat(id) {
    if (S.mc.messages && S.mc.messages.length) persistMcChat();
    const c = S.mc.chats.find(x=>x.id===id);
    if (!c) return;
    S.mc.activeMcId = id;
    S.mc.messages = c.messages || [];
    renderMcChatActive(); go('mcchat');
  }

  function newMcChat() {
    if (S.mc.messages && S.mc.messages.length) persistMcChat();
    const c = newChatObj('mc','New Minecraft chat',[]);
    saveMcChatToFile(c);
    S.mc.chats = listChatsFromDir(MC_CHAT_DIR);
    S.mc.activeMcId = c.id;
    S.mc.messages = [];
    persistMcChat(); renderMinecraft(); renderMcChatCount(); go('mcchat');
    setTimeout(()=>$('#mcInput').focus(), 120);
  }

  // ---------- minecraft active chat ----------
  function scrollMc() { const el = $('#mcChatScroll'); if (el) el.scrollTop = el.scrollHeight; }
  function autosizeMc() {
    const t = $('#mcInput'); if (!t) return;
    t.style.height = 'auto'; t.style.height = Math.min(200, t.scrollHeight) + 'px';
  }

  function renderMcChatActive() {
    const c = S.mc.chats.find(x=>x.id===S.mc.activeMcId);
    const titleEl = $('#mcActiveTitle'); if (titleEl) titleEl.textContent = c ? (c.title||'Minecraft chat') : 'Minecraft chat';
    const modelEl = $('#mcActiveModel');
    if (modelEl) modelEl.textContent = (S.server.running ? ('Model: ' + (S.server.name||'loaded')) : 'No model loaded')
      + ' · ' + (S.mc.path ? basename(S.mc.path) : 'no source');
    const mini = $('#mcReportMini');
    if (mini) {
      const r = S.mc.report;
      mini.innerHTML = (r && r.ok && r.text)
        ? `<div class="mc-summary" style="padding:10px 14px;font-size:12px;border-radius:10px">${esc(String(r.text).slice(0,900))}</div>`
        : `<div class="mc-summary" style="padding:10px 14px;font-size:12px;border-radius:10px;color:var(--muted)">No source loaded — pick a folder/zip above and tap Read model.</div>`;
    }
    const srcHint = $('#mcComposerSource');
    if (srcHint) srcHint.textContent = S.mc.path ? ('Source: ' + basename(S.mc.path)) : 'no source loaded';
    renderMcMsgList();
    autosizeMc();
    renderMcAttachChips();
  }

  function renderMcMsgList() {
    const list = $('#mcChatList'); if (!list) return;
    if (!S.mc.messages.length) {
      list.innerHTML = `<div class="welcome">
        <div class="hero-logo" style="width:64px;height:64px;border-radius:18px;background:rgba(126,227,154,.14);display:flex;align-items:center;justify-content:center">
          <svg class="ico" style="width:34px;height:34px;color:#7ee39a"><use href="#i-cube"/></svg>
        </div>
        <h2>Minecraft assistant</h2>
        <p>A separate chat for your worlds, addons and models. Pick a source above, tap Read model, then ask anything.</p>
        <div class="suggest">
          <button data-mcsuggest="Summarize what is in this Minecraft source."><strong>Summarize</strong><span>What did we just read?</span></button>
          <button data-mcsuggest="Describe the AI model in this folder and what it can do."><strong>About the model</strong><span>Explain the loaded model.</span></button>
          <button data-mcsuggest="List the worlds, packs and mods found and how to use them."><strong>List content</strong><span>Worlds, packs and mods.</span></button>
        </div>
      </div>`;
      list.querySelectorAll('[data-mcsuggest]').forEach(b => b.onclick = () => {
        $('#mcInput').value = b.dataset.mcsuggest; $('#mcInput').focus(); autosizeMc();
      });
      return;
    }
    list.innerHTML = S.mc.messages.map((m, i) => renderMcMsg(m, i)).join('');
    list.querySelectorAll('[data-mccopy]').forEach(b => b.onclick = () => {
      const m = S.mc.messages[+b.dataset.mccopy]; copyText(m?.content || '');
    });
    scrollMc();
  }

  function renderMcMsg(m, i) {
    const user = m.role === 'user';
    const avatar = user ? '' : `<div class="avatar"><svg class="ico"><use href="#i-cube"/></svg></div>`;
    const content = user ? `<p>${esc(m.content)}</p>`
      : (m.content ? renderMarkdown(m.content) : (m.streaming ? '<span class="muted">Thinking…</span>' : '<span class="muted">No response</span>'));
    const meta = !user && m.stats ? `<div class="meta"><span>${Number(m.stats.tokPerSec||0).toFixed(1)} tok/s</span><span>${m.stats.tokens||0} tokens</span></div>` : '';
    const actions = !user && !m.streaming ? `<div class="actions"><button data-mccopy="${i}"><svg class="ico" style="width:13px;height:13px"><use href="#i-copy"/></svg>Copy</button></div>` : '';
    return `<div class="msg ${user?'user':'assistant'}">${avatar}<div class="bubble">${content}${meta}${actions}</div></div>`;
  }

  function setMcGenerating(v) {
    S.mc.generating = v;
    const btn = $('#mcSend'); if (!btn) return;
    btn.classList.toggle('stop', v);
    btn.innerHTML = v ? '<svg class="ico"><use href="#i-stop"/></svg>' : '<svg class="ico"><use href="#i-spark"/></svg>';
  }

  function mcAnalyze() {
    const p = ($('#mcPath').value || '').trim();
    if (!p) { toast('Pick a folder or a zip first'); return; }
    S.mc.path = p;
    const st = $('#mcStatus'); if (st) st.textContent = 'Reading ' + p + ' …';
    $('#mcReport').innerHTML = '';
    call('minecraftScan', p);
  }

  function mcSystemPrompt() {
    let sys = 'You are the Minecraft assistant inside VenomStudio, a fully offline app. ' +
      'You help with Minecraft Java and Bedrock: worlds, resource packs, behavior packs, addons, ' +
      'mods, plugins, commands, redstone, farms, servers and modding. ' +
      'Be practical and specific. Use short lists and fenced code blocks only for actual commands, JSON or code; ' +
      'write greetings and normal explanations as plain text, never wrapped in a code block. ' +
      'Never suggest cloud services, accounts or API keys — everything runs on this phone.';
    const r = S.mc.report;
    if (r && r.ok && r.text) sys += '\n\nSource currently loaded:\n' + String(r.text).slice(0, 6000);
    if (S.settings.systemPrompt && S.settings.systemPrompt.trim()) {
      sys += '\n\nUser instructions:\n' + S.settings.systemPrompt.trim();
    }
    return sys;
  }

  function mcAttachSheet() {
    showSheet(`<h3>Add to Minecraft chat</h3><p>Attach local content to your next message. Everything stays on-device.</p>
      <div class="pick-card" data-mcatt="image"><svg class="pick-ico"><use href="#i-image"/></svg><strong>Photo / Image</strong><span>The model sees the image directly.</span></div>
      <div class="pick-card" data-mcatt="file"><svg class="pick-ico"><use href="#i-file-text"/></svg><strong>Document / File</strong><span>Text files are read into the prompt.</span></div>
      <div class="pick-card" data-mcatt="files"><svg class="pick-ico"><use href="#i-folder"/></svg><strong>From Files</strong><span>Attach any file from your workspace.</span></div>`);
    $$('#sheetRoot [data-mcatt]').forEach(el => el.onclick = () => {
      const a = el.dataset.mcatt;
      closeSheet();
      if (a==='image') call('pickChatImage');
      else if (a==='file') call('pickChatDocument');
      else if (a==='files') { S.mcAttachFromFile=true; go('files'); toast('Tap a file to attach it to Minecraft chat'); }
    });
  }

  function renderMcAttachChips() {
    const box = $('#mcAttachChips'); if (!box) return;
    if (!S.mc.mcAttachments.length) { box.innerHTML=''; box.classList.add('hidden'); return; }
    box.classList.remove('hidden');
    box.innerHTML = S.mc.mcAttachments.map((a,i)=>`<div class="att-chip">
      ${a.kind==='image' && a.dataUrl ? `<img src="${esc(a.dataUrl)}" alt="">` : '<svg class="ico"><use href="#i-file"/></svg>'}
      <span>${esc(a.name||'attachment')}</span>
      <button data-mcattdel="${i}">×</button>
    </div>`).join('');
    box.querySelectorAll('[data-mcattdel]').forEach(b=>b.onclick=()=>{ S.mc.mcAttachments.splice(+b.dataset.mcattdel,1); renderMcAttachChips(); });
  }

  function mcSend() {
    if (S.mc.generating) { call('stopChat'); return; }
    if (S.generating) { toast('Wait for the current reply to finish'); return; }
    const text = ($('#mcInput').value || '').trim();
    if (!text) return;
    if (!S.server.running) { toast('Load a model first (Models tab)'); go('models'); return; }
    $('#mcInput').value = ''; autosizeMc();
    S.mc.messages.push({role:'user', content:text, ts:now()});
    S.mc.messages.push({role:'assistant', content:'', ts:now(), streaming:true});
    persistMcChat(); renderMcMsgList(); setMcGenerating(true);

    const imgs = S.mc.mcAttachments.filter(a=>a.kind==='image' && a.dataUrl).map(a=>a.dataUrl);
    const docs = S.mc.mcAttachments.filter(a=>a.kind==='file' && a.text && a.text.trim());
    const ctx = Math.max(1024, Number(S.settings.ctx) || 4096);
    let maxOut = Number(S.settings.maxTokens ?? 512);
    maxOut = Math.max(64, Math.min(maxOut, Math.max(128, Math.floor(ctx * 0.45))));
    const promptBudget = Math.max(256, ctx - maxOut - 96);
    let sys = clipTokens(mcSystemPrompt(), Math.max(180, Math.floor(promptBudget * 0.35)));
    if (docs.length) {
      const docsBudget = Math.max(80, Math.floor(promptBudget * 0.25));
      sys += '\n\nAttached files:\n' + clipTokens(docs.map(a=>`--- ${a.name} ---\n${a.text}`).join('\n\n'), docsBudget);
    }
    const mcLangRule = replyLanguageDirective();
    if (mcLangRule) sys += '\n\n' + mcLangRule;
    S.mc.mcAttachments = [];
    renderMcAttachChips();

    let historyBudget = Math.floor(promptBudget * 0.45);
    const history = [];
    const histAll = S.mc.messages.filter(m => !m.streaming);
    for (let i = histAll.length - 1; i >= 0; i--) {
      const m = histAll[i];
      const cost = estimateTokens(m.content) + 12;
      if (cost > historyBudget) break;
      historyBudget -= cost;
      history.unshift({role:m.role, content:m.content});
    }
    if (!history.length) history.push({role:'user', content:text});
    appendLanguageReminder(history, true);
    const req = {
      messages: history,
      temp: Number(S.settings.temp ?? 0.7),
      topP: Number(S.settings.topP ?? 0.9),
      maxTokens: maxOut,
      ctx: ctx,
      template: S.settings.template || 'auto',
      systemPrompt: sys,
      model: S.server.name || '',
      images: imgs
    };
    call('chat', JSON.stringify(req));
  }

  function mcAppendToken(text) {
    const last = S.mc.messages[S.mc.messages.length - 1];
    if (!last || last.role !== 'assistant') return;
    last.content += text;
    const bubbles = $$('#mcChatList .msg.assistant');
    const b = bubbles[bubbles.length - 1];
    if (b) {
      const body = b.querySelector('.bubble');
      if (body) body.innerHTML = renderMarkdown(last.content || '');
      scrollMc();
    } else renderMcMsgList();
  }

  function mcFinish(stats) {
    const last = S.mc.messages[S.mc.messages.length - 1];
    if (last && last.role === 'assistant') { last.streaming = false; last.stats = stats || last.stats; }
    setMcGenerating(false);
    persistMcChat(); renderMcMsgList();
  }

  function mcError(message) {
    const last = S.mc.messages[S.mc.messages.length - 1];
    if (last && last.role === 'assistant') {
      last.content = (last.content ? last.content + '\n\n' : '') + '⚠️ ' + (message || 'Error');
      last.streaming = false;
    }
    setMcGenerating(false);
    persistMcChat(); renderMcMsgList();
    toast(message || 'Chat error');
  }

  function toggleVoice() {
    const mb = $('#micBtn');
    if (S.voice.listening) {
      S.voice.listening = false;
      call('stopVoiceInput');
      if (mb) { mb.classList.remove('live'); mb.title = 'Voice input (offline)'; }
      const inp = $('#chatInput'); if (inp) inp.placeholder = 'Ask your local model…';
      return;
    }
    S.voice.base = ($('#chatInput').value || '').trim();
    S.voice.listening = true;
    if (mb) { mb.classList.add('live'); mb.title = 'Stop voice input'; }
    const inp = $('#chatInput'); if (inp) inp.placeholder = 'Listening… speak now';
    call('startVoiceInput');
  }

  // ---------- native events ----------
  window.VS = {
    handleBack() {
      if (S.voice && S.voice.listening) {
        S.voice.listening = false; call('stopVoiceInput');
        const b=$('#micBtn'); if(b){ b.classList.remove('live'); b.title='Voice input (offline)'; }
        const inp=$('#chatInput'); if(inp) inp.placeholder='Ask your local model…';
        return true;
      }
      if ($('#sheetRoot').innerHTML.trim()) { closeSheet(); return true; }
      if ($('#modalRoot').innerHTML.trim()) { closeModal(); return true; }
      if (S.addMenu) { toggleAddMenu(); return true; }
      if ($('#sidebar').classList.contains('open')) { closeSidebar(); return true; }
      if (S.screen === 'chat') { go('chatlist'); return true; }
      if (S.screen === 'mcchat') { go('minecraft'); return true; }
      if (S.screen !== 'chatlist') { go('chatlist'); return true; }
      return false;
    },
    native(jsonStr) {
      let e; try { e = JSON.parse(jsonStr); } catch { return; }
      const t = e.type;
      if (t === 'githubImported') {
        const kind = e.kind || 'skill';
        const items = e.items || [];
        if (kind === 'plugin') { S.plugins = [...items, ...S.plugins.filter(p=>!items.find(i=>i.id===p.id))]; saveUserPlugins(); renderPlugins(); }
        else { S.skills = [...items, ...S.skills.filter(p=>!items.find(i=>i.id===p.id))]; saveUserSkills(); renderSkills(); }
        closeModal(); toast(`Imported ${items.length} ${kind}(s) from ${e.repo||'GitHub'}`); return;
      }
      if (t === 'githubError') { const st=document.getElementById('ghImportStatus'); if(st) st.textContent = e.message||'Import failed'; const gb=document.getElementById('ghImportGo'); if(gb){ gb.disabled=false; gb.textContent='Import'; } toast(e.message||'Import failed'); return; }
      switch (t) {
        case 'ttsVoices':
          if (S._voiceFill) { const f = S._voiceFill; S._voiceFill = null; f(Array.isArray(e.voices) ? e.voices : []); }
          break;
        case 'wifeyAssetPicked':
          S.wifey.asset = e.path || '';
          S.wifey.assetMode = e.mode || 'file';
          S.wifey.importMode = S.wifey.assetMode;
          S.wifey.preview = e.preview || '';
          S.wifey.info = e.info || null;
          S.wifey._probeError = '';
          if (S.wifey.assetMode === 'sheet') {
            const o = e.options || {};
            S.wifey.assetOptions = {
              cols: Math.max(1, Math.min(64, parseInt(o.cols, 10) || 4)),
              rows: Math.max(1, Math.min(64, parseInt(o.rows, 10) || 4)),
              fps: Math.max(1, Math.min(60, parseInt(o.fps, 10) || 8)),
              frames: Math.max(0, Math.min(300, parseInt(o.frames, 10) || 0))
            };
          } else if (S.wifey.assetMode === 'sequence') {
            const o = e.options || {};
            S.wifey.assetOptions = { fps: Math.max(1, Math.min(60, parseInt(o.fps, 10) || 8)) };
          } else {
            S.wifey.assetOptions = {};
          }
          if (S.screen === 'wifey') renderWifey();
          break;
        case 'wifeyAssetProbe':
          if (e.token && e.token === S.wifey._probeToken) {
            if (e.ok) {
              S.wifey.preview = e.preview || S.wifey.preview;
              S.wifey.info = e.info || null;
              S.wifey._probeError = '';
            } else {
              S.wifey.info = null;
              S.wifey._probeError = T('Could not read that animation');
            }
            if (S.screen === 'wifey') wifeyRefreshPreviewDom();
          }
          break;
        case 'chatAttachment':
          if (S.mcAttachFromFile) {
            S.mcAttachFromFile=false;
            S.mc.mcAttachments.push(e);
            renderMcAttachChips();
            toast('Added to Minecraft chat: ' + (e.name||'attachment'));
            break;
          }
          S.attachments.push(e);
          renderAttachmentChips();
          toast('Added: ' + (e.name||'attachment'));
          if (e.kind==='image' && !(S.server.running && S.server.vision)) {
            setTimeout(()=>toast('Tip: images need a Vision model — download SmolVLM in Models.'), 900);
          }
          break;
        case 'toast': toast(e.message || ''); break;
        case 'permission':
          toast(e.granted ? 'Storage access granted' : 'Storage access not granted');
          if ($('#obPermState') || $('#onboarding').classList.contains('hidden')===false) renderOnboarding();
          break;
        case 'settingsSaved': break;
        case 'workspaceChanged':
          S.settings.workspace = e.workspace || S.settings.workspace;
          $('#projectName').textContent = projectLabel(S.settings.workspace);
          refreshFiles(); refreshTree(); refreshGitSummary();
          break;
        case 'engineProgress': {
          const pct = e.total ? Math.round((e.done/e.total)*100) : 0;
          const bar = $('#engBar'); if (bar) bar.style.width = pct+'%';
          const lbl = $('#engLabel'); if (lbl) lbl.textContent = 'Installing… ' + (e.file||'');
          const p = $('#engPct'); if (p) p.textContent = pct+'%';
          const log = $('#engLog'); if (log) { log.textContent += (log.textContent?'\n':'') + (e.file||''); log.scrollTop = log.scrollHeight; }
          break;
        }
        case 'engineDone':
          S.engine.installed = true; S.engine.git = !!e.git;
          toast('Engine installed');
          if (!$('#onboarding').classList.contains('hidden')) { obStep=4; renderOnboarding(); }
          updateEngineMini(); if (S.screen==='settings') renderSettings();
          if (S.screen === 'image') { refreshImageDeviceInfo(); refreshImageMemory(); }
          break;
        case 'engineError':
          toast('Engine install failed: ' + (e.message||''));
          { const b=$('#obInstall'); if(b){ b.disabled=false; b.textContent='Retry install'; } }
          { const log=$('#engLog'); if(log) log.textContent += '\nError: '+(e.message||''); }
          break;
        case 'modelsChanged':
          S.models = e.models || jcall('listModels') || S.models;
          if (S.screen === 'models') renderModels();
          renderCatalog(); renderModelPill();
          if (S.screen === 'image') loadImageStudio();
          break;
        case 'modelLoad': {
          const log = $('#loadLog'); if (log) log.textContent = (e.status||'Loading…') + (e.percent?` (${e.percent}%)`:'');
          break;
        }
        case 'modelLoaded':
          S.server = {running:true, name:e.name||'', path:e.path||'', runtime:e.runtime||'', vision:!!e.vision};
          S.settings.modelPath = e.path||'';
          if (e.ctx) S.settings.ctx = Number(e.ctx);
          if (e.threads) S.settings.threads = Number(e.threads);
          saveChat();
          renderModelPill(); renderModels();
          closeModal(); closeSheet();
          toast('Model loaded: ' + (e.name||''));
          refreshStorage();
          break;
        case 'modelError':
          { const log=$('#loadLog'); if(log) log.textContent = 'Error: '+(e.message||'Failed'); }
          { const ok=$('#modalOk'); if(ok){ ok.disabled=false; ok.textContent='Load model'; } }
          { const st = jcall('serverStatus'); if (st && typeof st === 'object') { S.server = st; renderModelPill(); renderModels(); } }
          toast(e.message || 'Could not load model');
          break;
        case 'modelUnloaded':
          S.server = {running:false,name:'',path:''};
          renderModelPill(); renderModels(); toast('Model unloaded');
          break;
        case 'voiceState': {
          const st = e.state || 'idle';
          const inputLive = st==='starting' || st==='listening' || st==='speaking' || st==='processing';
          S.voice.listening = inputLive;
          const mb = $('#micBtn'); if (mb) {
            mb.classList.toggle('live', inputLive);
            mb.title = inputLive ? 'Stop voice input' : 'Voice input (offline)';
          }
          const sb = $('#speakStopBtn'); if (sb) sb.style.display = (st==='speaking_reply') ? 'flex' : 'none';
          const inp = $('#chatInput');
          if (inp) {
            if (inputLive) inp.placeholder = st==='processing' ? 'Transcribing…' : (st==='speaking' ? 'Hearing you…' : 'Listening… speak now');
            else inp.placeholder = 'Ask your local model…';
          }
          break;
        }
        case 'voicePartial': {
          const inp = $('#chatInput');
          if (inp) {
            const base = S.voice.base ? S.voice.base.replace(/\s+$/,'') + ' ' : '';
            inp.value = base + (e.text || '');
            autosizeChat();
          }
          break;
        }
        case 'voiceResult': {
          S.voice.listening = false;
          const mb = $('#micBtn'); if (mb) { mb.classList.remove('live'); mb.title = 'Voice input (offline)'; }
          const sb = $('#speakStopBtn'); if (sb) sb.style.display = 'none';
          const inp = $('#chatInput');
          if (inp) {
            const base = S.voice.base ? S.voice.base.replace(/\s+$/,'') + ' ' : '';
            inp.value = base + (e.text || '');
            autosizeChat();
            inp.focus();
            inp.placeholder = 'Ask your local model…';
            localStorage.setItem('vs_draft', inp.value);
            toast('Voice captured — edit or tap send');
          }
          break;
        }
        case 'voiceError': {
          S.voice.listening = false;
          const mb = $('#micBtn'); if (mb) { mb.classList.remove('live'); mb.title = 'Voice input (offline)'; }
          const sb = $('#speakStopBtn'); if (sb) sb.style.display = 'none';
          const inp = $('#chatInput'); if (inp) inp.placeholder = 'Ask your local model…';
          toast(e.message || 'Voice input failed');
          break;
        }
        case 'chatToken':
          if (S.mc.generating) { mcAppendToken(e.text || ''); break; }
          appendToken(e.text || '');
          break;
        case 'chatStats':
          if (S.mc.generating) break;
          renderStats(e);
          break;
        case 'chatDone':
          if (S.mc.generating) { mcFinish(e); break; }
          finishChat(e);
          break;
        case 'chatError':
          if (S.mc.generating) { mcError(e.message || 'Error'); break; }
          setGenerating(false);
          { const last=S.messages[S.messages.length-1]; if(last && last.role==='assistant' && !last.content) last.content = '⚠️ ' + (e.message||'Error'); else if(last && last.role==='assistant') last.content += '\n\n⚠️ ' + (e.message||'Error'); last && (last.streaming=false); }
          saveChat(); renderChat(); toast(e.message || 'Chat error');
          break;
        case 'download': {
          if (e.state === 'cancelled') {
            S.downloads = S.downloads.filter(d=>d.id!==e.id);
            try { call('removeDownload', e.id); } catch (_) {}
            renderDownloads();
            toast('Download cancelled');
            break;
          }
          const idx = S.downloads.findIndex(d=>d.id===e.id);
          if (idx>=0) S.downloads[idx]=e; else S.downloads.unshift(e);
          if (e.state==='done') { toast('Downloaded: ' + e.name); refreshModels(); refreshStorage(); loadImageStudio(e.name); }
          if (e.state==='error') toast('Download failed: ' + (e.error||''));
          renderDownloads();
          break;
        }
        case 'pickedModel':
          showPickedModelSheet(e);
          break;
        case 'importProgress': {
          const log = $('#importLog'); if (log) {
            const pct = e.total ? Math.round((e.done/e.total)*100) : 0;
            log.textContent = `Copying ${e.name||'model'}… ${pct}% (${fmtBytes(e.done)} / ${fmtBytes(e.total)})`;
          }
          break;
        }
        case 'modelAdded':
          closeModal(); closeSheet();
          toast('Model added: ' + (e.name||''));
          refreshModels(); renderModels(); renderCatalog(); refreshStorage();
          loadImageStudio(e.name);
          break;
        case 'importError':
          { const log=$('#importLog'); if(log) log.textContent = 'Error: ' + (e.message||'Import failed'); }
          toast(e.message||'Import failed');
          break;
        case 'pickedFolder': {
          const inp = $('#obWorkspace'); if (inp) inp.value = e.path || inp.value;
          if (e.path) { call('setWorkspace', e.path); S.settings.workspace=e.path; $('#projectName').textContent=projectLabel(e.path); }
          break;
        }
        case 'pickedMinecraft':
          if (e.path) {
            S.mc.path = e.path;
            const inp = $('#mcPath'); if (inp) inp.value = e.path;
            renderMinecraft();
            mcAnalyze();
          }
          break;
        case 'minecraftScan':
          if (e.ok) {
            S.mc.report = e;
            const st = $('#mcStatus');
            if (st) st.textContent = `Read ${e.files} files · ${e.sizeText} · ${e.ms} ms`;
            renderMcReport();
            const models = Array.isArray(e.aiModels) ? e.aiModels.length : 0;
            toast(models ? `Found ${models} AI model${models>1?'s':''}` : 'Source read — no model file inside');
          } else {
            const st = $('#mcStatus'); if (st) st.textContent = 'Error: ' + (e.error || 'Could not read source');
            toast(e.error || 'Could not read that source');
          }
          break;
        case 'pickedFile':
          if (e.path) openFile(e.path);
          break;
        case 'background':
          if (e.dataUrl) { setBackground(e.dataUrl); S.settings.bgImage=e.path||'1'; S.settings.theme='custom'; saveSettings({bgImage:e.path||'1',theme:'custom'}); applyTheme(); if(S.screen==='settings') renderSettings(); }
          else { setBackground(''); S.settings.bgImage=''; saveSettings({bgImage:''}); applyTheme(); if(S.screen==='settings') renderSettings(); }
          break;
        case 'hfResults':
          renderHfResults(e);
          break;
        case 'hfFiles':
          renderHfFiles(e);
          break;
        case 'hfError':
          { const box=$('#hfResults'); if(box) box.innerHTML = `<div class="tiny" style="padding:12px;color:#ffb0b0">${esc(e.message||'Search failed')}</div>`; }
          toast(e.message||'Hugging Face error');
          break;
        case 'linuxProgress': {
          const pct = Number(e.percent || 0);
          const last = S.linux._last || 0;
          if (pct >= 100 || pct - last >= 20) {
            S.linux._last = pct;
            termAppend(`  ${pct}% ${e.file || ''}`.trim());
          }
          break;
        }
        case 'linuxDone': {
          S.linux.installed = true; S.linux.busy = false; S.linux.mode = 'linux'; S.linux._last = 0;
          call('setShellMode', 'linux');
          renderTermMode();
          termAppend('Termux environment ready — commands now run inside Termux.');
          termAppend('Tip: pkg install python git · bash --version');
          toast('Linux environment ready');
          break;
        }
        case 'linuxError': {
          S.linux.busy = false;
          renderTermMode();
          termAppend('Linux setup failed: ' + (e.message || 'unknown error'));
          toast('Linux setup failed');
          break;
        }
        case 'shellMode':
          if (S.linux) { S.linux.mode = e.mode === 'linux' ? 'linux' : 'android'; renderTermMode(); }
          break;
        case 'shellOutput': {
          const term = S.termTabs.find(x=>x.id===e.tab) || S.termTabs.find(x=>x.id===S.activeTerm) || S.termTabs[0];
          if (term) { term.out += e.line + '\n'; if (term.out.length > 120000) term.out = term.out.slice(-90000); }
          if (term && term.id === S.activeTerm) { $('#termOutput').textContent = term.out; $('#termOutput').scrollTop = $('#termOutput').scrollHeight; }
          break;
        }
        case 'shellDone': {
          const term = S.termTabs.find(x=>x.id===e.tab) || S.termTabs.find(x=>x.id===S.activeTerm) || S.termTabs[0];
          if (term) { term.out += `[exit ${e.code}]\n`; if (e.cwd) term.cwd = e.cwd; }
          renderTerm();
          break;
        }
        case 'agentExecDone': {
          const r = S._agentPending && S._agentPending[e.id];
          if (r) { delete S._agentPending[e.id]; r(e); }
          break;
        }
        case 'gitOutput':
          appendGit(e.line||'');
          break;
        case 'gitDone':
          appendGit(`[exit ${e.code}]`);
          if (!S._gitKeep && S._gitNext) { const n=S._gitNext; S._gitNext=null; n(); }
          else { S._gitNext=null; S._gitKeep=false; }
          refreshGitSummary();
          break;
        case 'gitSummary':
          renderGitSummary(e);
          break;
        case 'benchmarkResult':
          S.lastBench = e;
          renderBenchmarkCard();
          toast('Benchmark complete');
          break;
        case 'benchmarkError':
          $('#benchResults').innerHTML = `<div class="tiny" style="color:#ffb0b0">${esc(e.message||'Benchmark failed')}</div>`;
          toast(e.message||'Benchmark failed');
          break;
        case 'imageStart':
          S.image.lastProgMs = 0;
          renderImageProgress({ percent:0, step:0, totalSteps:Number($('#imageSteps')?.value||20), elapsedMs:0, width:Number($('#imageWidth')?.value||512), height:Number($('#imageHeight')?.value||512), phase:'loading', message:'Loading model...' });
          break;
        case 'imageProgress': {
          const now = Date.now();
          const prog = Object.assign({}, S.image.prog || {}, e || {});
          // keep known totals/dims when event omits them
          if (!prog.totalSteps) prog.totalSteps = (S.image.prog&&S.image.prog.totalSteps) || Number($('#imageSteps')?.value||20);
          if (!prog.width) prog.width = (S.image.prog&&S.image.prog.width) || Number($('#imageWidth')?.value||512);
          if (!prog.height) prog.height = (S.image.prog&&S.image.prog.height) || Number($('#imageHeight')?.value||512);
          if (prog.percent == null && prog.totalSteps > 0 && prog.step > 0) prog.percent = Math.min(100, Math.round((prog.step / prog.totalSteps) * 100));
          if (prog.throttled) { const tb=$('#imageThermalBadge'); if (tb){ tb.classList.remove('hidden'); tb.textContent='THROTTLED'; } }
          const important = prog.phase === 'done' || prog.phase === 'decoding' || prog.phase === 'loading' || prog.percent === 100 || (prog.step && prog.step === prog.totalSteps);
          if (!important && (now - (S.image.lastProgMs||0)) < 500) { S.image.prog = prog; break; }
          S.image.lastProgMs = now;
          S.image.prog = prog;
          renderImageProgress(prog);
          break;
        }
        case 'imageDone':
          if (e.cancelled) {
            imageGenerationDone({stopped:true, keep:true});
            toast('Image generation stopped');
            const rb=$('#imageRetry'); if (rb && S.image._lastReq) rb.style.display='';
            break;
          }
          {
            const secs = Math.round((Number(e.ms)||0)/1000);
            S.image.prog = Object.assign({}, S.image.prog||{}, { percent:100, step:Number(e.steps|| (S.image.prog&&S.image.prog.totalSteps) || 0), totalSteps:Number(e.steps|| (S.image.prog&&S.image.prog.totalSteps) || 0), elapsedMs:Number(e.ms||0), width:e.width, height:e.height });
            imageGenerationDone({done:true, keep:true, doneMessage:'Done in ' + secs + 's'});
            toast('Image generated in ' + secs + 's');
            if (e.path) {
              pushImageHistory({path:e.path, name:e.name||'', prompt:(S.image._lastReq&&S.image._lastReq.prompt)||'', ms:e.ms||0, w:e.width, h:e.height, ts:Date.now()});
            }
            refreshImageMemory();
            refreshImageThermal();
            const rb=$('#imageRetry'); if (rb) rb.style.display='none';
            if (e.dataUrl) previewImageData(e.dataUrl, e.name);
          }
          break;
        case 'imageError': {
          const msg = e.message || 'failed';
          const b = (S.settings.imageBackend||'auto').toLowerCase();
          const gpuMode = b!=='cpu';
          const gpuFail = gpuMode && /gpu|oom|out of memory|alloc|vulkan|opencl|metal|backend|device|memory/i.test(msg);
          if (gpuFail && !S.image._gpuFallbackTried) {
            S.image._gpuFallbackTried = true;
            const di = S.image.device || {};
            const next = (b==='opencl' && di.vulkanAvailable && di.vulkanDevice) ? 'vulkan' : 'cpu';
            S.settings.imageBackend = next;
            saveSettings({imageBackend:next});
            renderImageBackendStatus();
            refreshImageDeviceInfo();
            if ($('#imageBackend')) $('#imageBackend').value=next;
            toast(next==='vulkan' ? 'OpenCL failed, switching to Vulkan GPU — retrying' : 'GPU failed, switched to CPU — retrying');
            S.image.generating = false;
            $('#imageGenerate')?.classList.remove('hidden');
            $('#imageCancel')?.classList.add('hidden');
            setTimeout(() => { if (!S.image.generating) generateImage(); }, 300);
            break;
          }
          S.image._gpuFallbackTried = false;
          S.image.prog = Object.assign({}, S.image.prog||{}, { error: msg });
          imageGenerationDone({error: msg, keep:true});
          const rb=$('#imageRetry'); if (rb && S.image._lastReq) rb.style.display='';
          refreshImageMemory(); refreshImageThermal();
          toast('Image error: ' + msg);
          break;
        }
        case 'imageGalleryChanged':
          S.image.gallery = jcall('imageGallery') || [];
          renderImageStudio();
          break;
        case 'focusChanged':
          S.settings.focus = !!e.on;
          renderFocusBanner();
          if ($('#imageFocus')) $('#imageFocus').checked = !!e.on;
          break;
        case 'onboardingReset':
          showOnboarding(0);
          break;
        case 'resumed': {
          const wasOk = !!S.wifey.overlayOk;
          S.wifey.overlayOk = !!e.overlay;
          if (S.screen === 'wifey') renderWifey();
          if (S.wifey.overlayOk) {
            const shown = getWifeyes().filter(w => w.shown);
            if (shown.length && !wasOk) { try { call('syncWifeyes'); } catch (err) {} }
          }
          if (S.screen === 'monitor') monitorHudRefresh();
          break;
        }
      }
    }
  };

  function showPickedModelSheet(e) {
    const fmt = e.format || 'Unknown';
    const name = e.name || 'model';
    showSheet(`<h3>Add local model</h3>
      <p>Selected file from your phone. It will be copied into your workspace models folder.</p>
      <label class="field-label">Model name</label>
      <input id="importName" type="text" value="${esc(name)}">
      <div style="display:flex;gap:8px;flex-wrap:wrap;margin:12px 0">
        <span class="badge ${fmt==='GGUF'?'gguf':'litert'}">${esc(fmt)}</span>
        <span class="tiny">${esc(e.sizeText || fmtBytes(e.size||0))}</span>
      </div>
      <div class="tiny" style="margin-bottom:8px">Target: ${esc((S.settings.workspace||'/storage/emulated/0/VenomStudio') + '/models/')}</div>
      <div class="mini-log" id="importLog">Ready to import.</div>
      <div class="row" style="margin-top:16px"><button class="ghost-btn" id="sheetCancel">Cancel</button><button class="primary-btn" id="sheetOk">Add</button></div>`);
    $('#sheetCancel').onclick = closeSheet;
    $('#sheetOk').onclick = () => {
      const n = $('#importName').value.trim() || name;
      $('#sheetOk').disabled = true; $('#sheetOk').textContent = 'Importing…';
      $('#importLog').textContent = 'Copying…';
      call('addPickedModel', e.uri || '', n);
    };
  }

  window.addEventListener('error', (ev) => {
    try {
      document.getElementById('app').classList.remove('hidden');
      document.getElementById('onboarding').classList.add('hidden');
      toast('UI error: ' + (ev.message || 'unknown'));
    } catch (e) {}
  });

  // ---------- attachments ----------
  function openAttachSheet() {
    showSheet(`<h3>Add to Chat</h3><p>Attach local content to your next message. Everything stays on-device.</p>
      <div class="pick-card" data-att="camera"><svg class="pick-ico"><use href="#i-camera"/></svg><strong>Camera Photo</strong><span>Take a photo with your camera to attach directly to the chat.</span></div>
      <div class="pick-card" data-att="image"><svg class="pick-ico"><use href="#i-image"/></svg><strong>Photo / Image</strong><span>The AI sees the image with a Vision model (SmolVLM / Qwen2.5-VL). Big photos are shrunk first.</span></div>
      <div class="pick-card" data-att="file"><svg class="pick-ico"><use href="#i-file-text"/></svg><strong>Document / File</strong><span>Copied from your phone into the chat. Text files are read into the prompt.</span></div>
      <div class="pick-card" data-att="files"><svg class="pick-ico"><use href="#i-folder"/></svg><strong>From Files</strong><span>Attach any file from your workspace without copying it first.</span></div>`);
    $$('#sheetRoot [data-att]').forEach(el => el.onclick = () => {
      const a = el.dataset.att;
      closeSheet();
      if (a==='camera') call('takeChatPhoto');
      else if (a==='image') call('pickChatImage');
      else if (a==='file') call('pickChatDocument');
      else if (a==='files') { S.attachFromFile=true; go('files'); toast('Tap a file to attach it to chat'); }
    });
  }
  function ensureAttachChips() {
    let box = $('#attachChips');
    if (!box) {
      box = document.createElement('div');
      box.id = 'attachChips';
      box.className = 'attach-chips';
      $('.composer-wrap').insertBefore(box, $('.composer'));
    }
    return box;
  }
  function renderAttachmentChips() {
    const box = ensureAttachChips();
    if (!S.attachments.length) { box.innerHTML=''; box.classList.add('hidden'); return; }
    box.classList.remove('hidden');
    box.innerHTML = S.attachments.map((a,i)=>`<div class="att-chip">
      ${a.kind==='image' && a.dataUrl ? `<img src="${esc(a.dataUrl)}" alt="">` : '<svg class="ico"><use href="#i-file"/></svg>'}
      <span>${esc(a.name||'attachment')}</span>
      <button data-attdel="${i}">×</button>
    </div>`).join('');
    box.querySelectorAll('[data-attdel]').forEach(b=>b.onclick=()=>{ S.attachments.splice(+b.dataset.attdel,1); renderAttachmentChips(); });
  }

  // ---------- model switcher sheet ----------
  function openModelSwitcher() {
    showSheet(`<h3>Select model</h3>
      <p>Local models · ${S.models.length} models ${S.engine.installed?'· engine ready':''}</p>
      <div style="display:flex;gap:10px;align-items:center">
        <div style="flex:1;position:relative"><svg class="ico" style="position:absolute;left:12px;top:11px;width:18px;height:18px;color:var(--muted)"><use href="#i-search"/></svg>
          <input id="msSearch" type="text" placeholder="Search models or formats" style="width:100%;padding-left:40px"></div>
        <button class="icon-btn" id="msRefresh" title="Refresh"><svg class="ico"><use href="#i-refresh"/></svg></button>
      </div>
      <div class="pill-row" id="msFilters" style="margin:12px 0">
        <button class="pill active" data-f="all">All ${S.models.length}</button>
        <button class="pill" data-f="GGUF">GGUF</button>
        <button class="pill" data-f="LiteRT">LiteRT</button>
        <button class="pill" data-f="loaded">Loaded</button>
      </div>
      <div class="hf-results" id="msList" style="max-height:52vh"></div>
      <div class="row" style="margin-top:14px">
        <button class="ghost-btn" id="msAdd"><svg class="ico"><use href="#i-plus"/></svg> Add model</button>
        <button class="ghost-btn" id="msClose">Close</button>
      </div>`);
    S.msFilter = 'all';
    renderModelSwitchList();
    $('#msSearch').oninput = renderModelSwitchList;
    $$('#msFilters [data-f]').forEach(b=>b.onclick=()=>{
      S.msFilter=b.dataset.f;
      $$('#msFilters [data-f]').forEach(x=>x.classList.toggle('active', x===b));
      renderModelSwitchList();
    });
    $('#msRefresh').onclick = () => { refreshModels(); setTimeout(renderModelSwitchList, 500); };
    $('#msAdd').onclick = () => { closeSheet(); go('models'); setTimeout(()=>{ if(!S.addMenu) toggleAddMenu(); },250); };
    $('#msClose').onclick = closeSheet;
  }
  function renderModelSwitchList() {
    const box = $('#msList'); if (!box) return;
    const q = ($('#msSearch')?.value || '').toLowerCase().trim();
    let list = S.models.filter(m=>{
      if (q && !(m.name||'').toLowerCase().includes(q) && !(m.format||'').toLowerCase().includes(q)) return false;
      if (S.msFilter==='loaded') return S.server.running && S.server.path===m.path;
      if (S.msFilter==='GGUF' || S.msFilter==='LiteRT') return (m.format||'').toUpperCase()===S.msFilter;
      return true;
    });
    if (!list.length) {
      box.innerHTML = `<div class="empty-models" style="padding:26px 14px"><svg class="ghost-big" style="width:60px;height:60px"><use href="#i-ghost"/></svg><h3>No models found</h3><p>Add a GGUF or LiteRT model first.</p></div>`;
      return;
    }
    box.innerHTML = list.map(m=>{
      const active = S.server.running && S.server.path===m.path;
      return `<div class="hf-item ms-item ${active?'active':''}" data-ms="${esc(m.path)}">
        <div style="display:flex;gap:12px;align-items:center">
          <div class="model-icon"><svg class="ico"><use href="#i-cpu"/></svg></div>
          <div class="grow" style="flex:1;min-width:0">
            <strong>${esc(m.name)}</strong>
            <span><span class="badge ${m.format==='GGUF'?'gguf':'litert'}">${esc(m.format||'')}</span> ${m.vision?'<span class="badge vision">Vision</span> ':''}${esc(m.sizeText||fmtBytes(m.size))} · ctx ${esc(String(S.settings.ctx||4096))}</span>
          </div>
          ${active ? '<svg class="ico" style="color:#7ee39a"><use href="#i-check"/></svg>' : `<button class="primary-btn" data-msload="${esc(m.path)}">Load</button>`}
        </div>
      </div>`;
    }).join('');
    box.querySelectorAll('[data-msload]').forEach(b=>b.onclick=(e)=>{
      e.stopPropagation();
      const m = S.models.find(x=>x.path===b.dataset.msload);
      closeSheet();
      call('loadModel', m.path, Number(S.settings.ctx)||4096, Number(S.settings.threads)||4);
      toast('Loading ' + m.name + '…');
    });
    box.querySelectorAll('[data-ms]').forEach(el=>el.onclick=()=>{
      const p = el.dataset.ms;
      if (S.server.running && S.server.path===p) { closeSheet(); go('chat'); return; }
      call('loadModel', p, Number(S.settings.ctx)||4096, Number(S.settings.threads)||4);
      closeSheet(); toast('Switching model…');
    });
  }

  // ---------- boot ----------
  loadChat();
  bindEditorInput();
  init();
  // expose for console debugging
  window.VSState = S;
})();
