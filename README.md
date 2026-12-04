# ChemScan — 实验室试剂扫码出入库与分区管理系统（Android）

面向高校及科研实验室的开源安卓试剂管理 App：基于 **Android CameraX + Google ML Kit 离线识别 + ZXing 离线二维码贴纸 + 本地 SQLite CAS 字典** 构建，支持 **CAS 优先锁定自动查名** 与 **金山表格（WPS AirScript）0 元全自动同步**。

- 配套多分区台账模板：[`templates/实验室试剂库存台账模板.xlsx`](templates/实验室试剂库存台账模板.xlsx)
- 金山表格云端算账脚本：[`wps_airscript_sync.js`](wps_airscript_sync.js)
- 开源协议：[MIT License](LICENSE)

---

## 核心特性

1. **CAS 优先识别 + 2 帧防抖锁定**：
   - 镜头对准试剂瓶身即可自动识别（无需按快门），连续 2 帧确认同一合法 CAS 号后再震动弹窗，有效防止扫过时截断误报；
   - 内置 **273 种**实验室高频化学试剂离线 CAS 字典（秒级匹配标准中文名、英文名、分子式与危化品属性），遇到字典外新 CAS 时自动联网查询 PubChem 并缓存回手机本地 SQLite。
2. **一码两用试剂分区管理**：
   - 预置 7 个常用架位分区（支持随时自定义增删），可在 App 内直接生成高清白底 **分区二维码贴纸 PNG** 分享打印贴到柜门/台架；
   - **微信扫一扫**：直达该分区在线工作表查看种类数与余量；
   - **ChemScan 扫一扫**：自动锁定该分区，随后连扫瓶身全部自动归属此区。
3. **0 元云端全自动算账（金山表格 WPS AirScript）**：
   - 扫码确认入库（`+N`）或出库（`-N`）后，自动同步追加 17 列《出入库流水》、增减《试剂库存总表》、同步更新对应试剂架分区 Sheet 并重算各区 **试剂种类数 / 总瓶数**。
   - 同时兼容企业微信智能表格 Webhook、通用平铺 JSON Webhook、本地 CSV 导出及 17 列 Tab 剪贴板粘贴。

---

## 一、云端一键编译 APK（GitHub Actions）

本仓库已配置 `.github/workflows/build-apk.yml`，无需本地安装 Android Studio：
1. Fork 或推送本仓库到你的 GitHub 账号。
2. 打开仓库顶部的 **Actions → `Build ChemScan Android APK`**，等待构建变为绿色对勾后，在页面底部 **Artifacts → `ChemScan-APK`** 下载解压得到 `ChemScan-v1.0.0.apk`，传输至 Android 手机（Android 8.0+）安装即可。

---

## 二、金山表格（WPS）0 元全自动同步配置（4 步）

1. **导入模板**：登录 [金山文档 (kdocs.cn)](https://www.kdocs.cn)，上传导入仓库内的 [`templates/实验室试剂库存台账模板.xlsx`](templates/实验室试剂库存台账模板.xlsx)（包含 11 个工作表）。
2. **部署脚本**：在表格顶部点击 **效率 → 高级开发 → AirScript 脚本编辑器**，新建共享脚本，将 [`wps_airscript_sync.js`](wps_airscript_sync.js) 全部内容粘贴进去保存并发布。
3. **获取凭据**：点击脚本右侧 `•••` → **复制脚本 Webhook**（`.../sync_task`），并在编辑器上方获取 **脚本令牌（AirScript-Token）**。
4. **绑定手机 App**：打开 **ChemScan → 设置**：
   - `金山表格主链接`：填入你的在线表格分享链接；
   - `自动同步 Webhook URL`：粘贴 `sync_task` 地址；
   - `AirScript-Token`：粘贴脚本令牌；
   - 格式选择 **「金山文档 WPS AirScript」** 并保存。

---

## 三、日常分区与出库流程

1. **绑定分区链接并打印贴纸**：在金山表格切换至各分区 Sheet 复制对应链接，填入 App **「分区码 → 绑链接/编辑」**，点击 **「二维码贴纸 → 保存/分享打印」** 贴在对应柜门。
2. **扫柜门锁区 → 连扫瓶身**：打开 App 扫一下柜门二维码锁定分区，切换顶部 **`入库 +`** / **`出库 -`**，逐瓶对准标签 CAS 号即可自动完成核对与在线同步。

---

## 四、跨平台网页端（纯血鸿蒙 5.0+ / iPhone / 微信通用）

仓库 [`web/`](web/) 目录下提供了免安装的高兼容 PWA 网页版，与安卓 APK 共用同一套 **273 种离线 CAS 字典**、同一套 **分区二维码** 和 **同一张金山表格**：
- **高兼容拍照架构**：主扫描调用系统原生相机（自动微距对焦），前端只加载 ~2 MB 英文数字 OCR 引擎专抓 `CAS号 + 规格 + 纯度`，随后 0ms 查本地字典或联网 PubChem 补全标准中文名、英文名与分子式，规避 iOS/鸿蒙内存溢出与视频流黑屏坑。
- **一键部署免费 HTTPS 网址**：在 GitHub 仓库打开 **Settings → Pages → Source 选择 `GitHub Actions`**，推送代码或手动运行 `Deploy ChemScan Web PWA to GitHub Pages` 即可得到 `https://<用户名>.github.io/ChemScan/`（手机浏览器点「添加到主屏幕」即可像原生 App 一样使用）。
- **网页端直连金山表格**：按 [`cloudflare_worker/README.md`](cloudflare_worker/README.md) 3 分钟部署免费 Cloudflare Worker 转发层，即可绕过浏览器 CORS 跨域限制并保护 `AirScript-Token`。

