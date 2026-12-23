# Aria Index — reconciliação de identidade e validação semântica (fase 5)

Estudo independente. Sem alteração de `main`, do APK, do matcher de produção ou da PR #250. Snapshot congelado `20261216-002810`. Amostra estratificada idêntica à fase 4 (203 gravações; seed `aria-depth-p4-20261216-v1`).

MusicBrainz define gênero e identidade. AMS fornece equivalentes de loja e imagens. AMS não é taxonomia de referência. Ordem visual permanece artista > álbum > faixa > gradiente.

## Diagnóstico da fase 4 (run 51230666559)

Os 80 inconclusivos da quarta etapa não eram, em sua maioria, falha de título ou crédito:

| Causa | n | Notas |
|---|---:|---|
| `mb_http_503` | 76 | MusicBrainz recusou o lookup; AMS nem chegou a ser consultado. 76/76 `MB_INCONCLUSIVE` com `mb_http=http503`. |
| `ams_link_unresolved` | 4 | Busca AMS completa, sem ISRC/metadado aceito, e relação Apple explícita não resolvida. Casos: V-pop A (2), Djent B (1), Thrash B (1). |

Por tier, os 80 inconclusivos foram A 24 / B 33 / C 23. Por rota prioritária: V-pop 17, Djent 14, Thrash Metal 11.

A confirmação forte da fase 4 ficou em 18/67 (A, 26,9%), 6/68 (B, 8,8%) e 6/68 (C, 8,8%); geral 30/203 (14,8%). Só 2 das 30 gravações confirmadas tinham rótulo AMS exatamente igual à rota. Isso já indicava que o rótulo AMS não mede precisão semântica.

Entre as 75 `AMS_NO_PROOF` com MB disponível, há padrões de matching que a fase 4 não tentou: créditos com `feat.`, sufixos de versão/remix/instrumental, diacríticos vietnamitas, títulos clássicos longos e créditos de intérprete/orquestra. Faixas conhecidas no catálogo internacional (Metallica, Rihanna, Prince, James Brown) também caíram em `AMS_NO_PROOF`, o que aponta para busca/normalização e para a recusa de fallback quando o MB já traz ISRC, não para ausência automática no AMS BR.

## O que a fase 5 altera

1. Retry com backoff em 429/5xx/transporte no lookup MB, mantendo o intervalo mínimo entre amostras.
2. Consultas AMS adicionais: título + crédito principal, título isolado e ISRC, só quando a prova forte ainda não fechou.
3. Matcher de estudo (não entra no APK): dobra diacríticos, inclusive `đ/ơ/ư`; aceita crédito principal quando o MB traz `feat.`; compara núcleo de título sem sufixo de versão; usa duração e álbum no desempate; ISRC ou link Apple explícito continuam sendo a única prova forte.
4. Metadado único sem identificador permanece `AMS_METADATA_ONLY` e não entra na taxa de confirmação.
5. Revisão semântica cega com gêneros/tags/relacionamentos MB, grupos de lançamento, obras e Wikidata. Tag de seleção do tier A não conta como verdade independente. UNKNOWN não vira NO.

## Antes/depois

Os números desta seção serão preenchidos com o artefato da CI desta branch. A linha de base publicada continua sendo a run 51230666559.

| Matcher | Tier | n | Forte | Só metadados | Sem prova | Inconclusivo | Confirmação |
|---|---|---:|---:|---:|---:|---:|---:|
| fase 4 | A | 67 | 18 | 6 | 19 | 24 | 26,9% |
| fase 4 | B | 68 | 6 | 7 | 22 | 33 | 8,8% |
| fase 4 | C | 68 | 6 | 5 | 34 | 23 | 8,8% |
| fase 4 | ALL | 203 | 30 | 18 | 75 | 80 | 14,8% |

## Precisão semântica

A precisão é YES/(YES+NO) sobre evidência independente. Amostras UNKNOWN ficam de fora do denominador e são reportadas à parte. Sem adjudicação humana de escuta.

## Recomendação para o Index V2

Nenhum tier deve ser promovido ao Aria Index V2 de produção só com a fase 4. A recomendação final depende das taxas desta fase 5, da precisão semântica por tier e da cobertura dos gêneros prioritários (Djent, Thrash Metal, V-pop).
