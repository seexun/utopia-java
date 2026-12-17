// 首页总览域（原系统没有首页）：跨库，不挂在某个库下面。后端按这个人的可见范围汇总，
// 前端只画不算。每个端点都直接写 http.request：tests/api-snapshot-drift-gate 按调用文本认端点。
import { http } from "./client";
import type { Overview } from "./types";

export const overview = () => http.request<Overview>("/v1/overview");
