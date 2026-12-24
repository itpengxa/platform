# Platform GEO 前端工程（frontend）

GEO 静态页面与 H5 选择器 SDK 的独立前端工程，使用 **Vite 8** 构建（原生 JS，无框架），产物直接输出到
`platform-bootstrap/src/main/resources/static/`，由 Spring Boot 原样提供访问。

- 构建产物随仓库提交：`mvn package` / 部署**不需要 Node 环境**。
- 后端路由与静态 URL 保持不变，无需修改任何 Java 代码。
- 本工程是静态页面的**唯一源码位置**；`platform-bootstrap/src/main/resources/static/` 是构建输出目录，**不要直接修改**（下次 `npm run build` 会被 `emptyOutDir` 清空重建）。

## 快速开始

环境要求：Node.js `^20.19` 或 `>= 22.12`（与 Vite 8 一致；实测 v24.24.0）、npm 11.x。

```bash
cd frontend

npm ci                 # 安装依赖（严格按 package-lock.json）
npm run build          # 构建 → 刷新 platform-bootstrap/src/main/resources/static/
npm run check          # 校验构建产物（零依赖 Node 脚本）
npm test               # = npm run build && npm run check

npm run dev            # 本地开发服务器 http://localhost:5173（API 代理到 localhost:8088）
npm run preview        # 预览构建产物 http://localhost:4173（API 代理到 localhost:8088）
```

> **关于 `NODE_ENV=production`**：本仓库/CI 环境可能预设 `NODE_ENV=production`，此时 npm 默认跳过
> devDependencies。`frontend/.npmrc` 已固定 `include=dev`，因此 `npm ci` 一定会安装 `vite`，无需额外加
> `--include=dev`。若在其它环境遇到 `vite: not found`，优先检查 `NODE_ENV` 与 `.npmrc`。

开发提示：

- `/geo-validator.html` 是 Vite HTML 入口；`/api/geo-picker.html`、`/admin/**` 来自 `public/` 源码。
- dev 下 `/admin`、`/admin/` 自动落到 `/admin/index.html`；`/admin/common/*.js`、`/api/geo-picker*.js`
  由 dev 中间件直接回源到 `src/`，无需先构建。
- dev / preview 的 `/api/geo/`、`/api/platform/`、`/admin/geo/`、`/admin/platform/` 代理到
  `http://localhost:8088`（后端需自行启动）；`/api/picker` 的后端 302 未在 dev 复刻，直接访问
  `/api/geo-picker.html?clientCode=demo&clientName=Demo&lang=en` 即可。
- 构建产物只保留固定入口名与内容哈希资源，不生成 sourcemap / manifest；重复构建字节级一致。

## 目录结构

```text
frontend/
├── package.json / package-lock.json / .npmrc
├── vite.config.mjs              # 构建入口、固定输出名、picker 兼容别名、dev/preview 代理
├── geo-validator.html           # Vite HTML 入口（/geo-validator.html）
├── src/
│   ├── picker/geo-picker.js     # 选择器 SDK 唯一源码（当前 v1.1.7，经典 IIFE）
│   ├── validator/
│   │   ├── main.js              # 从原 geo-validator.html 抽取的交互脚本（末尾桥接 window 内联事件）
│   │   └── validator.css        # 从原 geo-validator.html 抽取的样式
│   └── admin/common/            # AdminHttp / AdminDict / AdminPager（经典全局脚本）
│       ├── http.js
│       ├── dict.js
│       └── pager.js
├── public/                      # 原样复制到产物根目录（不经过 Vite 转换）
│   ├── admin/
│   │   ├── index.html / login.html
│   │   ├── pages/*.html         # 12 个管理端 iframe 子页
│   │   └── vendor/echarts.min.js
│   └── api/geo-picker.html      # 选择器 H5 壳页（加载 canonical geo-picker.js）
├── scripts/verify-build.mjs     # npm run check 校验脚本
└── README.md
```

## 构建产物与架构

`npm run build` 输出到 `../platform-bootstrap/src/main/resources/static/`（`emptyOutDir: true`，每次全量重建）：

| 源码 | 产物路径 | 处理方式 |
|------|----------|----------|
| `src/picker/geo-picker.js` | `/api/geo-picker.js` | Vite/Rollup 入口，Oxc 压缩；固定文件名 + 版本 banner |
| 同上（构建插件生成） | `/api/geo-picker-1.1.7.js`、`/api/geo-picker-1.1.6.js` | 与 canonical **字节一致**的兼容别名 |
| `src/admin/common/{http,dict,pager}.js` | `/admin/common/{http,dict,pager}.js` | 多入口打包 + 压缩；固定文件名，保持经典脚本全局语义 |
| `geo-validator.html` + `src/validator/{main.js,validator.css}` | `/geo-validator.html` + `/assets/geo-validator-<hash>.{js,css}` | Vite HTML 入口：内联 CSS/JS 抽取、打包、压缩、内容哈希 |
| `public/admin/**`、`public/api/geo-picker.html` | 与源码同路径 | `publicDir` 原样复制（不压缩、不改写相对路径） |
| `public/admin/vendor/echarts.min.js` | `/admin/vendor/echarts.min.js` | 已压缩的第三方库，原样复制 |

产物共 **25 个文件 / 约 1.17 MiB**（其中 `echarts.min.js` 约 1.03 MiB）：

```text
static/
├── geo-validator.html
├── assets/
│   ├── geo-validator-<hash>.js
│   └── geo-validator-<hash>.css
├── admin/
│   ├── index.html, login.html
│   ├── common/{http,dict,pager}.js
│   ├── pages/{admins,cache,clients,dashboard,debug,oplog,picker,regions-l5,regions,reports,settings,tokens}.html
│   └── vendor/echarts.min.js
└── api/
    ├── geo-picker.html
    ├── geo-picker.js
    ├── geo-picker-1.1.7.js
    └── geo-picker-1.1.6.js
```

### 为什么管理端页面仍走 `public/` 原样复制

管理端 14 个页面（`index.html`、`login.html`、`pages/*.html`）是历史内联脚本页面：内联 `onclick="search()"` 等
处理器依赖全局函数、公共脚本通过 `AdminHttp` / `AdminDict` / `AdminPager` 全局对象协作、页面在 iframe 内按
相对路径加载 `../common/*.js` 与 `../vendor/echarts.min.js`。强行改成 ES module 打包会改变全局作用域与事件
绑定语义，回归风险高、收益低，因此：

- 页面 HTML **原样复制**（仅两处有意的小改动，见下）；
- 页面引用的公共 JS 仍由 Vite 作为独立入口压缩，但保持**固定文件名 + 经典脚本 + 全局对象**；
- `geo-validator.html` 是单页自包含调试器，抽取 CSS/JS 后以 Vite HTML 入口打包，内联事件统一在
  `src/validator/main.js` 末尾挂到 `window`（`verify-build` 会静态核对桥接完整性）。

管理端相对 `HEAD` 的页面改动仅两处：

1. `admin/pages/admins.html`：移除失效的 `<link rel="stylesheet" href="../common/admin.css">`（该文件在仓库
   历史中从未存在，页面样式本就在内联 `<style>` 中；此前每次打开都会产生一个 404）。
2. `admin/pages/picker.html`：预览页脚本文案由 `geo-picker-1.1.7.js` 改为 `geo-picker.js（v1.1.7）`，与新的
   canonical 脚本名一致；cache-buster 仍为 `1.1.7-<timestamp>`。

### 后端 URL 兼容性

以下路径/路由保持可用且语义不变（`verify-build` 逐项校验）：

| 路径 | 说明 |
|------|------|
| `/admin`、`/admin/` | Spring forward → `/admin/index.html` |
| `/admin/login.html`、`/admin/pages/*.html` | 管理端页面；相对引用 `../common/*.js`、`../vendor/echarts.min.js` 均可解析 |
| `/admin/common/{http,dict,pager}.js` | 压缩后的固定路径全局脚本（`AdminHttp` / `AdminDict` / `AdminPager`） |
| `/geo-validator.html` | 调试器页面（引用 `/assets/geo-validator-<hash>.{js,css}`） |
| `/api/`、`/api`、`/api/validator` | Spring forward → `/geo-validator.html` |
| `/api/picker` | Spring 302 → `/api/geo-picker.html?clientCode=demo&clientName=Demo&lang=en` |
| `/api/geo-picker.html` | 选择器壳页，加载 canonical `/api/geo-picker.js`，版本断言 `1.1.7` |
| `/api/geo-picker.js` | canonical SDK（v1.1.7） |
| `/api/geo-picker-1.1.7.js`、`/api/geo-picker-1.1.6.js` | 兼容别名，与 canonical 字节一致 |

缓存策略不变：`StaticNoCacheFilter` 已对 `/api/geo-picker*` 与 `/admin/*.html|js|css` 设置 no-cache；
`/assets/geo-validator-<hash>.*` 为内容哈希资源，可被浏览器正常缓存；`/geo-validator.html` 与之前一样不经过
no-cache 过滤器（若后续要求 HTML 也不缓存，需要改 Java 过滤器，超出本次前端范围）。

## Picker 版本收敛（v1.1.7）

### 历史状态（5 份并存）

| 文件 | 内部版本 | 大小 | 说明 |
|------|----------|------|------|
| `geo-picker-1.1.3.js` | 1.1.3 | 22,920 B | 最早版本 |
| `geo-picker-1.1.4.js` | 1.1.4 | 31,172 B | 含「地址详情」弹窗、中文键（`L1国家`/`全名称` 等）；后续版本已移除该弹窗与中文键 |
| `geo-picker.js` | 1.1.6 | 26,338 B | 缺外部 token 注入、token 失效重签/通知、`lang` 自动模式 |
| `geo-picker-1.1.6.js` | **1.1.7** | 28,736 B | 文件名标 1.1.6，但代码内 `PICKER_VERSION` 已是 `1.1.7`；相比真正的 1.1.7 仅缺「空 `lang` 不传参」修复 |
| `geo-picker-1.1.7.js` | 1.1.7 | 28,964 B | 最新实现：外部 token 注入（`config.token`）、401/40101 自动重签或 `postMessage('token-invalid')` 通知宿主、请求重试、空 `lang` 走本地名、`keepOpen` 预览选中态等 |

### 选定 canonical：1.1.7

- 1.1.7 是最新实现；管理端预览页 `admin/pages/picker.html` 正是按 1.1.7 的契约编写（代签后通过 `?token=`
  注入、监听 `token-invalid` 消息自动刷新），`geo-picker.html` 也一直断言 `1.1.7`。
- 1.1.6 及更早缺少 token 注入/失效恢复与 `lang` 自动修复；1.1.4 的详情弹窗与中文键在 1.1.7 已废弃。
- 唯一源码：`frontend/src/picker/geo-picker.js`（由原 `geo-picker-1.1.7.js` 迁移，仅补充文件头注释；
  版本常量 `PICKER_VERSION = '1.1.7'` 不变）。

### 兼容映射与下线

| 路径 | 原内容 | 现处理 |
|------|--------|--------|
| `/api/geo-picker.js` | 原 1.1.6 | **canonical**：1.1.7（构建产物） |
| `/api/geo-picker-1.1.7.js` | 1.1.7 | **保留**：兼容别名，与 canonical 字节一致 |
| `/api/geo-picker-1.1.6.js` | 文件名 1.1.6、实际已报 1.1.7 | **保留**：上一版兼容别名，与 canonical 字节一致 |
| `/api/geo-picker-1.1.3.js` | 1.1.3 | **已移除**（构建产物不再包含），引用方改用 `/api/geo-picker.js` |
| `/api/geo-picker-1.1.4.js` | 1.1.4 | **已移除**（构建产物不再包含），引用方改用 `/api/geo-picker.js` |

说明：

- 三个可用路径（`geo-picker.js`、`-1.1.7.js`、`-1.1.6.js`）内容与 `PlatformGeoPicker.version` 完全一致；
  外部若按文件名锁 1.1.6/1.1.7，行为都是 1.1.7。
- 1.1.3 / 1.1.4 已从源码与产物移除，git 历史可回溯；如需临时兼容，可在旧请求入口做 301/302 重定向到
  `/api/geo-picker.js`（本次未加，因为后端无对应路由且要求不改 Java）。
- `geo-picker.html` 现在显式加载 `<script src="geo-picker.js">`（canonical），版本断言仍为 `1.1.7`。
- 构建期防漂移：`vite.config.mjs` 直接读取 `src/picker/geo-picker.js` 的 `PICKER_VERSION`，校验它包含在
  `PICKER_COMPAT_VERSIONS` 中，并校验 `public/api/geo-picker.html` 的版本断言一致，不一致则构建失败。

### 升级 picker 版本清单

1. 修改 `src/picker/geo-picker.js` 的 `PICKER_VERSION` 与实现；
2. 更新 `vite.config.mjs` 的 `PICKER_COMPAT_VERSIONS`（保留当前 + 上一版，下线更旧版本）；
3. 更新 `public/api/geo-picker.html` 中的两处 `1.1.7` 断言/提示；
4. 更新 `public/admin/pages/picker.html` 的 `.ver` 文案、`_v` cache-buster；
5. `npm ci && npm run build && npm run check`，连同构建产物一起提交。

## 构建校验（`npm run check`）

`scripts/verify-build.mjs` 零依赖，逐项检查（共 13 项）：

1. 构建目录存在；构建树文件集合与预期完全一致（25 个文件，**无陈旧/多余文件**）；
2. 旧版 `geo-picker-1.1.3.js` / `1.1.4.js` 不存在，`api/` 仅允许 4 个文件；
3. `admin/pages/*.html`（12 个）、`admin/common/*.js`（3 个）、`echarts.min.js` 等齐全；
4. picker canonical 与 1.1.7/1.1.6 别名字节一致（sha256）；VM 执行三份产物均得到
   `PlatformGeoPicker.version === '1.1.7'` 且 `open` 为函数；
5. `geo-picker.html` 加载 canonical `geo-picker.js` 且版本断言/提示均为 1.1.7；预览页文案/cache-buster 一致；
6. `admin/common/*.js` 在 VM 中执行后 `AdminHttp` / `AdminDict` / `AdminPager` 行为正常，且不含 ESM 语法；
7. `geo-validator.html` 使用外部 hash JS/CSS、保留 embed 内联脚本、不含内联主脚本；
8. validator 的内联事件处理器（`onLangChange` 等 9 个）均已桥接到 `window`，HTML 中内联事件调用的函数全部有桥接；
9. 所有 16 个 HTML 的 `src` / `href` / `data-page` 静态引用（44 条）均可解析到构建树内文件；
10. 后端依赖入口路径全部存在。

构建确定性：无时间戳/随机数，哈希基于内容；连续两次 `npm run build` 的产物 sha256 完全一致；
`emptyOutDir` 会清掉手工放入或旧版本残留文件。

## 维护指引

- **改管理端页面**：编辑 `frontend/public/admin/...`，然后 `npm run build`。
- **改 picker**：编辑 `frontend/src/picker/geo-picker.js`，按上方升级清单同步版本，`npm run build && npm run check`。
- **改调试器**：编辑 `frontend/geo-validator.html`、`frontend/src/validator/main.js`、`validator.css`；
  新增 HTML 内联事件函数时，记得在 `main.js` 的 `Object.assign(window, {...})` 中补齐（check 会兜底）。
- **新增固定路径脚本**：在 `vite.config.mjs` 的 `rollupOptions.input` 加别名，并在 `FIXED_JS_ENTRIES` 登记；
  否则会落到 `assets/<name>-<hash>.js`（HTML 引用会自动改写，但外部固定 URL 不适用）。
- **新增原样静态资源**：放到 `frontend/public/` 对应路径。
- **新增/删除固定入口文件或 HTML 入口**：同步更新 `scripts/verify-build.mjs` 中的 `EXPECTED_FIXED_FILES` /
  `ADMIN_PAGES`（该脚本按精确文件集合校验，任何多余或缺失都会失败，用来兜住旧版本残留）。
- **不要提交 `node_modules/`**（已在根 `.gitignore` 忽略）；`package-lock.json` 必须提交。
- 修改后请同时提交 `frontend/**` 与重新生成的 `platform-bootstrap/src/main/resources/static/**`。

## 本次迁移前后对比（2026-12-25）

| 指标 | 迁移前 | 迁移后 |
|------|--------|--------|
| 静态树文件数 | 25 | 25（其中 2 个为 validator hash 资源） |
| 静态树总大小 | 1,326,862 B（1.27 MiB） | 1,232,040 B（1.17 MiB，-7.1%） |
| picker JS 文件/大小 | 5 份 / 138,130 B | 3 份 / 50,004 B（48.8 KiB，-63.8%，字节一致） |
| validator 交付 | 单 HTML 23,402 B（内联未压缩） | HTML 4,162 B + JS 11,154 B + CSS 4,793 B（压缩分离） |
| admin/common JS | 10,179 B | 6,689 B（-34.3%，压缩） |
| 构建 | 无（手工维护静态文件） | Vite 8 多入口 + HTML 入口，`emptyOutDir` 全量重建 |

## 已知限制 / 后续建议

- 管理端页面与 `geo-picker.html` 壳页仍为历史内联脚本/原样复制，未做模块化与 HTML 压缩；后续如需深度改造，
  建议先补页面级浏览器冒烟测试再逐页迁移。
- `echarts.min.js`（约 1 MB）仍是最大静态资源，原样复制；如需进一步减包可考虑按需构建或 CDN 化。
- 无前端单测框架（未引入 Vitest/Jest）；`npm run check` 是构建级 + VM 运行时烟测。picker 业务逻辑单测
  （级联/上报/邮编回填）与真实浏览器 E2E 可在后续 P1/P2 排期补充。
- `/api/picker` 的 302 与 `/api/validator` 的 forward 仍由 Java 控制器提供；dev 模式仅提供服务端静态路径。
- picker 是 H5 嵌入 SDK，保持经典 IIFE + 全局 `PlatformGeoPicker`，未改为 ESM；`build.target = es2017`，
  压缩后保留原生 `async/await`。
