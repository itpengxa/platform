import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { defineConfig } from 'vite';

const rootDir = path.dirname(fileURLToPath(import.meta.url));

/**
 * 构建产物直接写入 Spring Boot 静态资源目录（随仓库提交，plain `mvn package` 无需 Node）。
 * emptyOutDir: true 保证每次构建完整重建，不残留旧版本 picker / 旧页面 / 旧哈希资源。
 */
const outDir = path.resolve(rootDir, '../platform-bootstrap/src/main/resources/static');

/**
 * Picker 版本治理：
 * - 唯一源码：src/picker/geo-picker.js
 * - canonical 产物：/api/geo-picker.js
 * - 兼容别名产物：/api/geo-picker-1.1.7.js（当前版）、/api/geo-picker-1.1.6.js（上一版），与 canonical 字节一致
 * - 旧版 1.1.3 / 1.1.4 已下线，不再产出
 * 版本号从源码读取并校验页面断言，避免脚本版本与页面版本检查漂移。
 */
const pickerSourcePath = path.resolve(rootDir, 'src/picker/geo-picker.js');
const pickerSource = fs.readFileSync(pickerSourcePath, 'utf8');
const pickerVersionMatch = pickerSource.match(/const PICKER_VERSION\s*=\s*'([^']+)'/);
if (!pickerVersionMatch) {
  throw new Error(`[vite.config] 无法从 ${pickerSourcePath} 读取 PICKER_VERSION`);
}
const PICKER_VERSION = pickerVersionMatch[1];
const PICKER_COMPAT_VERSIONS = ['1.1.7', '1.1.6'];
if (!PICKER_COMPAT_VERSIONS.includes(PICKER_VERSION)) {
  throw new Error(
    `[vite.config] 当前 PICKER_VERSION=${PICKER_VERSION} 未包含在 PICKER_COMPAT_VERSIONS=${JSON.stringify(PICKER_COMPAT_VERSIONS)} 中，请同步维护兼容别名`
  );
}
const pickerPagePath = path.resolve(rootDir, 'public/api/geo-picker.html');
const pickerPageHtml = fs.readFileSync(pickerPagePath, 'utf8');
if (!pickerPageHtml.includes(`PlatformGeoPicker.version !== '${PICKER_VERSION}'`)) {
  throw new Error(
    `[vite.config] ${pickerPagePath} 的版本断言与 PICKER_VERSION=${PICKER_VERSION} 不一致，请同步更新`
  );
}
const PICKER_BANNER =
  `/*! Platform GEO Picker v${PICKER_VERSION} | canonical: /api/geo-picker.js | ` +
  `compat aliases: ${PICKER_COMPAT_VERSIONS.map((v) => `/api/geo-picker-${v}.js`).join(', ')} */\n`;

/** 需要保持固定 URL 的 JS 入口（历史页面/外部接入方直接引用这些路径，不能带 hash）。 */
const FIXED_JS_ENTRIES = new Set([
  'api/geo-picker',
  'admin/common/http',
  'admin/common/dict',
  'admin/common/pager',
]);

/**
 * 开发服务器映射：构建产物才有固定路径的脚本（admin/common/*.js、api/geo-picker*.js）
 * 在 dev 下直接回源到源码，保证 legacy 页面与 picker 预览页在 `npm run dev` 下也可用。
 */
const DEV_LEGACY_FILES = {
  '/admin/common/http.js': 'src/admin/common/http.js',
  '/admin/common/dict.js': 'src/admin/common/dict.js',
  '/admin/common/pager.js': 'src/admin/common/pager.js',
  '/api/geo-picker.js': 'src/picker/geo-picker.js',
  '/api/geo-picker-1.1.7.js': 'src/picker/geo-picker.js',
  '/api/geo-picker-1.1.6.js': 'src/picker/geo-picker.js',
};

/** 本地联调代理（dev / preview 共用）；仅代理后端 API 前缀，不影响静态页。 */
const API_PROXY = {
  '/api/geo/': { target: 'http://localhost:8088', changeOrigin: true },
  '/api/platform/': { target: 'http://localhost:8088', changeOrigin: true },
  '/admin/geo/': { target: 'http://localhost:8088', changeOrigin: true },
  '/admin/platform/': { target: 'http://localhost:8088', changeOrigin: true },
};

/**
 * 1) 为 canonical picker 加来源/版本 banner；
 * 2) 生成兼容别名文件（与 canonical 字节一致，避免多份实现漂移）。
 */
function pickerCompatAliasesPlugin() {
  return {
    name: 'platform-geo-picker-compat-aliases',
    enforce: 'post',
    generateBundle(_options, bundle) {
      const canonical = bundle['api/geo-picker.js'];
      if (!canonical || canonical.type !== 'chunk') {
        this.error('未找到 canonical picker 构建产物 api/geo-picker.js');
      }
      if (!canonical.code.startsWith(PICKER_BANNER)) {
        canonical.code = PICKER_BANNER + canonical.code;
      }
      for (const version of PICKER_COMPAT_VERSIONS) {
        this.emitFile({
          type: 'asset',
          fileName: `api/geo-picker-${version}.js`,
          source: canonical.code,
        });
      }
    },
  };
}

/** 仅 dev 生效：让固定路径的构建脚本在未构建时也可被页面直接加载。 */
function legacyStaticDevPlugin() {
  return {
    name: 'platform-geo-legacy-static-dev',
    apply: 'serve',
    configureServer(server) {
      server.middlewares.use((req, res, next) => {
        let url = (req.url || '').split('?')[0];
        // 与后端 AdminPageController 对齐：/admin 与 /admin/ 都落到管理端首页
        if (url === '/admin' || url === '/admin/') {
          req.url = '/admin/index.html';
          next();
          return;
        }
        const rel = DEV_LEGACY_FILES[url];
        if (!rel) {
          next();
          return;
        }
        res.setHeader('Content-Type', 'application/javascript; charset=utf-8');
        res.setHeader('Cache-Control', 'no-store');
        res.end(fs.readFileSync(path.resolve(rootDir, rel), 'utf8'));
      });
    },
  };
}

export default defineConfig({
  root: rootDir,
  publicDir: 'public',
  // 多页工程，不做 SPA fallback；未命中的静态路径保持 404，便于发现坏链。
  appType: 'mpa',
  server: {
    port: 5173,
    strictPort: true,
    proxy: API_PROXY,
  },
  preview: {
    port: 4173,
    strictPort: true,
    proxy: API_PROXY,
  },
  plugins: [legacyStaticDevPlugin(), pickerCompatAliasesPlugin()],
  build: {
    outDir,
    emptyOutDir: true,
    target: 'es2017',
    minify: 'oxc',
    assetsDir: 'assets',
    sourcemap: false,
    manifest: false,
    // 单入口且无动态 import / modulepreload，关闭 polyfill 注入，保持产物精简可预测。
    modulePreload: false,
    reportCompressedSize: true,
    rollupOptions: {
      input: {
        // Vite HTML 入口：抽取内联 CSS/JS 后打包压缩，输出 /geo-validator.html + /assets/*
        'geo-validator': path.resolve(rootDir, 'geo-validator.html'),
        // Picker SDK 唯一源码 → /api/geo-picker.js（+ 由插件生成兼容别名）
        'api/geo-picker': pickerSourcePath,
        // 管理端公共脚本 → 固定路径 /admin/common/*.js（legacy 页面按相对路径引用）
        'admin/common/http': path.resolve(rootDir, 'src/admin/common/http.js'),
        'admin/common/dict': path.resolve(rootDir, 'src/admin/common/dict.js'),
        'admin/common/pager': path.resolve(rootDir, 'src/admin/common/pager.js'),
      },
      output: {
        entryFileNames: (chunk) => {
          if (FIXED_JS_ENTRIES.has(chunk.name)) return `${chunk.name}.js`;
          return 'assets/[name]-[hash].js';
        },
        chunkFileNames: 'assets/[name]-[hash].js',
        assetFileNames: 'assets/[name]-[hash][extname]',
      },
    },
  },
});
