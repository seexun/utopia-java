-- V0118：RDF 导入带实例数据——导入记录通用化，实体留外部身份。
--
-- 背景：导入此前只有本体一种，记录落在 ontology_imports。现在一个 RDF 文件可以同时带
-- 本体与实例数据两层（系统自己的导出就是），入口只有一个、先落本体再落实体，整次导入
-- 是一个后台任务——一次导入一条记录，带状态与进度。表改名 rdf_imports，原有行是同步
-- 落完的本体导入，状态直接是 done。
--
-- 实体的外部身份：RDF 里 IRI 是全局身份、名字不是（0001 P0 的两个张伟）。导入的实体
-- 带着文件里的 IRI 进来，再导入按 IRI 认出同一个实体（更新而不是再建一个），导出时原样
-- 写回——与 entity_types.iri / relation_types.iri 同一做法。合并掉的实体行留着各自的 IRI
-- （行还在，只是 merged_into 指向存活的那个），所以唯一索引不排除合并行。

ALTER TABLE ontology_imports RENAME TO rdf_imports;

COMMENT ON TABLE rdf_imports IS
    '一次 RDF 导入一条记录：本体与实例数据两部分（status queued/running/done/failed/cleared；'
    'cleared = 图谱重建清掉了它导进来的数据，记录与原文留着可重新导入）';

ALTER TABLE rdf_imports
    ADD COLUMN status TEXT NOT NULL DEFAULT 'done'
        CHECK (status IN ('queued', 'running', 'done', 'failed', 'cleared')),
    ADD COLUMN progress_done INT NOT NULL DEFAULT 0,
    ADD COLUMN progress_total INT NOT NULL DEFAULT 0,
    ADD COLUMN error TEXT;

ALTER TABLE entities
    ADD COLUMN iri TEXT,
    -- 这一行是哪次导进来的；记录删了行还在，所以 SET NULL
    ADD COLUMN import_id UUID REFERENCES rdf_imports(id) ON DELETE SET NULL;

-- 已合并的行各自留着 IRI（见上），索引对所有带 IRI 的行生效
CREATE UNIQUE INDEX entities_iri_idx ON entities (kb_id, iri) WHERE iri IS NOT NULL;
CREATE INDEX entities_import_idx ON entities (import_id) WHERE import_id IS NOT NULL;

ALTER TABLE facts
    ADD COLUMN import_id UUID REFERENCES rdf_imports(id) ON DELETE SET NULL;

CREATE INDEX facts_import_idx ON facts (import_id) WHERE import_id IS NOT NULL;
