-- V0107__drop_ruoyi_sample_notices：清掉若依基线自带的 3 条示例公告
-- （2026-12-10 设计走查：顶栏铃铛把它们原样列出——「若依开源框架介绍」等是模板
-- 宣传内容，与产品无关）。通知公告功能本身保留，只按标题清这几行。
--
-- 基线 V0000 末尾插入（notice_id 1/2/3）；已应用的迁移不能改，所以另立一条在
-- 后面删。sys_notice_read 是 V0000 建的已读表、与 sys_notice 无外键，先清已读
-- 记录再清公告。
--
-- 幂等：两条 DELETE 天然幂等。
DELETE FROM sys_notice_read
WHERE notice_id IN (
  SELECT notice_id FROM sys_notice
  WHERE notice_title IN (
    '若依开源框架介绍',
    '维护通知：2018-07-01 若依系统凌晨维护',
    '温馨提醒：2018-07-01 若依新版本发布啦'
  )
);

DELETE FROM sys_notice
WHERE notice_title IN (
  '若依开源框架介绍',
  '维护通知：2018-07-01 若依系统凌晨维护',
  '温馨提醒：2018-07-01 若依新版本发布啦'
);
