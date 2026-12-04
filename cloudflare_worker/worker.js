/**
 * ChemScan Cloudflare Worker 免费转发层
 * 作用：解决手机/电脑浏览器直接访问金山文档 sync_task 接口的 CORS 跨域拦截，
 *      并将 AirScript-Token 安全保存在 Cloudflare Secrets 环境变量中。
 *
 * 需要在 Cloudflare Worker -> Settings -> Variables and Secrets 中配置：
 *   1. WPS_WEBHOOK_URL       (必填，金山文档 AirScript 的 sync_task 地址)
 *   2. WPS_AIRSCRIPTS_TOKEN  (必填，金山文档脚本令牌 AirScript-Token)
 *   3. ACCESS_PASSCODE       (可选，课题组防刷口令；留空则不校验)
 */

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, X-ChemScan-Passcode",
  "Access-Control-Max-Age": "86400"
};

function jsonResp(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...CORS_HEADERS
    }
  });
}

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }
    if (request.method !== "POST") {
      return jsonResp({ error: "Method Not Allowed" }, 405);
    }

    const expectedPass = (env.ACCESS_PASSCODE || "").trim();
    if (expectedPass) {
      const provided = (request.headers.get("X-ChemScan-Passcode") || "").trim();
      if (provided !== expectedPass) {
        return jsonResp({ error: "访问口令不正确" }, 401);
      }
    }

    const targetUrl = (env.WPS_WEBHOOK_URL || "").trim();
    const token = (env.WPS_AIRSCRIPTS_TOKEN || "").trim();
    if (!targetUrl || !token) {
      return jsonResp(
        { error: "Worker 尚未配置 WPS_WEBHOOK_URL 或 WPS_AIRSCRIPTS_TOKEN" },
        500
      );
    }

    let argv;
    try {
      argv = await request.json();
    } catch (_) {
      return jsonResp({ error: "请求体不是合法 JSON" }, 400);
    }

    const upstream = await fetch(targetUrl, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "AirScript-Token": token
      },
      body: JSON.stringify({ Context: { argv } })
    });

    const text = await upstream.text();
    return new Response(text, {
      status: upstream.status,
      headers: {
        "Content-Type": "application/json; charset=utf-8",
        ...CORS_HEADERS
      }
    });
  }
};
