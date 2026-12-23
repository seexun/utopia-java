-- V0126：本体语言的缺省从英文改成中文。
--
-- 新建知识库的本体语言取部署设置里的「默认本体语言」（deployment_settings.default_ontology_lang，
-- 建库语句里是 COALESCE(它, 'zh')）；knowledge_bases.ontology_lang 自己的缺省只在裸插入
-- （建库语句总会写这一列）时用到。两处的缺省原来都是 'en'：面向中文语料的部署，每新建一个库
-- 都要先去知识库设置里把语言改一次。按产品决定（2026-12-23）缺省改成中文。
--
-- 已经落库的那一行也跟着改。它要么是安装时按旧缺省种下的（V0001 的 INSERT … DEFAULT VALUES
-- ——只改列缺省的话，全新部署装出来仍然是英文），要么是部署管理员后来选的，两种在数据上
-- 分不出来。这里按「出厂缺省变了，还停在旧缺省上的部署跟着走」处理：停在 'en' 的一律改成
-- 'zh'，与全新部署装出来的结果一致。确实要英文的部署，在「基础配置 → 部署设置」里点一下
-- 就改回去。
--
-- 已经建好的库不动：它们的语言是建库那一刻从这一行抄走的，之后是各库库主表过的态
-- （V0050 改库级缺省时的同一条规矩）。

ALTER TABLE public.deployment_settings ALTER COLUMN default_ontology_lang SET DEFAULT 'zh';
ALTER TABLE public.knowledge_bases   ALTER COLUMN ontology_lang          SET DEFAULT 'zh';

UPDATE public.deployment_settings SET default_ontology_lang = 'zh'
 WHERE default_ontology_lang = 'en';
