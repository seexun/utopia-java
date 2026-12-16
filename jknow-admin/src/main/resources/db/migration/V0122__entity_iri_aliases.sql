-- V0122：实体的身份别名——owl:sameAs 并进来的其余 IRI。
--
-- 背景：一个实体只带一个外部身份（entities.iri）。RDF 数据里同一个东西常有好几个 IRI
-- （维基数据的 Q 号、官方页、别家数据集里的名字），文件用 owl:sameAs 把它们连起来。
-- 从前这条三元组按「谓词不在本体里」丢掉，几个 IRI 各建成一个实体。现在导入把连起来的
-- 一组并成一个实体：主 IRI 还是记在 entities.iri，其余的记在这张表里；再导入时主 IRI 与
-- 别名一起查，导出与 SPARQL 快照把别名写回 owl:sameAs。
--
-- 不变量：库内一个 IRI 只指一个实体。
--   · 别名不是任何实体的主 IRI。合并掉的行也留着各自的 IRI（V0118），被并方的主 IRI 靠
--     merged_into 认，不记成别名；所以这一条对所有实体行成立，由表上的触发器守着。
--   · 别名与它指的实体同库（V0070 的复合外键）；实体删了别名跟着删，库归属不可过户。
-- 别名不随合并搬动：合并之后按别名找到的实体，自己沿着 merged_into 走到活着的那个。

CREATE TABLE public.entity_iri_aliases (
    iri        TEXT NOT NULL,
    kb_id      UUID NOT NULL,
    entity_id  UUID NOT NULL,
    -- 这一行是哪次导进来的；记录删了行还在，所以 SET NULL
    import_id  UUID REFERENCES public.data_imports(id) ON DELETE SET NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (kb_id, iri),
    CONSTRAINT entity_iri_aliases_entity_same_kb
        FOREIGN KEY (kb_id, entity_id) REFERENCES public.entities (kb_id, id) ON DELETE CASCADE
);

COMMENT ON TABLE public.entity_iri_aliases IS
    '实体的身份别名：一个 IRI 在库里指哪个实体（主 IRI 在 entities.iri；导入按 owl:sameAs 并组时记下）';

CREATE TRIGGER entity_iri_aliases_keep_their_kb
    BEFORE UPDATE OF kb_id ON public.entity_iri_aliases
    FOR EACH ROW EXECUTE FUNCTION public.kb_ownership_is_not_reassigned();

-- 别名与主 IRI 不重合：一个 IRI 既是这个实体的主 IRI、又是那个实体的别名，导入按 IRI 认
-- 实体时就有了两个答案。按主 IRI 认出的那一个永远优先，这里直接拒掉这种行。
CREATE FUNCTION public.alias_is_nobodys_main_iri() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.entities e
                WHERE e.kb_id = NEW.kb_id AND e.iri = NEW.iri) THEN
        RAISE EXCEPTION 'IRI % is the main IRI of an entity in this knowledge base', NEW.iri;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER entity_iri_aliases_are_not_main_iris
    BEFORE INSERT OR UPDATE OF iri, kb_id ON public.entity_iri_aliases
    FOR EACH ROW EXECUTE FUNCTION public.alias_is_nobodys_main_iri();
