-- V0128：系统信息（名称与 logo）可在线修改——「系统管理 → 系统信息」。
--
-- 原系统没有这一项：名称写死在前端（构建配置里一个、词典里一个，两处还各写各的），
-- logo 与浏览器标签图标写死在前端资源里，改一次要重新打包。这里把两样收进库里：
--
-- site_branding：单行表。name 是系统名称；logo 是图片字节（SVG 或 PNG）；media_type 记它是
-- 哪一种；updated_at 给前端拼 logo 地址的版本号（?v=），换了 logo，浏览器里缓存的旧图
-- 立刻失效。两样都 NOT NULL、表里恒有一行：迁移把现在用的品牌种进去——名称取后端应用名
-- JKnow，logo 是前端原先内置的那张（中心枢纽 + 卫星节点 + 连线，去掉设计注释只留图形）。
-- 界面只画库里这一份，没有「还没配过」的分支。
--
-- 菜单：系统管理（1）下加一页「系统信息」（C 118）。不授任何角色：系统管理这一组本来只有
-- 超级管理员看得见，修改接口也只认系统管理员。行数 +1（118 → 119）。

CREATE TABLE site_branding (
    singleton   BOOLEAN     PRIMARY KEY DEFAULT TRUE CHECK (singleton),
    name        TEXT        NOT NULL CHECK (name <> ''),
    logo        BYTEA       NOT NULL,
    media_type  TEXT        NOT NULL CHECK (media_type IN ('image/svg+xml', 'image/png')),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_by  UUID
);
COMMENT ON TABLE site_branding IS '系统信息：全站一份的系统名称与 logo（界面只读这一份）';
COMMENT ON COLUMN site_branding.updated_at IS '最近一次修改；前端拿它拼 logo 地址的版本号破缓存';

INSERT INTO site_branding (name, logo, media_type) VALUES (
    'JKnow',
    convert_to($logo$<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 32 32">
  <g stroke="#2563EB" stroke-width="2" stroke-linecap="round">
    <line x1="16" y1="16" x2="7" y2="8"/>
    <line x1="16" y1="16" x2="25" y2="7" opacity="0.5"/>
    <line x1="16" y1="16" x2="25" y2="25"/>
    <line x1="16" y1="16" x2="7" y2="25" opacity="0.5"/>
  </g>
  <circle cx="16" cy="16" r="4.5" fill="#2563EB"/>
  <circle cx="16" cy="16" r="1.6" fill="#FFFFFF"/>
  <circle cx="7" cy="8" r="3" fill="#60A5FA"/>
  <circle cx="25" cy="7" r="2.5" fill="#22C55E"/>
  <circle cx="25" cy="25" r="3" fill="#60A5FA"/>
  <circle cx="7" cy="25" r="2.5" fill="#93C5FD"/>
</svg>
$logo$, 'UTF8'),
    'image/svg+xml');

-- 列序模板 = V0000 的 sys_menu insert 行（20 列）；菜单 id 接系统管理现有子项（100–108）之后。
INSERT INTO sys_menu VALUES ('118', '系统信息', '1', '10', 'branding', 'jknow/knowledge/admin/branding', '', '', 1, 0, 'C', '0', '0', '', 'theme', 'admin', now(), '', null, 'V0128：系统名称与 logo');
