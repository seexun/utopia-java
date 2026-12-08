/** 推送来源的接口地址。
 *
 * 两种推送来源各有各的端点：`api` 收文档走 `/ingest`，`statements` 收陈述走
 * `/statements`（0054）。服务端对走错门的一律回 404——令牌弹窗从前对两种都写
 * `/ingest`，照着弹窗推陈述的人拿到的就是一个没有解释的 Not found（#924）。
 *
 * 第四个参数是接口的部署前缀（`VITE_APP_BASE_API`，开发环境 `/dev-api`、生产
 * `/prod-api`）。旧仓前后端同源，`{origin}/api/v1/...` 就是对的；这里前后端分开、
 * 接口挂在网关的一层前缀后面——地址是给人复制去对接的，少了这一段推过去就是 404。 */
export function pushEndpoint(
  origin: string,
  sourceId: string,
  kind: string,
  apiBase: string = "",
): string {
  const door = kind === "statements" ? "statements" : "ingest";
  return `${origin}${apiBase.replace(/\/+$/, "")}/api/v1/sources/${sourceId}/${door}`;
}
