/* 系统信息（V0128，原系统没有）：全站一份的系统名称与 logo，存在库里，改完全站生效。
   读免登录——登录页、浏览器标签页标题在登录前就要用；改只认系统管理员。
   每个端点都直接写 http.request：tests/api-snapshot-drift-gate 按调用文本认端点。 */
import { http } from "./client";

export interface Branding {
  name: string;
  /** 带版本号的图片地址（/api/v1/branding/logo?v=…）；换了 logo，地址跟着变 */
  logo: string;
}

export const fetchBranding = () => http.request<Branding>("/v1/branding");

/** 改名称；带了图就一起换（SVG 或 PNG，200 KB 以内）。返回改后的那一份。 */
export const saveBranding = (name: string, logo?: File) => {
  const form = new FormData();
  form.append("name", name);
  if (logo) form.append("logo", logo);
  return http.request<Branding>("/v1/admin/branding", { method: "put", data: form });
};
