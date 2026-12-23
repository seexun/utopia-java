-- V0125：抽取范围（按说明）。
--
-- 背景：开放抽取（0044）的提示词里没有类型清单、没有关系清单，文档说了什么就按原文记。
-- 一个库里混进多少与主题无关的内容，全看文档本身，库里没有任何设置能进抽取提示词。
--
-- 两列，两种力度：
--   extraction_kinds  类别词清单（JSON 数组，人写）。硬闸：清单非空时，模型回复里类别不在
--                     清单上的东西不进图——代码逐条核对，不靠模型自觉。
--   extraction_scope  范围说明（自由文本，人写）。软约束：逐字进抽取提示词，由模型照着判断
--                     关心什么、不关心什么；整段都不在范围内的段落跳过。
-- 两样都空 = 不限制：提示词与此前逐字相同。
--
-- 只管保存之后起的抽取，不回头改已有的图：重新抽取只加不减，要让旧内容也按新范围来只能
-- 重建图谱。保存不触发任何重抽。
-- 长度、项数、重复在应用层校验（ExtractionScopeRules），越界回 422。

ALTER TABLE public.knowledge_bases
    ADD COLUMN extraction_kinds JSONB NOT NULL DEFAULT '[]'::jsonb
        CHECK (jsonb_typeof(extraction_kinds) = 'array');

ALTER TABLE public.knowledge_bases
    ADD COLUMN extraction_scope TEXT;

COMMENT ON COLUMN public.knowledge_bases.extraction_kinds IS
    '抽取范围的类别词清单。非空 = 硬闸：抽取回复里类别不在清单上的东西不进图；空 = 不限类别';

COMMENT ON COLUMN public.knowledge_bases.extraction_scope IS
    '抽取范围的说明：逐字进抽取提示词，由模型照着判断；空 = 没有';
