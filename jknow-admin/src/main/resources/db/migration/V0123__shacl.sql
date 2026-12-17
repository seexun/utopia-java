-- V0123：SHACL 约束校验。
--
-- 背景：公理检查（自环、不对称、环、函数性、签名、派生矛盾）只会查本体里声明的公理，
-- 数据上别的规矩——每个公司必须有成立年份、代码是三位数字、一个人最多一个雇主——没处写。
-- SHACL 是 W3C 的形状语言：RDF 文件里带 sh:NodeShape / sh:PropertyShape 就是形状文档。
--
-- 形状跟导入记录走：哪次 RDF 导入的文件里有形状，那次记录就是这个库的形状文档；记录删了
-- 形状跟着失效。data_imports.shape_count 记着那次导入带了多少个形状。
--
-- 校验对象是默认图那张快照（与 SPARQL 端点同一份装载）：词表、实体、身份声明、现行断言事实。
-- 推出来的事实在派生图里，不校验。
--
-- 不变量：
--   · 一处违规重跑不重复入库。来源形状 + 焦点节点 + 性质路径 + 值拼成一行取指纹，库内唯一。
--     新检出置 open；这轮没再检出的置 resolved；人接受过的（accepted）再检出也不翻出来。
--   · 违规与它指的实体、与形状来自的那次导入同库（复合外键）；库归属不可过户。

ALTER TABLE public.data_imports
    ADD COLUMN shape_count INTEGER NOT NULL DEFAULT 0;

COMMENT ON COLUMN public.data_imports.shape_count IS
    '那次导入的文件里带了多少个 SHACL 形状（sh:NodeShape + sh:PropertyShape）；0 = 不是形状文档';

-- 违规与形状文档同库的复合外键要这一条
ALTER TABLE public.data_imports
    ADD CONSTRAINT data_imports_kb_id_id_key UNIQUE (kb_id, id);

CREATE TABLE public.shacl_violations (
    id           UUID PRIMARY KEY,
    kb_id        UUID NOT NULL REFERENCES public.knowledge_bases(id) ON DELETE CASCADE,
    -- 照形状上写的 sh:severity；没写按 Violation
    severity     TEXT NOT NULL CHECK (severity IN ('info', 'warning', 'violation')),
    fingerprint  TEXT NOT NULL,
    -- 焦点节点的 IRI（空白节点写成 _:标号）
    focus        TEXT NOT NULL,
    -- sh:resultPath：性质路径的 IRI；节点形状没有路径，为空
    path         TEXT,
    -- sh:sourceShape：形状的 IRI（空白节点写成 _:标号）
    source_shape TEXT NOT NULL,
    -- sh:value：出问题的那个值，字面量按词法、IRI 原样
    value         TEXT,
    -- 那个值是什么：IRI、字面量、空白节点（回图写报告时各写各的）
    value_kind    TEXT CHECK (value_kind IN ('iri', 'literal', 'bnode')),
    message      TEXT NOT NULL,
    -- sh:sourceConstraintComponent：哪一种约束（sh:MinCountConstraintComponent 那些）；列名不叫 constraint，那是保留字
    component    TEXT,
    -- 焦点节点是本库的实体时才有：界面上按名字显示、点得过去。实体删了留着违规本身
    entity_id    UUID,
    -- 形状来自哪次导入的文件；记录删了违规跟着删（形状都没了，违规无从谈起）
    shape_import_id UUID NOT NULL,
    status       TEXT NOT NULL DEFAULT 'open'
                 CHECK (status IN ('open', 'resolved', 'accepted')),
    decided_by   UUID REFERENCES public.sys_user(utopia_uuid) ON DELETE SET NULL,
    decided_at   TIMESTAMPTZ,
    first_detected_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_detected_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    resolved_at  TIMESTAMPTZ,
    UNIQUE (kb_id, fingerprint),
    -- 复合键的 SET NULL 会把所有列置空（kb_id 不能空）：列清单只置 entity_id（PG15+，同 V0070）
    CONSTRAINT shacl_violations_entity_same_kb
        FOREIGN KEY (kb_id, entity_id) REFERENCES public.entities (kb_id, id)
        ON DELETE SET NULL (entity_id),
    CONSTRAINT shacl_violations_shape_import_same_kb
        FOREIGN KEY (kb_id, shape_import_id) REFERENCES public.data_imports (kb_id, id) ON DELETE CASCADE
);

COMMENT ON TABLE public.shacl_violations IS
    'SHACL 约束校验检出的违规：一处违规一行，重跑按指纹对上；open 待处理、resolved 已不再检出、accepted 人认可';

CREATE INDEX shacl_violations_open_idx
    ON public.shacl_violations (kb_id, severity, last_detected_at DESC)
    WHERE status = 'open';

CREATE TRIGGER shacl_violations_keep_their_kb
    BEFORE UPDATE OF kb_id ON public.shacl_violations
    FOR EACH ROW EXECUTE FUNCTION public.kb_ownership_is_not_reassigned();

-- 每个库一行：最近一次校验的情况。库里没有形状就没有行。
CREATE TABLE public.kb_shacl_state (
    kb_id         UUID PRIMARY KEY REFERENCES public.knowledge_bases(id) ON DELETE CASCADE,
    -- 最近一次试着校验的时间，成没成都算
    attempted_at  TIMESTAMPTZ NOT NULL,
    -- 最近一次校验成功的时间与结论
    validated_at  TIMESTAMPTZ,
    conforms      BOOLEAN,
    took_ms       INTEGER,
    -- 那一轮新检出的、判定已修的
    new_detected  INTEGER,
    resolved      INTEGER,
    -- 最近一次失败的原因；跑成功以后清空。校验失败不把导入标失败，记在这里
    error         TEXT
);

COMMENT ON TABLE public.kb_shacl_state IS
    '一个库最近一次 SHACL 校验的情况（时间、是否合规、新检出与已修的条数、失败原因）';
