/**
 * 首字母头像的取字：拉丁取词首两枚、CJK 取前两字。
 * 账户「个人资料」页与顶栏头像共用同一口径——头像由名字生成，产品不设上传。
 */
export function initialsOf(name: string): string {
  const n = name.trim();
  if (!n) return "?";
  if (/[\u4e00-\u9fff]/.test(n)) return n.slice(0, 2);
  return n
    .split(/\s+/)
    .slice(0, 2)
    .map((p) => p[0]?.toUpperCase() ?? "")
    .join("");
}
