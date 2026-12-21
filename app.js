/* ============================================================
   GitHub 手表端 · 应用逻辑（无依赖）
   ------------------------------------------------------------
   运行模式：
     demo   内置模拟数据，零配置直接看
     token  Personal Access Token，读通知 / 待办 / 贡献 / 动态 / 仓库
     public 仅用户名，读取公开数据（匿名 60 次/小时）
   ============================================================ */
(() => {
'use strict';

/* ================= 常量 ================= */
const API = 'https://api.github.com';
const PAGE_IDS = ['ov', 'notif', 'task', 'contrib', 'explore', 'repos'];
const TASK_KEYS = ['assigned', 'review', 'created'];

const REASON = {
  mention:        ['@提及', 'r-mention'],
  team_mention:   ['团队提及', 'r-mention'],
  review_requested: ['评审请求', 'r-review'],
  assign:         ['已指派', 'r-assign'],
  author:         ['你发起', 'r-author'],
  comment:        ['评论', 'r-comment'],
  ci_activity:    ['CI', 'r-ci'],
  state_change:   ['状态变更', 'r-grey'],
  subscribed:     ['关注', 'r-grey'],
  manual:         ['手动', 'r-grey'],
};

const BADGE = {
  PullRequest: ['PR', 'b-pr'],
  Issue: ['IS', 'b-is'],
  Discussion: ['DI', 'b-di'],
  Commit: ['CM', 'b-cm'],
  Release: ['RL', 'b-rl'],
  CheckSuite: ['CI', 'b-ci'],
};
const badgeOf = t => BADGE[t] || ['GH', 'b-grey'];

const LANG_COLOR = {
  JavaScript:'#f1e05a', TypeScript:'#3178c6', Python:'#3572A5', Rust:'#dea584',
  Go:'#00ADD8', Java:'#b07219', 'C++':'#f34b7d', C:'#555555', 'C#':'#178600',
  Ruby:'#701516', PHP:'#4F5D95', Swift:'#F05138', Kotlin:'#A97BFF', Shell:'#89e051',
  HTML:'#e34c26', CSS:'#563d7c', Vue:'#41b883', Svelte:'#ff3e00', Dart:'#00B4AB',
  Zig:'#ec915c', Lua:'#000080', Nix:'#7e7eff', 'Jupyter Notebook':'#DA5B0B',
};
const langColor = l => LANG_COLOR[l] || '#8b949e';

const SYNC_SVG = '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M13.6 6.4A5.6 5.6 0 0 0 3.3 4.9M2.4 9.6a5.6 5.6 0 0 0 10.3 1.5"/><path d="M13.9 2.6v3.8h-3.8M2.1 13.4V9.6H6"/></svg>';
const MARK_SVG = '<svg viewBox="0 0 24 24" fill="none"><circle cx="12" cy="12" r="8.6" stroke="#3fb950" stroke-width="1.6"/><path d="M12 7.4V12l3.1 1.9" stroke="#e6edf3" stroke-width="1.6" stroke-linecap="round"/><circle cx="12" cy="12" r="1.2" fill="#e6edf3"/></svg>';

/* ================= 工具 ================= */
const $ = (s, r = document) => r.querySelector(s);
const enc = encodeURIComponent;
const clamp = (v, a, b) => Math.min(b, Math.max(a, v));
const esc = (s = '') => String(s).replace(/[&<>"']/g, c => ({ '&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;' }[c]));

function compact(n) {
  n = Number(n) || 0;
  if (n >= 10000) return (n / 10000).toFixed(1).replace(/\.0$/, '') + '万';
  if (n >= 1000) return (n / 1000).toFixed(1).replace(/\.0$/, '') + 'k';
  return String(n);
}
function timeAgo(v) {
  const t = typeof v === 'number' ? v : new Date(v).getTime();
  if (!t || Number.isNaN(t)) return '';
  const s = Math.max(1, Math.floor((Date.now() - t) / 1000));
  if (s < 60) return '刚刚';
  const m = Math.floor(s / 60);
  if (m < 60) return m + ' 分钟前';
  const h = Math.floor(m / 60);
  if (h < 24) return h + ' 小时前';
  const d = Math.floor(h / 24);
  if (d < 30) return d + ' 天前';
  const mo = Math.floor(d / 30);
  if (mo < 12) return mo + ' 个月前';
  return Math.floor(mo / 12) + ' 年前';
}
const pad2 = n => String(n).padStart(2, '0');
const fmtClock = d => pad2(d.getHours()) + ':' + pad2(d.getMinutes());
const ymd = d => d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate());

/* ================= 本地存储 ================= */
const store = {
  get(k, d = null) { try { const v = localStorage.getItem('ghw.' + k); return v == null ? d : JSON.parse(v); } catch (e) { return d; } },
  set(k, v) { try { localStorage.setItem('ghw.' + k, JSON.stringify(v)); } catch (e) {} },
  del(k) { try { localStorage.removeItem('ghw.' + k); } catch (e) {} },
};

/* ================= 状态 ================= */
const emptyData = () => ({ notifs: [], assigned: [], review: [], created: [], contrib: null, events: [], starred: [], repos: [], user: null });

const S = {
  mode: null,          // null | 'demo' | 'token' | 'public'
  token: null,
  login: null,
  data: emptyData(),
  errors: {},
  page: 0,
  tab: { task: 0, explore: 0 },
  loading: false,
  loadErr: null,
  fetchedAt: 0,
  sheet: null,
  gate: 'token',
  gateMsg: '',
};

/* ================= 模拟数据 ================= */
function hashStr(s) { let h = 2166136261; for (let i = 0; i < s.length; i++) { h ^= s.charCodeAt(i); h = Math.imul(h, 16777619); } return h >>> 0; }
function mulberry32(a) { return function () { a |= 0; a = a + 0x6D2B79F5 | 0; let t = Math.imul(a ^ a >>> 15, 1 | a); t = t + Math.imul(t ^ t >>> 7, 61 | t) ^ t; return ((t ^ t >>> 14) >>> 0) / 4294967296; }; }

function statsFromDays(days) {
  let total = 0, longest = 0, run = 0;
  for (const d of days) {
    total += d.count;
    if (d.count > 0) { run++; if (run > longest) longest = run; } else run = 0;
  }
  let cur = 0, i = days.length - 1;
  if (i >= 0 && days[i].count === 0) i--;
  while (i >= 0 && days[i].count > 0) { cur++; i--; }
  return { total, streak: cur, longest };
}

/* 以周日对齐，生成到今天的连续日期序列 */
function calendarFromMap(map) {
  const today = new Date(); today.setHours(12, 0, 0, 0);
  const start = new Date(today);
  start.setDate(start.getDate() - today.getDay() - 26 * 7);
  const days = [];
  for (const d = new Date(start); d <= today; d.setDate(d.getDate() + 1)) {
    const key = ymd(d);
    days.push({ date: key, count: map.get(key) || 0 });
  }
  return Object.assign(statsFromDays(days), { days });
}

function buildDemoContrib() {
  const rnd = mulberry32(hashStr(ymd(new Date())));
  const today = new Date(); today.setHours(12, 0, 0, 0);
  const start = new Date(today);
  start.setDate(start.getDate() - today.getDay() - 26 * 7);
  const wf = [0.32, 0.78, 0.92, 1.0, 0.88, 0.72, 0.38];
  const days = [];
  for (const d = new Date(start); d <= today; d.setDate(d.getDate() + 1)) {
    const r = rnd();
    let n = Math.round(4.2 * wf[d.getDay()] * (0.35 + r * 1.7));
    if (r > 0.955) n += 6 + Math.floor(rnd() * 7);
    if (r < 0.06) n = 0;
    days.push({ date: ymd(d), count: n });
  }
  for (let k = 1; k <= Math.min(6, days.length); k++) {
    const d = days[days.length - k];
    if (d.count === 0) d.count = 1 + (k % 3);
  }
  return Object.assign(statsFromDays(days), { days });
}

function demoData() {
  const now = Date.now();
  const ago = m => new Date(now - m * 60000).toISOString();
  const notifs = [
    { id:'d1', unread:true, reason:'mention', type:'PullRequest', repo:'vercel/next.js', title:'fix: prevent hydration mismatch when streaming RSC payload', time:ago(9), url:'https://github.com/vercel/next.js/pull/59301' },
    { id:'d2', unread:true, reason:'review_requested', type:'PullRequest', repo:'rust-lang/rust', title:'Lint against unused Result in async blocks', time:ago(46), url:'https://github.com/rust-lang/rust/pull/121004' },
    { id:'d3', unread:true, reason:'assign', type:'Issue', repo:'facebook/react', title:'useSyncExternalStore tears on concurrent transitions', time:ago(184), url:'https://github.com/facebook/react/issues/30122' },
    { id:'d4', unread:true, reason:'comment', type:'Issue', repo:'kubernetes/kubernetes', title:'kubelet reports wrong pod status after node reboot', time:ago(430), url:'https://github.com/kubernetes/kubernetes/issues/124512' },
    { id:'d5', unread:true, reason:'ci_activity', type:'CheckSuite', repo:'torvalds/linux', title:'CI build failed on arm64 defconfig', time:ago(900), url:'https://github.com/torvalds/linux' },
    { id:'d6', unread:false, reason:'subscribed', type:'Release', repo:'denoland/deno', title:'v1.44.0 已发布', time:ago(2100), url:'https://github.com/denoland/deno/releases' },
  ];
  const labels = names => names.map(n => ({ name: n, color: '' }));
  const assigned = [
    { number:59214, title:'fix(router): keep search params on redirect', repo:'vercel/next.js', isPR:true, labels:labels(['bug','router']), comments:7, time:ago(70), url:'https://github.com/vercel/next.js/pull/59214', body:'When a route handler redirects, the query string is dropped because the redirect target is normalised before the search params are merged. This patch keeps the original search string unless the target already declares its own.' },
    { number:121004, title:'Lint against unused Result in async blocks', repo:'rust-lang/rust', isPR:true, labels:labels(['A-lint','T-compiler']), comments:12, time:ago(240), url:'https://github.com/rust-lang/rust/pull/121004', body:'Adds a `unused_async_result` lint that fires when an async block produces a must_use value that is never observed.' },
    { number:30122, title:'useSyncExternalStore tears on concurrent transitions', repo:'facebook/react', isPR:false, labels:labels(['Type:Bug','Component: Concurrent']), comments:23, time:ago(560), url:'https://github.com/facebook/react/issues/30122', body:'Under startTransition, two components reading the same external store can render with different snapshots. Repro attached with a 40 line sandbox.' },
    { number:23018, title:'fetch() ignores AbortSignal.reason', repo:'denoland/deno', isPR:false, labels:labels(['bug','runtime/fetch']), comments:4, time:ago(1500), url:'https://github.com/denoland/deno/issues/23018', body:'Aborting a fetch with a custom reason rejects with an AbortError instead of the provided reason.' },
  ];
  const review = [
    { number:121880, title:'Improve diagnostic for mismatched closure lifetimes', repo:'rust-lang/rust', isPR:true, labels:labels(['A-diagnostics']), comments:9, time:ago(120), url:'https://github.com/rust-lang/rust/pull/121880', body:'Rewrites the lifetime mismatch note to point at the capture site and suggests an explicit `move`.' },
    { number:124630, title:'Fix kube-proxy IPVS sync race on endpoint removal', repo:'kubernetes/kubernetes', isPR:true, labels:labels(['sig/network','kind/bug']), comments:15, time:ago(340), url:'https://github.com/kubernetes/kubernetes/pull/124630', body:'Serialises real server updates per virtual server to avoid a stale destination surviving a graceful delete.' },
    { number:7891, title:'Group output tasks by package for the terminal UI', repo:'vercel/turbo', isPR:true, labels:labels(['enhancement']), comments:3, time:ago(700), url:'https://github.com/vercel/turbo/pull/7891', body:'Sorts task output by workspace so logs from one package stay contiguous.' },
  ];
  const created = [
    { number:412, title:'Add compact density token set', repo:'octo-org/design-system', isPR:true, labels:labels(['tokens']), comments:5, time:ago(310), url:'https://github.com/octo-org/design-system/pull/412', body:'Introduces `--density-compact-*` tokens and wires them into Button, Input and Table.' },
    { number:408, title:'Icon button: focus ring contrast below AA', repo:'octo-org/design-system', isPR:false, labels:labels(['a11y']), comments:2, time:ago(880), url:'https://github.com/octo-org/design-system/issues/408', body:'The 2px focus ring on the subtle icon button measures 2.6:1 against the surface. Needs a darker outline token.' },
    { number:77, title:'nvim: migrate to blink.cmp', repo:'octo-dev/dotfiles', isPR:true, labels:labels([]), comments:1, time:ago(1400), url:'https://github.com/octo-dev/dotfiles/pull/77', body:'Replaces nvim-cmp with blink.cmp and drops the Lua source shim.' },
  ];
  const events = [
    { verb:'合并了 PR', target:'#59214 fix(router): keep search params on redirect', repo:'vercel/next.js', time:ago(22), color:'e-purple', url:'https://github.com/vercel/next.js/pull/59214' },
    { verb:'推送了 4 个提交', target:'main', repo:'octo-org/design-system', time:ago(96), color:'e-green', url:'https://github.com/octo-org/design-system' },
    { verb:'Star 了', target:'', repo:'tldraw/tldraw', time:ago(210), color:'e-yellow', url:'https://github.com/tldraw/tldraw' },
    { verb:'评论了', target:'#30122 useSyncExternalStore tears on concurrent transitions', repo:'facebook/react', time:ago(400), color:'e-blue', url:'https://github.com/facebook/react/issues/30122' },
    { verb:'发布了版本', target:'v0.9.4', repo:'astral-sh/uv', time:ago(760), color:'e-yellow', url:'https://github.com/astral-sh/uv/releases' },
    { verb:'新建了 Issue', target:'#408 Icon button: focus ring contrast below AA', repo:'octo-org/design-system', time:ago(880), color:'e-orange', url:'https://github.com/octo-org/design-system/issues/408' },
    { verb:'Fork 了', target:'', repo:'zed-industries/zed', time:ago(1600), color:'e-blue', url:'https://github.com/zed-industries/zed' },
    { verb:'推送了 2 个提交', target:'feat/watch-face', repo:'octo-dev/dotfiles', time:ago(2300), color:'e-green', url:'https://github.com/octo-dev/dotfiles' },
  ];
  const mkRepo = (full, desc, lang, stars, pushed, priv, issues) => ({ full, name: full.split('/')[1], desc, lang, stars, pushed: ago(pushed), url: 'https://github.com/' + full, priv, issues });
  const starred = [
    mkRepo('tldraw/tldraw', '极简的无限画布白板，用 React 手写的绘图引擎', 'TypeScript', 38400, 210, false, 320),
    mkRepo('astral-sh/uv', '极快的 Python 包与项目管理器，Rust 实现', 'Rust', 43200, 760, false, 910),
    mkRepo('zed-industries/zed', '以 GPU 渲染的高性能协作编辑器', 'Rust', 48900, 1600, false, 1400),
    mkRepo('shadcn-ui/ui', '可复制粘贴的组件集合，不是依赖包', 'TypeScript', 72300, 300, false, 620),
    mkRepo('jesseduffield/lazygit', '终端里的 Git 交互界面', 'Go', 53200, 1200, false, 280),
    mkRepo('mkj/dropbear', '轻量 SSH/SFTP 服务端，嵌入式首选', 'C', 2100, 5400, false, 34),
  ];
  const repos = [
    mkRepo('octo-org/design-system', '跨端组件库与设计令牌，配套文档站点', 'TypeScript', 1284, 60, false, 42),
    mkRepo('octo-dev/dotfiles', '个人配置：neovim / zsh / tmux / watch face', 'Lua', 96, 2300, false, 3),
    mkRepo('octo-org/gh-watch', 'GitHub 手表端：小屏客户端与 PWA', 'JavaScript', 342, 180, false, 7),
    mkRepo('octo-org/internal-ops', '内部运维脚本与部署清单', 'Shell', 12, 4200, true, 18),
    mkRepo('octo-dev/blog', '静态博客，基于 Astro', 'Astro', 58, 8600, false, 1),
    mkRepo('octo-org/perf-lab', '前端性能基准与回归检测', 'JavaScript', 210, 12000, false, 9),
  ];
  const contrib = buildDemoContrib();
  return { notifs, assigned, review, created, contrib, events, starred, repos, user: null };
}

/* ================= API ================= */
class ApiErr extends Error {
  constructor(status, message) { super(message); this.status = status; }
}

async function gh(path, opts = {}) {
  const headers = Object.assign({
    'Accept': 'application/vnd.github+json',
    'X-GitHub-Api-Version': '2022-11-28',
  }, opts.headers || {});
  if (S.token && S.mode === 'token') headers.Authorization = 'Bearer ' + S.token;
  let res;
  try {
    res = await fetch(API + path, Object.assign({}, opts, { headers }));
  } catch (e) {
    throw new ApiErr(0, '网络不可用，请检查连接后重试');
  }
  if (!res.ok) {
    let msg = '请求失败（' + res.status + '）';
    try { const j = await res.json(); if (j && j.message) msg = j.message; } catch (e) {}
    if (res.status === 401) msg = 'Token 无效或已过期';
    if (res.status === 403 && res.headers.get('x-ratelimit-remaining') === '0') msg = '触发 GitHub API 限流，请稍后再试';
    if (res.status === 404 && S.mode === 'public') msg = '找不到该用户';
    throw new ApiErr(res.status, msg);
  }
  if (res.status === 204 || res.status === 205) return null;
  return res.json();
}

/* ---- 字段归一化 ---- */
function mapNotif(n) {
  const t = n.subject && n.subject.type || 'Issue';
  let url = (n.subject && n.subject.url) || '';
  url = url.replace('https://api.github.com/repos/', 'https://github.com/').replace('/pulls/', '/pull/');
  return {
    id: n.id, unread: !!n.unread, reason: n.reason || 'subscribed', type: t,
    title: (n.subject && n.subject.title) || '（无标题）',
    repo: (n.repository && n.repository.full_name) || '',
    time: n.updated_at || n.created_at, url,
  };
}
function mapTask(it) {
  return {
    number: it.number, title: it.title,
    repo: String(it.repository_url || '').split('/repos/')[1] || '',
    url: it.html_url, isPR: !!it.pull_request, draft: !!it.draft,
    labels: (it.labels || []).map(l => typeof l === 'string' ? { name: l, color: '' } : { name: l.name || '', color: l.color || '' }),
    comments: it.comments || 0, time: it.updated_at || it.created_at,
    user: (it.user && it.user.login) || '', state: it.state || 'open', body: it.body || '',
  };
}
function mapRepo(r) {
  return {
    full: r.full_name, name: r.name, desc: r.description || '',
    lang: r.language || '', stars: r.stargazers_count || 0,
    pushed: r.pushed_at || r.updated_at, url: r.html_url,
    priv: !!r.private, issues: r.open_issues_count || 0,
  };
}
function mapEvent(e) {
  const p = e.payload || {}, repo = (e.repo && e.repo.name) || '';
  let verb = '', target = '', color = '', url = 'https://github.com/' + repo;
  switch (e.type) {
    case 'PushEvent': {
      const n = p.size || (p.commits && p.commits.length) || 1;
      verb = '推送了 ' + n + ' 个提交';
      target = String(p.ref || '').replace('refs/heads/', '');
      if (p.head) url = 'https://github.com/' + repo + '/commit/' + p.head;
      color = 'e-green'; break;
    }
    case 'PullRequestEvent': {
      const pr = p.pull_request || {};
      const m = { opened:'打开', closed: pr.merged ? '合并' : '关闭', reopened:'重新打开', synchronize:'更新' };
      verb = (m[p.action] || p.action || '') + ' PR';
      target = '#' + p.number + ' ' + (pr.title || '');
      url = pr.html_url || url; color = pr.merged ? 'e-purple' : 'e-green'; break;
    }
    case 'PullRequestReviewEvent': {
      verb = p.action === 'submitted' ? '评审了 PR' : '更新了评审';
      target = '#' + (p.pull_request && p.pull_request.number);
      url = (p.review && p.review.html_url) || url; color = 'e-purple'; break;
    }
    case 'IssuesEvent': {
      const is = p.issue || {};
      const m = { opened:'新建', closed:'关闭', reopened:'重新打开' };
      verb = (m[p.action] || p.action || '') + ' Issue';
      target = '#' + is.number + ' ' + (is.title || '');
      url = is.html_url || url; color = 'e-orange'; break;
    }
    case 'IssueCommentEvent': {
      verb = '评论了';
      target = '#' + (p.issue && p.issue.number) + ' ' + ((p.issue && p.issue.title) || '');
      url = (p.comment && p.comment.html_url) || url; color = 'e-blue'; break;
    }
    case 'WatchEvent': verb = 'Star 了'; color = 'e-yellow'; break;
    case 'ForkEvent': verb = 'Fork 了'; color = 'e-blue'; break;
    case 'CreateEvent': verb = '创建了 ' + (p.ref_type === 'repository' ? '仓库' : (p.ref_type || '引用')); target = p.ref_type === 'repository' ? '' : (p.ref || ''); color = 'e-green'; break;
    case 'ReleaseEvent': verb = '发布了版本'; target = (p.release && p.release.tag_name) || ''; url = (p.release && p.release.html_url) || url; color = 'e-yellow'; break;
    case 'DeleteEvent': verb = '删除了 ' + (p.ref_type || '引用'); target = p.ref || ''; color = 'e-orange'; break;
    default: verb = String(e.type || '事件').replace(/Event$/, ''); color = '';
  }
  return { verb, target, repo, time: e.created_at, url, color, type: e.type, actor: (e.actor && e.actor.login) || '' };
}

/* ---- 拉取 ---- */
const searchQ = s => '/search/issues?q=' + enc(s) + '&per_page=12&sort=updated';

async function loadContrib(login) {
  const query = 'query($login:String!){user(login:$login){contributionsCollection{contributionCalendar{totalContributions weeks{contributionDays{date contributionCount}}}}}}';
  let res;
  try {
    res = await fetch(API + '/graphql', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + S.token },
      body: JSON.stringify({ query, variables: { login } }),
    });
  } catch (e) { throw new ApiErr(0, '网络不可用'); }
  if (!res.ok) throw new ApiErr(res.status, '读取贡献日历失败（' + res.status + '）');
  const j = await res.json();
  if (j.errors && j.errors.length && !(j.data && j.data.user)) throw new ApiErr(200, 'GitHub 返回：' + j.errors[0].message);
  const cal = j.data && j.data.user && j.data.user.contributionsCollection.contributionCalendar;
  if (!cal) throw new ApiErr(200, '没有读到贡献日历');
  const map = new Map();
  cal.weeks.forEach(w => (w.contributionDays || []).forEach(d => map.set(d.date, d.contributionCount)));
  return calendarFromMap(map);
}

async function runJobs(jobs) {
  const keys = Object.keys(jobs);
  const res = await Promise.allSettled(keys.map(k => jobs[k]()));
  const data = emptyData(), errors = {};
  res.forEach((r, i) => {
    const k = keys[i];
    if (r.status === 'fulfilled') data[k] = r.value;
    else errors[k] = (r.reason && r.reason.message) || '加载失败';
  });
  return { data, errors, anyAuthError: res.some(r => r.status === 'rejected' && r.reason && r.reason.status === 401) };
}

async function loadToken() {
  const user = await gh('/user');                       // 失败即视为 Token 无效
  S.login = user.login;
  const u = enc(user.login);
  const out = await runJobs({
    notifs:   () => gh('/notifications?all=false&per_page=25').then(a => a.map(mapNotif)),
    assigned: () => gh(searchQ('is:open assignee:@me')).then(j => (j.items || []).map(mapTask)),
    review:   () => gh(searchQ('is:open review-requested:@me')).then(j => (j.items || []).map(mapTask)),
    created:  () => gh(searchQ('is:open author:@me')).then(j => (j.items || []).map(mapTask)),
    contrib:  () => loadContrib(user.login),
    events:   () => gh('/users/' + u + '/received_events?per_page=30').then(a => a.map(mapEvent)),
    starred:  () => gh('/users/' + u + '/starred?per_page=20&sort=created').then(a => a.map(mapRepo)),
    repos:    () => gh('/user/repos?sort=pushed&per_page=20&affiliation=owner').then(a => a.map(mapRepo)),
  });
  out.data.user = { login: user.login, avatar: user.avatar_url, name: user.name || '' };
  return out;
}

async function loadPublic() {
  const u = enc(S.login);
  const out = await runJobs({
    events:  () => gh('/users/' + u + '/received_events?per_page=30').then(a => a.map(mapEvent)),
    starred: () => gh('/users/' + u + '/starred?per_page=20&sort=created').then(a => a.map(mapRepo)),
    repos:   () => gh('/users/' + u + '/repos?sort=pushed&per_page=20').then(a => a.map(mapRepo)),
  });
  out.data.user = { login: S.login, avatar: '', name: '' };
  return out;
}

/* ================= 页面片段 ================= */
function head(title, meta) {
  return '<div class="phead"><span class="ptitle">' + esc(title) + '</span><span class="pmeta">' + (meta || '') + '</span></div>';
}
function emptyState(html, o = {}) {
  return '<div class="empty"><div class="empty-ic' + (o.warn ? ' warn' : '') + '">' + (o.icon || '◌') + '</div><p>' + html + '</p>' +
    (o.btn ? '<button class="btn ' + (o.ghost ? 'btn-ghost' : 'btn-primary') + '" data-act="' + o.act + '">' + esc(o.btn) + '</button>' : '') +
    '</div>';
}
const needToken = (what) => head(what, '只读') + emptyState(what + ' 需要 Token 授权后读取', { btn: '去设置 Token', act: 'gate' });

/* ---------- 概览 ---------- */
function pageOverview() {
  const d = S.data;
  if (S.loadErr && !(d.notifs.length || d.repos.length || d.events.length)) {
    return head('概览', '') + emptyState(esc(S.loadErr), { warn: true, btn: '重试', act: 'refresh' });
  }
  if (S.mode === 'public') {
    const c = d.contrib;
    return head('概览', '只读') +
      '<div class="notice">公开模式：通知与待办需 Token</div>' +
      '<div class="ov" style="margin-top:10px">' +
        '<div class="pills">' +
          '<div class="pill p-blue"><b>' + compact(d.repos.length) + '</b><span>公开仓库</span></div>' +
          '<div class="pill p-purple"><b>' + compact(d.starred.length) + '</b><span>Star</span></div>' +
          '<div class="pill p-green"><b>' + compact(d.events.length) + '</b><span>近期动态</span></div>' +
        '</div>' +
        '<div class="ov-foot">@' + esc(S.login || '') + ' · ' + (S.fetchedAt ? timeAgo(S.fetchedAt) : '未同步') + '更新</div>' +
      '</div>';
  }

  const notifs = d.notifs || [];
  const unread = notifs.filter(n => n.unread).length;
  const todo = (d.assigned || []).length + (d.review || []).length;
  const c = d.contrib;
  const R = 64, C = 2 * Math.PI * R;
  const target = Math.max(10, Math.ceil(unread / 10) * 10);
  const off = C * (1 - clamp(unread / target, 0, 1));

  return head('概览', (S.mode === 'demo' ? '演示' : '') + (S.loading ? '同步中' : '')) +
    '<div class="ov">' +
      '<div class="ring-wrap">' +
        '<svg class="ring" viewBox="0 0 160 160" aria-hidden="true">' +
          '<defs><linearGradient id="ringGrad" x1="0" y1="0" x2="1" y2="1">' +
            '<stop offset="0%" stop-color="#56d364"/><stop offset="60%" stop-color="#3fb950"/><stop offset="100%" stop-color="#2f81f7"/>' +
          '</linearGradient></defs>' +
          '<circle class="ring-bg" cx="80" cy="80" r="' + R + '"/>' +
          '<circle class="ring-fg" cx="80" cy="80" r="' + R + '" stroke-dasharray="' + C.toFixed(1) + '" stroke-dashoffset="' + off.toFixed(1) + '"/>' +
        '</svg>' +
        '<div class="ring-center"><div class="ring-num">' + unread + '</div><div class="ring-label">' + (unread ? '未读通知' : '收件箱已清空') + '</div></div>' +
      '</div>' +
      '<div class="pills">' +
        '<div class="pill p-blue"><b>' + todo + '</b><span>待办</span></div>' +
        '<div class="pill p-green"><b>' + (c ? c.streak : '–') + '<small>' + (c ? '天' : '') + '</small></b><span>连续贡献</span></div>' +
        '<div class="pill p-purple"><b>' + (c ? compact(c.total) : '–') + '</b><span>半年贡献</span></div>' +
      '</div>' +
    '</div>';
}

/* ---------- 通知 ---------- */
function notifRow(n, i) {
  const b = badgeOf(n.type);
  const r = REASON[n.reason] || [n.reason, 'r-grey'];
  return '<button class="row" data-open="notif" data-i="' + i + '">' +
    '<span class="badge ' + b[1] + '">' + b[0] + '</span>' +
    '<span class="rb">' +
      '<span class="rmeta">' + esc(n.repo) + '</span>' +
      '<span class="rtitle">' + esc(n.title) + '</span>' +
      '<span class="rfoot"><span class="chip ' + r[1] + '">' + esc(r[0]) + '</span><span class="time">' + timeAgo(n.time) + '</span></span>' +
    '</span>' +
    (n.unread ? '<span class="unread-dot"></span>' : '') +
  '</button>';
}
function pageNotifs() {
  if (S.mode === 'public') return needToken('通知');
  const list = S.data.notifs || [];
  const unread = list.filter(n => n.unread).length;
  let h = head('通知', list.length ? (unread ? unread + ' 未读' : '全部已读') : '');
  if (!list.length && S.errors.notifs) return h + emptyState(esc(S.errors.notifs), { warn: true, btn: '重试', act: 'refresh' });
  if (!list.length) return h + emptyState('收件箱已清空', { icon: '✓' });
  h += '<div class="list">' + list.map(notifRow).join('') + '</div>';
  if (unread) h += '<div style="display:flex;justify-content:center;margin-top:11px"><button class="btn btn-ghost" data-act="readall">全部标为已读</button></div>';
  return h;
}

/* ---------- 待办 ---------- */
function taskRow(t, i, key) {
  const labels = t.labels.slice(0, 2).map(l => '<span class="chip r-grey">' + esc(l.name) + '</span>').join('');
  return '<button class="row" data-open="task" data-key="' + key + '" data-i="' + i + '">' +
    '<span class="badge ' + (t.isPR ? 'b-pr' : 'b-is') + '">' + (t.isPR ? 'PR' : 'IS') + '</span>' +
    '<span class="rb">' +
      '<span class="rmeta">' + esc(t.repo) + ' #' + t.number + '</span>' +
      '<span class="rtitle">' + esc(t.title) + '</span>' +
      '<span class="rfoot">' + labels + (t.comments ? '<span class="time">' + t.comments + ' 条评论</span>' : '') + '<span class="time">' + timeAgo(t.time) + '</span></span>' +
    '</span>' +
  '</button>';
}
function pageTasks() {
  if (S.mode === 'public') return needToken('待办');
  const labels = ['指派给我', '待我评审', '我创建'];
  const tab = clamp(S.tab.task, 0, 2), key = TASK_KEYS[tab];
  const list = S.data[key] || [];
  const total = TASK_KEYS.reduce((a, k) => a + (S.data[k] || []).length, 0);
  let h = head('待办', total ? total + ' 项待处理' : '');
  h += '<div class="seg">' + labels.map((l, i) =>
    '<button class="' + (i === tab ? 'on' : '') + '" data-act="tasktab" data-i="' + i + '">' + l + '</button>').join('') + '</div>';
  if (!list.length && S.errors[key]) return h + emptyState(esc(S.errors[key]), { warn: true, btn: '重试', act: 'refresh' });
  if (!list.length) return h + emptyState(tab === 1 ? '没有等待你评审的 PR' : tab === 0 ? '没有指派给你的事项' : '你没有未完成的 Issue / PR', { icon: '✓' });
  h += '<div class="list">' + list.map((t, i) => taskRow(t, i, key)).join('') + '</div>';
  return h;
}

/* ---------- 贡献 ---------- */
function heatSVG(c) {
  const days = c.days;
  const cols = [];
  for (let i = 0; i < days.length; i += 7) cols.push(days.slice(i, i + 7));
  const gap = 3, n = cols.length, W = 292;
  const cell = (W - gap * (n - 1)) / n;
  const H = cell * 7 + gap * 6;
  const lv = v => v === 0 ? 0 : v <= 3 ? 1 : v <= 6 ? 2 : v <= 9 ? 3 : 4;
  let rects = '';
  cols.forEach((col, x) => col.forEach((d, y) => {
    const px = (x * (cell + gap)).toFixed(2), py = (y * (cell + gap)).toFixed(2);
    rects += '<rect x="' + px + '" y="' + py + '" width="' + cell.toFixed(2) + '" height="' + cell.toFixed(2) +
      '" rx="1.7" class="lv' + lv(d.count) + '"><title>' + d.date + ' · ' + d.count + ' 次贡献</title></rect>';
  }));
  return '<svg class="heat" viewBox="0 0 ' + W + ' ' + H.toFixed(1) + '" role="img" aria-label="近半年贡献热力图">' + rects + '</svg>';
}
function weekBars(c) {
  const days = c.days.slice(-7);
  const max = Math.max(1, ...days.map(d => d.count));
  const W = 292, H = 28, gap = 8, bw = (W - gap * 6) / 7;
  let out = '';
  days.forEach((d, i) => {
    const h = Math.max(2, d.count / max * H);
    const x = i * (bw + gap), y = H - h;
    out += '<rect x="' + x.toFixed(1) + '" y="' + y.toFixed(1) + '" width="' + bw.toFixed(1) + '" height="' + h.toFixed(1) +
      '" rx="3" class="bar' + (d.count ? '' : ' bar0') + '"><title>' + d.date + ' · ' + d.count + ' 次</title></rect>';
  });
  return '<svg viewBox="0 0 ' + W + ' ' + H + '" aria-hidden="true">' + out + '</svg>';
}
function pageContrib() {
  if (S.mode === 'public') return needToken('贡献日历');
  const c = S.data.contrib;
  let h = head('贡献', '近半年');
  if (!c) {
    if (S.errors.contrib) return h + emptyState(esc(S.errors.contrib), { warn: true, btn: '重试', act: 'refresh' });
    return h + emptyState('正在读取贡献日历…');
  }
  const week = c.days.slice(-7).reduce((a, d) => a + d.count, 0);
  return h +
    '<div class="contrib">' +
      '<div class="c-stats">' +
        '<div><b>' + compact(c.total) + '</b><span>半年贡献</span></div>' +
        '<div><b style="color:#56d364">' + c.streak + '</b><span>连续天数</span></div>' +
        '<div><b>' + c.longest + '</b><span>最长连续</span></div>' +
      '</div>' +
      '<div class="heat-box">' + heatSVG(c) +
        '<div class="heat-legend">少<i class="lg lv0"></i><i class="lg lv1"></i><i class="lg lv2"></i><i class="lg lv3"></i><i class="lg lv4"></i>多</div>' +
        '<div class="wk">' +
          '<div class="wk-head"><span>最近 7 天</span><span>共 ' + week + ' 次</span></div>' +
          weekBars(c) +
        '</div>' +
      '</div>' +
    '</div>';
}

/* ---------- 动态 / Star ---------- */
function eventRow(e) {
  return '<a class="ev" href="' + esc(e.url) + '" target="_blank" rel="noopener">' +
    '<span class="ev-dot ' + e.color + '"></span>' +
    '<span class="ev-body">' +
      '<span class="ev-line"><b>' + esc(e.verb) + '</b>' + (e.target ? ' ' + esc(e.target) : '') + '</span>' +
      '<span class="ev-repo">' + esc(e.repo) + ' · ' + timeAgo(e.time) + '</span>' +
    '</span></a>';
}
function repoRow(r, i, src) {
  return '<button class="row" data-open="repo" data-src="' + src + '" data-i="' + i + '">' +
    '<span class="rb">' +
      '<span class="rmeta">' + esc(r.full) + (r.priv ? ' <span class="priv">私有</span>' : '') + '</span>' +
      '<span class="repo-desc">' + esc(r.desc || '暂无描述') + '</span>' +
      '<span class="rfoot">' +
        (r.lang ? '<span class="lang"><i style="background:' + langColor(r.lang) + '"></i>' + esc(r.lang) + '</span>' : '') +
        '<span class="stars">★ ' + compact(r.stars) + '</span>' +
        '<span class="time">' + timeAgo(r.pushed) + '</span>' +
      '</span>' +
    '</span>' +
  '</button>';
}
function pageExplore() {
  const tab = clamp(S.tab.explore, 0, 1);
  let h = head('动态', tab === 0 ? '最近公开事件' : 'Star 的仓库');
  h += '<div class="seg">' +
    '<button class="' + (tab === 0 ? 'on' : '') + '" data-act="extab" data-i="0">最近动态</button>' +
    '<button class="' + (tab === 1 ? 'on' : '') + '" data-act="extab" data-i="1">Star 仓库</button></div>';
  if (tab === 0) {
    const list = S.data.events || [];
    if (!list.length && S.errors.events) return h + emptyState(esc(S.errors.events), { warn: true, btn: '重试', act: 'refresh' });
    if (!list.length) return h + emptyState('暂无公开动态');
    return h + '<div class="list">' + list.map(eventRow).join('') + '</div>';
  }
  const list = S.data.starred || [];
  if (!list.length && S.errors.starred) return h + emptyState(esc(S.errors.starred), { warn: true, btn: '重试', act: 'refresh' });
  if (!list.length) return h + emptyState('还没有 Star 任何仓库');
  return h + '<div class="list">' + list.map((r, i) => repoRow(r, i, 'starred')).join('') + '</div>';
}

/* ---------- 我的库 ---------- */
function pageRepos() {
  const list = S.data.repos || [];
  let h = head('我的库', list.length ? list.length + ' 个仓库' : '');
  if (!list.length && S.errors.repos) return h + emptyState(esc(S.errors.repos), { warn: true, btn: '重试', act: 'refresh' });
  if (!list.length) return h + emptyState(S.mode === 'public' ? '该用户没有公开仓库' : '还没有仓库', { icon: '◇' });
  return h + '<div class="list">' + list.map((r, i) => repoRow(r, i, 'repos')).join('') + '</div>';
}

const RENDER = { ov: pageOverview, notif: pageNotifs, task: pageTasks, contrib: pageContrib, explore: pageExplore, repos: pageRepos };

/* ================= 渲染 ================= */
function renderTopbar() {
  const tb = $('#topbar');
  let right = '';
  if (S.mode === 'demo') right = '<span class="tb-dot" title="演示数据"></span>';
  else {
    const u = S.data.user;
    if (u && u.avatar) right = '<span class="avatar"><img src="' + esc(u.avatar) + '" alt="" referrerpolicy="no-referrer" onerror="this.parentNode.textContent=\'' + esc((S.login || 'G')[0].toUpperCase()) + '\'"></span>';
    else if (S.login) right = '<span class="avatar">' + esc(S.login[0].toUpperCase()) + '</span>';
    else right = '<span class="tb-dot"></span>';
  }
  tb.innerHTML = '<span class="tb-time">' + fmtClock(new Date()) + '</span>' +
    '<span class="tb-right">' +
      '<button class="sync' + (S.loading ? ' busy' : '') + '" data-act="refresh" title="刷新" aria-label="刷新">' + SYNC_SVG + '</button>' +
      right +
    '</span>';
}

function renderDots() {
  $('#dots').innerHTML = PAGE_IDS.map((id, i) =>
    '<button class="' + (i === S.page ? 'on' : '') + '" data-goto="' + i + '" aria-label="第 ' + (i + 1) + ' 页"></button>').join('');
}

function transition(dir) {
  const view = $('#view');
  view.classList.remove('anim-left', 'anim-right');
  void view.offsetWidth;
  view.classList.add(dir > 0 ? 'anim-left' : 'anim-right');
}

function renderPage(dir) {
  const view = $('#view');
  view.className = 'content';
  view.innerHTML = RENDER[PAGE_IDS[S.page]]();
  if (dir) transition(dir);
  view.scrollTop = 0;
}

function showGate(msg) {
  if (msg !== undefined) S.gateMsg = msg || '';
  const view = $('#view');
  view.className = 'content gate';
  $('#dots').innerHTML = '';
  const isTok = S.gate === 'token';
  view.innerHTML =
    '<div class="setup">' +
      '<div class="setup-mark">' + MARK_SVG + '</div>' +
      '<h1>GitHub 手表端</h1>' +
      '<p>' + (isTok ? '粘贴 Personal Access Token，读取通知、PR/Issue 待办、贡献日历与仓库动态。' : '输入 GitHub 用户名，只读查看公开动态、Star 与仓库。') + '</p>' +
      (S.gateMsg ? '<div class="setup-err">' + esc(S.gateMsg) + '</div>' : '') +
      (isTok
        ? '<input id="cred" type="password" placeholder="ghp_… 或 github_pat_…" autocomplete="off" spellcheck="false">'
        : '<input id="cred" type="text" placeholder="GitHub 用户名，如 torvalds" autocomplete="off" spellcheck="false">') +
      '<button class="btn btn-primary" data-act="connect">' + (isTok ? '连接 GitHub' : '只读进入') + '</button>' +
      '<div class="gate-extra">' +
        '<button class="btn btn-ghost" data-act="gateswitch">' + (isTok ? '改用公开只读模式' : '改用 Token 登录') + '</button>' +
        '<button class="btn btn-ghost" data-act="demo">看演示数据</button>' +
      '</div>' +
      '<p class="setup-tip">' + (isTok ? 'Token 只存在本机浏览器，直接请求 api.github.com，不经过任何中间服务器。' : '匿名配额 60 次/小时，贡献日历与通知不可用。') + '</p>' +
    '</div>';
}

function render() {
  renderTopbar();
  if (!S.mode) { showGate(); return; }
  renderDots();
  renderPage();
  $('#dots').innerHTML = PAGE_IDS.map((id, i) =>
    '<button class="' + (i === S.page ? 'on' : '') + '" data-goto="' + i + '" aria-label="第 ' + (i + 1) + ' 页"></button>').join('');
}

let toastTimer = null;
function toast(msg) {
  const el = $('#toast');
  el.textContent = msg;
  el.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.remove('show'), 1600);
}

/* ================= 详情浮层 ================= */
function openSheet(spec) {
  S.sheet = spec;
  renderSheet();
  $('#sheet').classList.add('open');
}
function closeSheet() {
  S.sheet = null;
  $('#sheet').classList.remove('open');
}
function renderSheet() {
  const sh = $('#sheet'), spec = S.sheet;
  if (!spec) return;
  let html = '';
  if (spec.kind === 'notif') {
    const n = (S.data.notifs || [])[spec.i];
    if (!n) { closeSheet(); return; }
    const b = badgeOf(n.type), r = REASON[n.reason] || [n.reason, 'r-grey'];
    html = '<div class="sheet-inner">' +
      '<div class="sh-top"><span class="badge ' + b[1] + '">' + b[0] + '</span><span class="sh-kicker">' + esc(n.repo) + '</span></div>' +
      '<h3 class="sh-title">' + esc(n.title) + '</h3>' +
      '<p class="sh-sub"><span class="chip ' + r[1] + '">' + esc(r[0]) + '</span><span class="time">' + timeAgo(n.time) + '</span></p>' +
      '<div class="sh-acts">' +
        (n.unread ? '<button class="btn btn-primary" data-act="read" data-i="' + spec.i + '">标为已读</button>' : '') +
        '<a class="btn btn-ghost" href="' + esc(n.url) + '" target="_blank" rel="noopener">在 GitHub 打开 <span class="arr">↗</span></a>' +
      '</div></div>';
  } else if (spec.kind === 'task') {
    const t = (S.data[spec.key] || [])[spec.i];
    if (!t) { closeSheet(); return; }
    const body = t._body != null ? t._body : (t.body || '');
    html = '<div class="sheet-inner">' +
      '<div class="sh-top"><span class="badge ' + (t.isPR ? 'b-pr' : 'b-is') + '">' + (t.isPR ? 'PR' : 'IS') + '</span>' +
        '<span class="sh-kicker">' + esc(t.repo) + ' #' + t.number + '</span></div>' +
      '<h3 class="sh-title">' + esc(t.title) + '</h3>' +
      '<p class="sh-sub">' + t.labels.slice(0, 2).map(l => '<span class="chip r-grey">' + esc(l.name) + '</span>').join('') +
        '<span class="time">' + (t.comments ? t.comments + ' 条评论 · ' : '') + timeAgo(t.time) + '</span></p>' +
      (body ? '<div class="sh-body">' + esc(body.slice(0, 800)) + '</div>' : '') +
      '<div class="sh-acts"><a class="btn btn-primary" href="' + esc(t.url) + '" target="_blank" rel="noopener">在 GitHub 打开 <span class="arr">↗</span></a></div>' +
      '</div>';
  } else {
    const r = (S.data[spec.src] || [])[spec.i];
    if (!r) { closeSheet(); return; }
    html = '<div class="sheet-inner">' +
      '<div class="sh-top"><span class="sh-kicker">' + esc(r.full) + '</span></div>' +
      '<h3 class="sh-title">' + esc(r.desc || '暂无描述') + '</h3>' +
      '<p class="sh-sub">' +
        (r.lang ? '<span class="lang"><i style="background:' + langColor(r.lang) + '"></i>' + esc(r.lang) + '</span>' : '') +
        '<span class="stars">★ ' + compact(r.stars) + '</span>' +
        '<span class="time">' + timeAgo(r.pushed) + '推送</span>' +
      '</p>' +
      '<div class="sh-stat">' + (r.issues != null ? '<span>开放 Issue ' + r.issues + '</span>' : '') + (r.priv ? '<span>私有仓库</span>' : '') + '</div>' +
      '<div class="sh-acts"><a class="btn btn-primary" href="' + esc(r.url) + '" target="_blank" rel="noopener">在 GitHub 打开 <span class="arr">↗</span></a></div>' +
      '</div>';
  }
  sh.innerHTML = html + '<button class="sh-close" data-act="closesheet" aria-label="关闭"><span>×</span></button>';
}

/* ================= 交互动作 ================= */
async function refresh(quiet) {
  if (!S.mode || S.mode === 'demo') { if (S.mode === 'demo') render(); return; }
  if (S.loading) return;
  S.loading = true; S.loadErr = null;
  renderTopbar();
  let out;
  try {
    out = S.mode === 'token' ? await loadToken() : await loadPublic();
  } catch (err) {
    S.loading = false;
    if (err.status === 401 || (S.mode === 'public' && err.status === 404)) {
      S.mode = null; S.token = null; S.gate = 'token';
      store.del('token'); store.del('mode');
      showGate(err.status === 404 ? '找不到该用户，请检查用户名。' : 'Token 无效或已过期，请重新生成后填入。');
      return;
    }
    S.loadErr = err.message;
    render();
    return;
  }
  if (out.anyAuthError) {
    S.loading = false; S.mode = null; S.token = null; S.gate = 'token';
    store.del('token'); store.del('mode');
    showGate('Token 权限不足或已失效，请确认勾选了 repo 与 notifications。');
    return;
  }
  S.data = out.data;
  S.errors = out.errors || {};
  S.fetchedAt = Date.now();
  S.loading = false;
  store.set('cache.' + S.mode, { data: S.data, login: S.login, at: S.fetchedAt });
  if (S.sheet) closeSheet();
  render();
  if (!quiet) toast('已同步');
}

async function connect() {
  const input = $('#cred');
  const v = ((input && input.value) || '').trim();
  if (!v) { showGate(S.gate === 'token' ? '请先粘贴 Token' : '请先输入用户名'); return; }
  if (S.gate === 'token') {
    if (!/^(gh[pousr]_|github_pat_)/.test(v)) { showGate('看起来不像 GitHub Token，应以 ghp_ / gho_ / github_pat_ 开头'); return; }
    S.token = v; S.mode = 'token'; S.login = null;
    store.set('token', v); store.set('mode', 'token'); store.del('login');
  } else {
    if (!/^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})$/.test(v)) { showGate('用户名格式不正确'); return; }
    S.token = null; S.login = v; S.mode = 'public';
    store.set('mode', 'public'); store.set('login', v); store.del('token');
  }
  S.data = emptyData(); S.errors = {}; S.loadErr = null; S.page = 0; S.gateMsg = '';
  store.del('cache.' + S.mode);
  render();
  await refresh(true);
}

async function markRead(i) {
  const n = (S.data.notifs || [])[i];
  if (!n) return;
  if (S.mode === 'demo') { n.unread = false; closeSheet(); render(); toast('已标为已读（演示）'); return; }
  try {
    await gh('/notifications/threads/' + n.id, { method: 'PUT' });
    n.unread = false;
    closeSheet(); render(); toast('已标为已读');
  } catch (e) { toast(e.message || '操作失败'); }
}

async function markAllRead() {
  if (S.mode === 'demo') { (S.data.notifs || []).forEach(n => n.unread = false); render(); toast('已全部已读（演示）'); return; }
  try {
    await gh('/notifications', {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ last_read_at: new Date().toISOString() }),
    });
    (S.data.notifs || []).forEach(n => n.unread = false);
    render(); toast('全部已读');
  } catch (e) { toast(e.message || '操作失败'); }
}

async function loadTaskBody(key, i) {
  const t = (S.data[key] || [])[i];
  if (!t || t._body != null || S.mode !== 'token') return;
  try {
    const raw = await gh('/repos/' + t.repo + '/issues/' + t.number);
    t._body = raw.body || '';
  } catch (e) {
    t._body = '';
  }
  if (S.sheet && S.sheet.kind === 'task' && S.sheet.key === key && S.sheet.i === i) renderSheet();
}

function goto(p, dir) {
  const n = PAGE_IDS.length;
  p = ((p % n) + n) % n;
  if (p === S.page) return;
  const d = dir != null ? dir : (p > S.page ? 1 : -1);
  S.page = p;
  closeSheet();
  renderPage(d);
  renderDots();
}

/* ================= 事件绑定 ================= */
const face = $('#face');

face.addEventListener('click', e => {
  if (e.target.id === 'sheet') { closeSheet(); return; }
  const el = e.target.closest('[data-act],[data-open],[data-goto]');
  if (!el) return;

  if (el.dataset.goto != null) { goto(Number(el.dataset.goto)); return; }

  if (el.dataset.open) {
    const kind = el.dataset.open, i = Number(el.dataset.i);
    if (kind === 'notif') openSheet({ kind: 'notif', i });
    else if (kind === 'task') {
      const key = el.dataset.key;
      openSheet({ kind: 'task', key, i });
      loadTaskBody(key, i);
    } else openSheet({ kind: 'repo', src: el.dataset.src, i });
    return;
  }

  switch (el.dataset.act) {
    case 'refresh': if (S.mode === 'demo') { toast('演示数据'); } else refresh(); break;
    case 'tasktab': {
      const to = Number(el.dataset.i);
      const d = to > S.tab.task ? 1 : -1;
      S.tab.task = to;
      renderPage(d);
      break;
    }
    case 'extab': S.tab.explore = Number(el.dataset.i); renderPage(1); break;
    case 'closesheet': closeSheet(); break;
    case 'read': markRead(Number(el.dataset.i)); break;
    case 'readall': markAllRead(); break;
    case 'gate': S.gate = S.mode === 'public' || !S.token ? 'token' : 'token'; S.gateMsg = ''; showGate(''); break;
    case 'gateswitch': S.gate = S.gate === 'token' ? 'public' : 'token'; S.gateMsg = ''; showGate(''); break;
    case 'connect': connect(); break;
    case 'demo':
      S.mode = 'demo'; S.login = null; S.token = null; S.gateMsg = '';
      store.set('mode', 'demo'); store.del('token'); store.del('login');
      S.data = demoData(); S.errors = {}; S.loadErr = null; S.fetchedAt = Date.now(); S.page = 0;
      render(); toast('演示数据已载入');
      break;
  }
});

/* ---- 键盘输入：回车提交 ---- */
face.addEventListener('keydown', e => {
  if (e.key === 'Enter' && e.target.id === 'cred') { e.preventDefault(); connect(); }
});

/* ---- 左右滑动切页 / 下滑关闭浮层 ---- */
let ptr = null;
face.addEventListener('pointerdown', e => {
  if (e.target.closest('.crown')) return;
  ptr = { x: e.clientX, y: e.clientY, t: Date.now(), id: e.pointerId };
});
face.addEventListener('pointerup', e => {
  if (!ptr) return;
  const dx = e.clientX - ptr.x, dy = e.clientY - ptr.y, dt = Date.now() - ptr.t;
  const k = stageScale();
  const ndx = dx / k, ndy = dy / k;
  ptr = null;
  if (dt > 700) return;
  if (S.sheet) {
    if (ndy > 46 || Math.abs(ndx) > 60) closeSheet();
    return;
  }
  if (!S.mode) return;
  if (Math.abs(ndx) > 42 && Math.abs(ndx) > Math.abs(ndy) * 1.4) goto(S.page + (ndx < 0 ? 1 : -1), ndx < 0 ? 1 : -1);
});
face.addEventListener('pointercancel', () => { ptr = null; });

/* ---- 表冠拖动滚动 ---- */
let crownDrag = null;
$('#crown').addEventListener('pointerdown', e => {
  e.preventDefault();
  crownDrag = { y: e.clientY, top: $('#view').scrollTop };
  $('#crown').setPointerCapture(e.pointerId);
});
$('#crown').addEventListener('pointermove', e => {
  if (!crownDrag) return;
  const k = stageScale();
  $('#view').scrollTop = crownDrag.top + (e.clientY - crownDrag.y) / k * 1.6;
});
$('#crown').addEventListener('pointerup', () => { crownDrag = null; });
$('#crown').addEventListener('pointercancel', () => { crownDrag = null; });

/* ---- 滚轮：横向切换 / 纵向滚动 ---- */
let wheelLock = 0;
face.addEventListener('wheel', e => {
  if (!S.mode || S.sheet) return;
  if (Math.abs(e.deltaX) > Math.abs(e.deltaY) && Math.abs(e.deltaX) > 6) {
    e.preventDefault();
    const now = Date.now();
    if (now - wheelLock < 420) return;
    wheelLock = now;
    goto(S.page + (e.deltaX > 0 ? 1 : -1), e.deltaX > 0 ? 1 : -1);
  }
}, { passive: false });

/* ---- 键盘 ---- */
document.addEventListener('keydown', e => {
  if (e.target && /INPUT|TEXTAREA/.test(e.target.tagName)) return;
  if (e.key === 'ArrowRight') goto(S.page + 1, 1);
  else if (e.key === 'ArrowLeft') goto(S.page - 1, -1);
  else if (e.key === 'Escape') closeSheet();
  else if (/^[1-6]$/.test(e.key) && S.mode) goto(Number(e.key) - 1);
});

/* ================= 缩放适配 ================= */
function stageScale() {
  return Number(getComputedStyle($('#scale')).getPropertyValue('--k')) || 1;
}
function fitStage() {
  const k = clamp((Math.min(window.innerWidth, window.innerHeight) - 34) / 438, 0.42, 1);
  const el = $('#scale');
  el.style.setProperty('--k', k);
  el.style.transform = 'scale(' + k + ')';
  const cut = -(1 - k) * 210;
  el.style.margin = cut + 'px';
}

/* ================= 启动 ================= */
function boot() {
  /* 原生壳（Android APK）会在 <head> 注入 __GHW_NATIVE__ */
  const native = window.__GHW_NATIVE__ === 1;
  if (native) document.documentElement.classList.add('native');

  /* 供原生返回键调用：先关浮层，再回概览，最后交还系统退出 */
  window.__ghwBack = function () {
    if (S.sheet) { closeSheet(); return true; }
    if (S.mode && S.page !== 0) { goto(0, -1); return true; }
    return false;
  };

  fitStage();
  window.addEventListener('resize', fitStage);

  const mode = store.get('mode');
  const token = store.get('token');
  const login = store.get('login');

  if (mode === 'demo') {
    S.mode = 'demo';
    S.data = demoData();
    S.fetchedAt = Date.now();
  } else if (mode === 'token' && token) {
    S.mode = 'token'; S.token = token; S.login = login || null;
    const cache = store.get('cache.token');
    if (cache && cache.data) { S.data = cache.data; S.fetchedAt = cache.at || 0; S.login = cache.login || S.login; }
  } else if (mode === 'public' && login) {
    S.mode = 'public'; S.login = login;
    const cache = store.get('cache.public');
    if (cache && cache.data) { S.data = cache.data; S.fetchedAt = cache.at || 0; }
  }

  S.page = 0;
  render();
  if (S.mode === 'token' || S.mode === 'public') refresh(true);

  /* 时钟与自动刷新 */
  setInterval(() => { if (S.mode) renderTopbar(); }, 20000);
  setInterval(() => {
    if (!S.mode || S.mode === 'demo' || S.loading) return;
    if (document.visibilityState === 'visible') refresh(true);
  }, 120000);
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible' && (S.mode === 'token' || S.mode === 'public') && Date.now() - S.fetchedAt > 120000) refresh(true);
  });

  /* Service Worker（离线外壳）：APK 内资源本来就在本地，且需避免升级后命中旧缓存，故跳过 */
  if (!native && 'serviceWorker' in navigator && location.protocol.startsWith('http')) {
    navigator.serviceWorker.register('./sw.js').catch(() => {});
  }
}

boot();
})();
