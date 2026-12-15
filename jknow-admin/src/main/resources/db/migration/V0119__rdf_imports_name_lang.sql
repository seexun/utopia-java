-- V0119：导入记录记住「名字用哪种语言」。
--
-- 多语言数据里实体的主名字按语言选（zh-hant / zh-cn 都算 zh）：选定的事先预览、落库、
-- 重新导入三处必须是同一个，所以它跟文件指纹一起记在导入记录上。
-- 没选（单语言文件）是 NULL：取文件里第一个标签。

ALTER TABLE rdf_imports
    ADD COLUMN name_lang TEXT;

COMMENT ON COLUMN rdf_imports.name_lang IS
    '实体的主名字用哪种语言（语言主标签）；NULL = 取文件里第一个标签';
