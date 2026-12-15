-- V0120：导入记录改名 data_imports，装两类导入（RDF、表格）。
--
-- 背景：导入记录落在 rdf_imports，只有 RDF 一种。现在多了表格导入（一张表按映射落成
-- 实体与事实，不碰本体）。两类导入的原料都是「一个文件 + 当时的选择」，生命周期相同
-- （存原文、建记录、排任务、进度、收尾），所以共用一张记录表——名字改到位，索引与
-- 约束的名跟着改（V0118 改表名时它们还叫 ontology_imports_*）。
--
-- kind：rdf = 一个 RDF 文件（本体与实例数据两层）；table = 一张表按映射落成实体与事实。
-- 原有的行都是 RDF 导入。
-- mapping：表格导入当时用的映射（实体类、名称列、工作表、每列落到哪个属性 / 关系）。
-- 「重新导入」用原文件 + 原映射重跑，所以它跟文件指纹一起记下来。RDF 导入为 NULL。

ALTER TABLE rdf_imports RENAME TO data_imports;

ALTER INDEX ontology_imports_pkey RENAME TO data_imports_pkey;
ALTER INDEX ontology_imports_kb_idx RENAME TO data_imports_kb_idx;
ALTER TABLE data_imports
    RENAME CONSTRAINT ontology_imports_kb_id_fkey TO data_imports_kb_id_fkey;
ALTER TABLE data_imports
    RENAME CONSTRAINT ontology_imports_imported_by_fkey TO data_imports_imported_by_fkey;
ALTER TABLE data_imports
    RENAME CONSTRAINT rdf_imports_status_check TO data_imports_status_check;

ALTER TABLE data_imports
    -- 原有的行都是 RDF 导入；加完列把默认值撤掉——以后每一行都写明自己是哪一类
    ADD COLUMN kind TEXT NOT NULL DEFAULT 'rdf',
    ADD COLUMN mapping JSONB;
ALTER TABLE data_imports ALTER COLUMN kind DROP DEFAULT;
ALTER TABLE data_imports
    ADD CONSTRAINT data_imports_kind_check CHECK (kind IN ('rdf', 'table'));

COMMENT ON TABLE data_imports IS
    '一次数据导入一条记录（kind = rdf：本体与实例数据两部分；kind = table：一张表按映射落成'
    '实体与事实；status queued/running/done/failed/cleared；cleared = 图谱重建清掉了它导进来的'
    '数据，记录与原文留着可重新导入）';
COMMENT ON COLUMN data_imports.kind IS 'rdf | table：这条记录是哪一类导入';
COMMENT ON COLUMN data_imports.mapping IS
    '表格导入当时用的映射 {entity_type, name_column, sheet, columns:[{column, target}]}；'
    '重新导入照它重跑。RDF 导入为 NULL';
