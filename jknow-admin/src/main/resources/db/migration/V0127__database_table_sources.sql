-- V0127：数据库表来源——把挂载的数据源里的表按映射持续同步进图谱。
--
-- 来源本身落在 sources（kind = 'database'，数据源与各表的映射放 config）。来源域的调度、
-- 同步记录、失败告警、立即同步对任何类型都通用，这里不给 sources 加列。本迁移只补这个
-- 类型特有的三样：
--
-- 1. data_imports：kind 放开 'database'，加 source_id。每个数据库来源一条常驻的锚点记录。
--    实体与事实上的 import_id 有外键，必须指向一条真实记录；这个来源写下的每一行都盖这条
--    锚点的 id——「这条事实是不是这个来源写的」由此一查便知，更新与失效只动自己的东西，
--    别的来源（文档抽取、文件导入）写的同一事实不碰。它不是一次导入任务：不进导入记录
--    列表，图谱重建时也不记 cleared（数据由随后的重新同步原样建回来）。
--
-- 2. source_table_rows：来源里每一行数据一条——主键值、行内容摘要、对应的实体。实体身份按
--    「来源 + 表 + 主键值」走，不按名字：持续同步下，一行改了名字不能变成删一个、建一个
--    （文件导入是一次性的，按「类 + 名字」认定；两者不共用一套身份）。摘要只算被映射的列，
--    没映射的列变了不算变化。下面三列是同步的三支笔：
--      last_seen_run   本次同步见没见到这一行——整张表读完之后，不是本次的就是「已消失」；
--      missing_since   已从表里消失、但实体留着（别的来源还有它的事实，或被合并过）；
--      needs_link      行是新建或变了，关系还没重新连（关系在所有表的实体都落完之后连）。
--    entity_id 随实体级联删除：实体删了，这一行记录没有存在的意义。
--
-- 3. source_sync_runs：这类来源同步的是实体不是文档，计数记在自己的列里，逐表的明细放 detail。

ALTER TABLE data_imports DROP CONSTRAINT data_imports_kind_check;
ALTER TABLE data_imports
    ADD CONSTRAINT data_imports_kind_check CHECK (kind IN ('rdf', 'table', 'database'));
ALTER TABLE data_imports
    ADD COLUMN source_id UUID REFERENCES sources(id) ON DELETE CASCADE;
CREATE UNIQUE INDEX data_imports_source_idx ON data_imports (source_id)
    WHERE source_id IS NOT NULL;
COMMENT ON COLUMN data_imports.kind IS 'rdf | table | database：这条记录是哪一类（database = 一个数据库来源的常驻锚点）';

CREATE TABLE source_table_rows (
    source_id       UUID NOT NULL REFERENCES sources(id) ON DELETE CASCADE,
    -- schema.table，与数据源读出来的表名同一写法
    table_key       TEXT NOT NULL,
    -- 主键值的 JSON 写法：整数 5、文本 "abc"、组合主键 ["abc",5]——读回来还带着类型
    row_key         TEXT NOT NULL,
    row_hash        TEXT NOT NULL,
    entity_id       UUID NOT NULL REFERENCES entities(id) ON DELETE CASCADE,
    first_seen_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_changed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_seen_run   UUID,
    missing_since   TIMESTAMPTZ,
    needs_link      BOOLEAN NOT NULL DEFAULT false,
    PRIMARY KEY (source_id, table_key, row_key)
);
CREATE INDEX source_table_rows_entity_idx ON source_table_rows (entity_id);
CREATE INDEX source_table_rows_link_idx ON source_table_rows (source_id, table_key)
    WHERE needs_link;
COMMENT ON TABLE source_table_rows IS
    '数据库来源里每一行数据一条：主键值 → 实体、行内容摘要、本次见没见到 / 是否已消失 / 关系待连（V0127）';

ALTER TABLE source_sync_runs
    ADD COLUMN created_entities INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN updated_entities INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN removed_entities INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN detail            JSONB;
COMMENT ON COLUMN source_sync_runs.detail IS '数据库来源逐表的新增 / 更新 / 失效 / 连不上的关系数；其他类型为 NULL';
