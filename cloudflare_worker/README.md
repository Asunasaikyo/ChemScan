# Cloudflare Workers 免费转发配置（3 分钟搞定）

浏览器（纯血鸿蒙 / iPhone Safari / 微信）直接调用金山文档 `sync_task` 会被 CORS 跨域策略拦截，而且不能把 `AirScript-Token` 暴露在公开网页源码里。使用 **Cloudflare Workers 免费版**（每天 10 万次请求，足够课题组永久免费使用）做一层极薄转发即可彻底解决。

---

## 部署步骤

1. 打开 [dash.cloudflare.com](https://dash.cloudflare.com) 注册/登录免费账号。
2. 左侧菜单点击 **Workers & Pages → Create → Create Worker**，名称可填 `chemscan-proxy`，点击 **Deploy**。
3. 点 **Edit code**，删掉默认代码，把本目录的 [`worker.js`](worker.js) 全选复制粘贴进去，点右上角 **Deploy**。
4. 回到该 Worker 的 **Settings → Variables and Secrets**，点击 **Add** 添加以下变量（建议选 **Secret** 加密保存）：
   - **`WPS_WEBHOOK_URL`**：粘贴金山表格 AirScript 的 `sync_task` 地址
   - **`WPS_AIRSCRIPTS_TOKEN`**：粘贴金山表格脚本令牌（`AirScript-Token`）
   - **`ACCESS_PASSCODE`**（可选，建议填一个课题组内部口令，防止外人猜到 Worker 地址后乱写表格）
5. 复制该 Worker 的访问网址（形如 `https://chemscan-proxy.<你的子域>.workers.dev`），填入 ChemScan 网页端 **「设置 → Cloudflare Worker 转发地址」**（如果有填 `ACCESS_PASSCODE` 也一并填入“课题组访问口令”），保存即可生效！

> 提示：如果组内需要把网页分享给同学使用，在设置页点 **「复制课题组一键配置链接」** 发到微信群，大家点开链接就会自动填好 Worker 地址和表格地址（口令不随链接泄露，私下口头告知即可）。
