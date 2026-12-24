#!/usr/bin/env node
/**
 * 构建产物校验（零第三方依赖，Node >= 20）。
 *
 * 用法：
 *   cd frontend && npm run build && npm run check
 *
 * 校验内容：
 *   1. 后端依赖的静态 URL 全部存在（admin / api / geo-validator），且构建树没有多余/陈旧文件；
 *   2. 旧版 picker（1.1.3 / 1.1.4）已清除，1.1.7 / 1.1.6 兼容别名与 canonical 字节一致；
 *   3. picker 运行时版本（VM 执行）与 HTML 版本断言、预览页文案一致；
 *   4. admin/common/*.js 经压缩后仍正确挂载全局对象（VM 执行 + 方法烟测）；
 *   5. geo-validator.html 使用外部 hash 资源、保留 embed 逻辑，内联事件处理器均已在 JS 中挂到 window；
 *   6. 所有 HTML 的相对/绝对静态引用（src / href / data-page）均可解析到构建树内文件。
 */
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const scriptDir = path.dirname(fileURLToPath(import.meta.url));
const frontendDir = path.resolve(scriptDir, '..');
const outDir = path.resolve(frontendDir, '../platform-bootstrap/src/main/resources/static');

const PICKER_VERSION = '1.1.7';
const PICKER_ALIASES = ['1.1.6', '1.1.7'];
const ADMIN_PAGES = [
  'admins', 'cache', 'clients', 'dashboard', 'debug', 'oplog',
  'picker', 'regions-l5', 'regions', 'reports', 'settings', 'tokens',
];
const ADMIN_COMMON = ['dict.js', 'http.js', 'pager.js'];
const VALIDATOR_HANDLERS = [
  'onLangChange', 'onTokenSaved', 'issueToken', 'cascadeSearch', 'refreshTree',
  'filterTree', 'switchTab', 'reverseGeocode', 'onCascade',
];
const VALIDATOR_INLINE_BUILTINS = new Set([
  'document', 'getElementById', 'Number', 'String', 'if', 'for', 'while', 'switch', 'return',
]);

const EXPECTED_FIXED_FILES = [
  'admin/index.html',
  'admin/login.html',
  ...ADMIN_PAGES.map((p) => `admin/pages/${p}.html`),
  ...ADMIN_COMMON.map((f) => `admin/common/${f}`),
  'admin/vendor/echarts.min.js',
  'api/geo-picker.html',
  'api/geo-picker.js',
  ...PICKER_ALIASES.map((v) => `api/geo-picker-${v}.js`),
  'geo-validator.html',
];

const results = [];
const failures = [];

function check(name, fn) {
  try {
    const detail = fn();
    results.push({ name, detail: detail || '' });
  } catch (err) {
    failures.push({ name, error: err.message });
  }
}

function assert(condition, message) {
  if (!condition) throw new Error(message);
}

function read(rel) {
  return fs.readFileSync(path.join(outDir, rel), 'utf8');
}

function sha256(buf) {
  return crypto.createHash('sha256').update(buf).digest('hex');
}

function walkFiles(dir, base = dir, acc = []) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      walkFiles(full, base, acc);
    } else if (entry.isFile()) {
      acc.push(path.relative(base, full).split(path.sep).join('/'));
    }
  }
  return acc.sort();
}

/** 在隔离 VM 中执行构建后的经典脚本；window 指向沙箱全局，还原浏览器全局语义。 */
function loadClassicScript(rel) {
  const code = read(rel);
  const sandbox = {};
  sandbox.window = sandbox;
  sandbox.self = sandbox;
  vm.runInNewContext(code, sandbox, { filename: rel, timeout: 5000 });
  return sandbox;
}

// ---------------------------------------------------------------------------
// 1. 构建树文件集合
// ---------------------------------------------------------------------------
check('构建目录存在', () => {
  assert(fs.existsSync(outDir) && fs.statSync(outDir).isDirectory(), `缺少构建输出目录：${outDir}`);
  return outDir;
});

let actualFiles = [];
let validatorHtml = '';
let validatorAssets = { js: '', css: '' };

check('构建树文件集合与预期一致（无陈旧文件）', () => {
  actualFiles = walkFiles(outDir);
  validatorHtml = read('geo-validator.html');
  const assets = actualFiles.filter((f) => f.startsWith('assets/'));
  validatorAssets.js = assets.find((f) => /^assets\/geo-validator-[A-Za-z0-9_-]+\.js$/.test(f)) || '';
  validatorAssets.css = assets.find((f) => /^assets\/geo-validator-[A-Za-z0-9_-]+\.css$/.test(f)) || '';
  assert(validatorAssets.js, '未找到 geo-validator 的 hash JS 资源（assets/geo-validator-*.js）');
  assert(validatorAssets.css, '未找到 geo-validator 的 hash CSS 资源（assets/geo-validator-*.css）');
  assert(assets.length === 2, `assets/ 下应只有 2 个资源（js/css），实际：${assets.join(', ') || '(空)'}`);

  const expected = [...EXPECTED_FIXED_FILES, validatorAssets.js, validatorAssets.css].sort();
  const missing = expected.filter((f) => !actualFiles.includes(f));
  const unexpected = actualFiles.filter((f) => !expected.includes(f));
  assert(missing.length === 0, `缺少文件：${missing.join(', ')}`);
  assert(unexpected.length === 0, `存在多余/陈旧文件：${unexpected.join(', ')}`);
  return `${actualFiles.length} 个文件`;
});

check('旧版 picker 1.1.3 / 1.1.4 已清除', () => {
  for (const old of ['api/geo-picker-1.1.3.js', 'api/geo-picker-1.1.4.js']) {
    assert(!actualFiles.includes(old), `仍存在旧版文件：${old}`);
  }
  const apiFiles = actualFiles.filter((f) => f.startsWith('api/'));
  const expectedApi = ['api/geo-picker.html', 'api/geo-picker.js', ...PICKER_ALIASES.map((v) => `api/geo-picker-${v}.js`)].sort();
  assert(JSON.stringify(apiFiles) === JSON.stringify(expectedApi), `api/ 目录文件异常：${apiFiles.join(', ')}`);
  const offenders = actualFiles
    .filter((f) => !f.startsWith('admin/vendor/'))
    .filter((f) => /geo-picker-1\.1\.[34]/.test(read(f)));
  assert(offenders.length === 0, `仍有文件引用旧版 picker：${offenders.join(', ')}`);
  return `api/ = ${apiFiles.join(', ')}`;
});

check('admin 页面与公共脚本齐全', () => {
  for (const page of ADMIN_PAGES) {
    assert(actualFiles.includes(`admin/pages/${page}.html`), `缺少 admin/pages/${page}.html`);
  }
  for (const f of ADMIN_COMMON) {
    assert(actualFiles.includes(`admin/common/${f}`), `缺少 admin/common/${f}`);
    assert(read(`admin/common/${f}`).length > 200, `admin/common/${f} 内容异常（过短）`);
  }
  return `${ADMIN_PAGES.length} 个页面 + ${ADMIN_COMMON.length} 个公共脚本`;
});

// ---------------------------------------------------------------------------
// 2. Picker 版本收敛与兼容别名
// ---------------------------------------------------------------------------
check('picker canonical 与 1.1.7 / 1.1.6 兼容别名字节一致', () => {
  const canonical = fs.readFileSync(path.join(outDir, 'api/geo-picker.js'));
  const canonicalHash = sha256(canonical);
  for (const v of PICKER_ALIASES) {
    const alias = fs.readFileSync(path.join(outDir, `api/geo-picker-${v}.js`));
    assert(sha256(alias) === canonicalHash, `api/geo-picker-${v}.js 与 canonical 不一致`);
  }
  return `sha256=${canonicalHash.slice(0, 12)}…（3 份一致，${(canonical.length / 1024).toFixed(2)} kB）`;
});

check('picker 运行时版本为 1.1.7（VM 执行 canonical + 别名）', () => {
  for (const rel of ['api/geo-picker.js', ...PICKER_ALIASES.map((v) => `api/geo-picker-${v}.js`)]) {
    const win = loadClassicScript(rel);
    const api = win.PlatformGeoPicker;
    assert(api && typeof api.open === 'function', `${rel} 未挂载 PlatformGeoPicker.open`);
    assert(api.version === PICKER_VERSION, `${rel} 版本为 ${api.version}，期望 ${PICKER_VERSION}`);
  }
  return `PlatformGeoPicker.version === '${PICKER_VERSION}'`;
});

check('geo-picker.html 加载 canonical 且版本断言一致', () => {
  const html = read('api/geo-picker.html');
  assert(/<script\s+src="geo-picker\.js"><\/script>/.test(html), 'geo-picker.html 未加载 canonical geo-picker.js');
  assert(html.includes(`PlatformGeoPicker.version !== '${PICKER_VERSION}'`), `geo-picker.html 版本断言不是 ${PICKER_VERSION}`);
  assert(html.includes(`未加载到 v${PICKER_VERSION}`), 'geo-picker.html 错误提示版本不一致');
  assert(!/<script[^>]+src=["']geo-picker-1\.1\.\d+\.js/.test(html), 'geo-picker.html 仍引用带版本号的 picker 脚本');
  return `script=geo-picker.js, assert=${PICKER_VERSION}`;
});

check('管理端选择器预览页版本文案一致', () => {
  const html = read('admin/pages/picker.html');
  assert(html.includes('geo-picker.js'), 'picker 预览页未标注 canonical 脚本名');
  assert(html.includes(`v${PICKER_VERSION}`), `picker 预览页缺少 v${PICKER_VERSION} 文案`);
  assert(html.includes(`_v: '${PICKER_VERSION}-'`), `picker 预览页 cache-buster 不是 ${PICKER_VERSION}`);
  assert(!/geo-picker-1\.1\.[34]/.test(html), 'picker 预览页仍引用旧版 picker');
  return `预览文案/cache-buster 均为 ${PICKER_VERSION}`;
});

// ---------------------------------------------------------------------------
// 3. 管理端公共脚本（minified 后仍为经典全局脚本）
// ---------------------------------------------------------------------------
check('admin/common/*.js 压缩后全局 API 完好（VM 执行）', () => {
  const httpWin = loadClassicScript('admin/common/http.js');
  const http = httpWin.AdminHttp;
  assert(http && typeof http.api === 'function' && typeof http.login === 'function', 'AdminHttp 挂载不完整');
  assert(http.escapeHtml('<a&"b">') === '&lt;a&amp;&quot;b&quot;&gt;', 'AdminHttp.escapeHtml 行为异常');

  const sb = { window: {} };
  sb.window = sb;
  for (const rel of ['admin/common/http.js', 'admin/common/dict.js', 'admin/common/pager.js']) {
    vm.runInNewContext(read(rel), sb, { filename: rel, timeout: 5000 });
  }
  const win = sb;
  assert(typeof win.AdminPager.mount === 'function', 'AdminPager.mount 未挂载');
  assert(win.AdminDict.statusTag(1).includes('启用'), 'AdminDict.statusTag(1) 行为异常');
  assert(win.AdminDict.sourceTag('user_report').includes('用户上报'), 'AdminDict.sourceTag 行为异常');
  for (const rel of ['admin/common/http.js', 'admin/common/dict.js', 'admin/common/pager.js']) {
    assert(!/^\s*(?:import|export)\s/m.test(read(rel)), `${rel} 含 ESM 语法，无法作为经典脚本加载`);
  }
  return 'AdminHttp / AdminDict / AdminPager 均可用且为经典脚本';
});

// ---------------------------------------------------------------------------
// 4. Validator 页面（Vite HTML 入口）
// ---------------------------------------------------------------------------
check('geo-validator.html 使用外部 hash 资源且保留 embed 逻辑', () => {
  assert(validatorHtml.includes(`src="/${validatorAssets.js}"`), `HTML 未引用 ${validatorAssets.js}`);
  assert(validatorHtml.includes(`href="/${validatorAssets.css}"`), `HTML 未引用 ${validatorAssets.css}`);
  assert(!/<style[\s>]/i.test(validatorHtml), 'geo-validator.html 仍含内联 <style>');
  assert(!validatorHtml.includes('TAG_COLORS'), 'geo-validator.html 仍含内联主脚本');
  assert(
    validatorHtml.includes("if(new URLSearchParams(location.search).get('embed')==='1')document.body.classList.add('embed');"),
    'embed 内联初始化脚本丢失'
  );
  return `${validatorAssets.js} (${fs.statSync(path.join(outDir, validatorAssets.js)).size} B), ${validatorAssets.css} (${fs.statSync(path.join(outDir, validatorAssets.css)).size} B)`;
});

check('geo-validator 内联事件处理器均已在 JS 中挂到 window', () => {
  const js = read(validatorAssets.js);
  assert(js.length > 8000, `validator JS 过小（${js.length} B），疑似构建异常`);
  assert(js.includes('Object.assign(window,'), 'validator JS 缺少内联事件桥接 Object.assign(window, ...)');
  assert(js.includes('window.onCascade'), 'validator JS 缺少 window.onCascade 桥接');
  for (const name of VALIDATOR_HANDLERS) {
    assert(js.includes(name), `validator JS 缺少处理器 ${name}`);
  }
  const html = validatorHtml;
  const calls = new Set();
  for (const m of html.matchAll(/<[^>]+\son[a-z]+\s*=\s*"([^"]*)"/gi)) {
    for (const call of m[1].matchAll(/([A-Za-z_$][\w$]*)\s*\(/g)) {
      calls.add(call[1]);
    }
  }
  const unresolved = [...calls].filter((name) => !VALIDATOR_HANDLERS.includes(name) && !VALIDATOR_INLINE_BUILTINS.has(name));
  assert(unresolved.length === 0, `HTML 内联事件调用了未桥接函数：${unresolved.join(', ')}`);
  assert(js.includes('onchange="onCascade(') && js.includes('window.onCascade'), '动态生成的 onCascade 内联处理器未桥接');
  return `桥接 ${VALIDATOR_HANDLERS.length} 个函数，HTML 内联调用 ${[...calls].sort().join(', ')}`;
});

// ---------------------------------------------------------------------------
// 5. HTML 引用解析（src / href / data-page）
// ---------------------------------------------------------------------------
function isExternalRef(ref) {
  return (
    !ref ||
    ref.startsWith('#') ||
    ref.startsWith('//') ||
    /^(?:javascript|mailto|tel|data|blob|about):/i.test(ref) ||
    /^https?:\/\//i.test(ref) ||
    /^\/(?:api\/(?:geo|platform)\/|admin\/(?:geo|platform)\/)/i.test(ref)
  );
}

function resolveStaticRef(fromRel, rawRef) {
  const cleanPath = rawRef.trim().split('#')[0].split('?')[0];
  if (!cleanPath) return { skipped: true };
  let target;
  if (cleanPath.startsWith('/')) {
    target = path.join(outDir, cleanPath.slice(1));
  } else {
    target = path.resolve(path.dirname(path.join(outDir, fromRel)), cleanPath);
  }
  if (cleanPath.endsWith('/')) {
    target = path.join(target, 'index.html');
  } else if (fs.existsSync(target) && fs.statSync(target).isDirectory()) {
    target = path.join(target, 'index.html');
  }
  return { target };
}

function collectHtmlRefs(html) {
  const refs = [];
  // 先收集 <script src>（包括 module script 与经典外部脚本）
  for (const m of html.matchAll(/<script\b[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>/gi)) {
    refs.push(m[1]);
  }
  // 去掉 script/style/注释后再收集普通标签属性，避免把内联 JS/CSS 文本误判为标签
  const stripped = html
    .replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, '')
    .replace(/<style\b[^>]*>[\s\S]*?<\/style>/gi, '')
    .replace(/<!--[\s\S]*?-->/g, '');
  for (const tag of stripped.matchAll(/<[a-zA-Z][\w-]*\b[^>]*>/g)) {
    for (const attr of tag[0].matchAll(/\b(?:src|href|data-page)\s*=\s*["']([^"']+)["']/gi)) {
      refs.push(attr[1]);
    }
  }
  return [...new Set(refs)];
}

check('所有 HTML 的相对/绝对静态引用均可解析', () => {
  const htmlFiles = actualFiles.filter((f) => f.endsWith('.html'));
  let refCount = 0;
  const broken = [];
  for (const rel of htmlFiles) {
    for (const rawRef of collectHtmlRefs(read(rel))) {
      if (isExternalRef(rawRef)) continue;
      refCount += 1;
      const { target } = resolveStaticRef(rel, rawRef);
      if (!target || !fs.existsSync(target) || !fs.statSync(target).isFile()) {
        broken.push(`${rel} -> ${rawRef}`);
      }
    }
  }
  assert(broken.length === 0, `存在无法解析的引用：\n  - ${broken.join('\n  - ')}`);
  return `${htmlFiles.length} 个 HTML，${refCount} 条静态引用全部命中`;
});

check('后端依赖入口路径全部存在', () => {
  const required = [
    'admin/index.html', 'admin/login.html', 'admin/pages/picker.html', 'admin/pages/debug.html',
    'admin/common/http.js', 'admin/common/dict.js', 'admin/common/pager.js',
    'api/geo-picker.html', 'api/geo-picker.js', 'api/geo-picker-1.1.7.js', 'api/geo-picker-1.1.6.js',
    'geo-validator.html',
  ];
  const missing = required.filter((f) => !actualFiles.includes(f));
  assert(missing.length === 0, `缺少入口：${missing.join(', ')}`);
  return `admin/、/api/、/geo-validator.html 入口齐全`;
});

// ---------------------------------------------------------------------------
// 汇总输出
// ---------------------------------------------------------------------------
const totalBytes = actualFiles.reduce((sum, f) => sum + fs.statSync(path.join(outDir, f)).size, 0);
console.log(`\n构建产物校验：${outDir}\n`);
for (const r of results) {
  console.log(`  ✓ ${r.name}${r.detail ? ` — ${r.detail}` : ''}`);
}
for (const f of failures) {
  console.log(`  ✗ ${f.name} — ${f.error}`);
}
console.log(`\n构建树：${actualFiles.length} 个文件，共 ${(totalBytes / 1024 / 1024).toFixed(2)} MB（picker 3 份共 ${(fs.statSync(path.join(outDir, 'api/geo-picker.js')).size * 3 / 1024).toFixed(1)} kB）`);

if (failures.length > 0) {
  console.error(`\n校验失败：${failures.length} 项未通过`);
  process.exit(1);
}
console.log(`校验通过：${results.length} 项全部通过\n`);
