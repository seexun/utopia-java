-- V0124：本体版本与命名空间。
--
-- 背景：本体（类、关系、属性）改了，就没有地方找回改之前的样子；导出与 SPARQL 里给库里自己
-- 长出来的类、关系、实体铸的 IRI 是 URN（urn:utopia:kb:{库}:…），部署方想用自己的地址
-- （https://…/）没有地方配。
--
-- 本体版本：发布那一刻本体的 Turtle（类、关系、属性，含公理、定义域值域、时间语义、单位、
-- 数据类型），存进内容寻址的文件库（data/files/{sha256}，与文档、导入同一个存储）；这张表
-- 只记元数据。
--   · 序号每库递增：发布时取这个库最大的 seq + 1。
--   · 恢复是导入式的：拿那一版的 Turtle 走本体导入，先出预览再落库，记成一条导入记录；
--     导入只新建和更新，版本之后新增的项不删。
--   · 文件回收（BlobGc）把这张表的 sha256 算作引用。
--
-- 命名空间：knowledge_bases.base_iri（空 = 用 URN）与 prefixes（前缀 → IRI 的 JSON 对象）。
--   · 生效于导出（不给 ?base= 时用它；Turtle 头多写这些前缀）、SPARQL（快照按它铸名；查询里
--     没声明的前缀自动补 PREFIX 行）、本体版本快照。
--   · 不改库里存的 IRI：已有 URN 不动，导入对本系统两种铸法都认得。
--   · 前缀不得占用保留名（rdf、rdfs、owl、xsd、prov、schema、utopia、sh、skos、dcterms），
--     base 必须是 http(s)：应用层校验，越界回 422。

ALTER TABLE public.knowledge_bases
    ADD COLUMN base_iri TEXT NOT NULL DEFAULT '';

ALTER TABLE public.knowledge_bases
    ADD COLUMN prefixes JSONB NOT NULL DEFAULT '{}'::jsonb
        CHECK (jsonb_typeof(prefixes) = 'object');

COMMENT ON COLUMN public.knowledge_bases.base_iri IS
    '命名空间：导出、SPARQL、本体版本快照里给本库自己铸的 IRI 用的地址前缀（http(s)）；空 = 用 URN';

COMMENT ON COLUMN public.knowledge_bases.prefixes IS
    '命名空间：前缀 → IRI 的 JSON 对象。导出的 Turtle 头多写这些前缀；SPARQL 查询里没声明的自动补';

CREATE TABLE public.ontology_versions (
    id          UUID PRIMARY KEY,
    kb_id       UUID NOT NULL REFERENCES public.knowledge_bases(id) ON DELETE CASCADE,
    -- 每库递增
    seq         INTEGER NOT NULL,
    -- 发布时填的一句说明
    note        TEXT NOT NULL DEFAULT '',
    -- 那一版 Turtle 在文件库里的内容指纹
    sha256      TEXT NOT NULL,
    -- 谁发布的。删号后留 NULL，与审计台账同规矩
    created_by  UUID REFERENCES public.sys_user(utopia_uuid) ON DELETE SET NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- 那一刻本体的规模：类、关系、属性各几条
    counts      JSONB NOT NULL DEFAULT '{}'::jsonb,
    CONSTRAINT ontology_versions_kb_seq UNIQUE (kb_id, seq)
);

COMMENT ON TABLE public.ontology_versions IS
    '本体版本：发布那一刻的本体快照（Turtle 在内容寻址的文件库里，这里只记元数据）';

CREATE INDEX ontology_versions_kb_idx
    ON public.ontology_versions (kb_id, seq DESC);

CREATE TRIGGER ontology_versions_keep_their_kb
    BEFORE UPDATE OF kb_id ON public.ontology_versions
    FOR EACH ROW EXECUTE FUNCTION public.kb_ownership_is_not_reassigned();
