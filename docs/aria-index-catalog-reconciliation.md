# Aria Index — reconciliação de identidade e validação semântica (fase 5)

Estudo independente. Sem alteração de `main`, do APK, do matcher de produção ou da PR #250. Snapshot congelado `20261216-002810`. Amostra estratificada idêntica à fase 4 (203 gravações; seed `aria-depth-p4-20261216-v1`). Medição final: run [51393082685](https://github.com/jssantogit/Aria/actions/runs/51393082685), HEAD `a2830fba`.

MusicBrainz define gênero e identidade. AMS fornece equivalentes de loja e imagens. AMS não é taxonomia de referência. Ordem visual permanece artista > álbum > faixa > gradiente.

## Diagnóstico da fase 4 (run 51230666559)

Os 80 inconclusivos da quarta etapa não eram, em sua maioria, falha de título ou crédito:

| Causa | n | Notas |
|---|---:|---|
| `mb_http_503` | 76 | MusicBrainz recusou o lookup; AMS nem chegou a ser consultado. 76/76 `MB_INCONCLUSIVE` com `mb_http=http503`. |
| `ams_link_unresolved` | 4 | Busca AMS completa, sem ISRC/metadado aceito, e relação Apple explícita não resolvida. Casos: V-pop A (2), Djent B (1), Thrash B (1). |

Por tier, os 80 inconclusivos foram A 24 / B 33 / C 23. Por rota prioritária: V-pop 17, Djent 14, Thrash Metal 11.

A confirmação forte da fase 4 ficou em 18/67 (A, 26,9%), 6/68 (B, 8,8%) e 6/68 (C, 8,8%); geral 30/203 (14,8%). Só 2 das 30 gravações confirmadas tinham rótulo AMS exatamente igual à rota. Isso já indicava que o rótulo AMS não mede precisão semântica.

## O que a fase 5 altera

1. Lookup MB a 1 req/s, User-Agent `AriaCatalogDepthStudy/1.0`, retry com backoff e jitter, cache persistente e fallback no dump oficial. HTTP 503 vira `MB_INFRA_FAILURE` e sai das taxas; nunca vira inconclusivo.
2. Consultas AMS BR: título + crédito, título + crédito principal, título isolado e ISRC. Link Apple estrangeiro resolve o ID na loja de origem ou US e busca o ISRC no storefront BR.
3. Matcher de estudo (não entra no APK): dobra diacríticos, inclusive `đ/ơ/ư`; aceita crédito principal quando o MB traz `feat.`; compara núcleo de título sem sufixo de versão; usa duração e álbum no desempate. ISRC ou link Apple explícito continuam sendo a única prova forte.
4. Metadado único sem identificador permanece `AMS_METADATA_ONLY` e não entra na taxa de confirmação.
5. Revisão semântica com gêneros MB, grupos de lançamento, obras e Wikidata P136. A tag de seleção do tier A não conta como verdade independente. UNKNOWN não vira NO.
6. O workflow dispara só em `push`, com `concurrency` e `cancel-in-progress`, para uma única run consultar o MusicBrainz.

## Antes/depois

Linha de base: run 51230666559. Fase 5: run 51393082685. As 203 identidades MB foram resolvidas (`cache` 202, `http200` 1, dump 0, infra 0). As 514 consultas AMS terminaram `complete`.

| Matcher | Tier | n | Forte | Só metadados | Sem prova | Inconclusivo | Confirmação |
|---|---|---:|---:|---:|---:|---:|---:|
| fase 4 | A | 67 | 18 | 6 | 19 | 24 | 26,9% |
| fase 4 | B | 68 | 6 | 7 | 22 | 33 | 8,8% |
| fase 4 | C | 68 | 6 | 5 | 34 | 23 | 8,8% |
| fase 4 | ALL | 203 | 30 | 18 | 75 | 80 | 14,8% |
| fase 5 | A | 67 | 38 | 9 | 20 | 0 | 56,7% |
| fase 5 | B | 68 | 15 | 25 | 25 | 3 | 22,1% |
| fase 5 | C | 68 | 16 | 12 | 36 | 4 | 23,5% |
| fase 5 | ALL | 203 | 69 | 46 | 81 | 7 | 34,0% |

A confirmação forte sobe de 14,8% para 34,0%. Os inconclusivos caem de 80 (39,4%) para 7 (3,4%). A prova forte da fase 5 é 68 `AMS_ISRC_MATCH` e 1 `AMS_EXPLICIT_LINK_MATCH`. Mediana AMS nesta run: 1119 ms, acima da fase 4 porque cada amostra faz mais de uma consulta.

### Cobertura dos gêneros prioritários

| Rota | Tier | n | Forte | Só metadados | Sem prova | Inconclusivo |
|---|---|---:|---:|---:|---:|---:|
| Djent | A | 12 | 10 | 0 | 2 | 0 |
| Djent | B | 12 | 6 | 3 | 3 | 0 |
| Djent | C | 12 | 8 | 1 | 3 | 0 |
| Thrash Metal | A | 12 | 4 | 4 | 4 | 0 |
| Thrash Metal | B | 12 | 6 | 2 | 4 | 0 |
| Thrash Metal | C | 12 | 2 | 2 | 7 | 1 |
| V-pop | A | 11 | 9 | 0 | 2 | 0 |
| V-pop | B | 12 | 0 | 12 | 0 | 0 |
| V-pop | C | 12 | 0 | 5 | 7 | 0 |

V-pop A confirma 9/11. V-pop B não tem nenhuma prova forte: as 12 amostras ficaram só em metadado, quase todas por ISRC ausente. V-pop C também fica em 0 forte.

## Inconclusivos restantes

Os 7 inconclusivos da fase 5 têm causa de matching, não de rede:

| Causa | n | Rotas |
|---|---:|---|
| `ambiguous_candidates` | 7 | disco C (2), folk B (2), rnb B (1), country C (1), thrash metal C (1) |

Em todos os 7 a busca AMS estava completa e havia vários candidatos. O desempate por duração e álbum não isolou uma faixa.

Os 4 links Apple da fase 4 deixaram de ser inconclusivos de rede. Nesta amostra, 18 gravações tinham link Apple; 16 resolveram no storefront BR. Dois IDs continuaram sem resolução direta: V-pop A `unresolved:vn:1595517354` (ficou `AMS_NO_PROOF` / `duration_mismatch`) e Djent B `unresolved:us:485207548` (mesmo assim confirmado por ISRC).

### Sem prova, por causa

| Causa | n |
|---|---:|
| `duration_mismatch` | 31 |
| `ambiguous_candidates` | 11 |
| `catalog_br_absent` | 10 |
| `isrc_mismatch` | 9 |
| `credit_mismatch` | 8 |
| `title_mismatch` | 7 |
| `diacritics_or_script` | 4 |
| `credit_feat_mismatch` | 1 |

`AMS_NO_PROOF` com causa `ambiguous_candidates` (11) é distinto dos 7 inconclusivos: a busca fechou, mas nenhum candidato único passou no critério de metadado. Os 46 `AMS_METADATA_ONLY` são 43 `missing_isrc` e 3 `isrc_mismatch`; metadado sozinho não confirma identidade.

## Precisão semântica

Precisão = YES / (YES + NO). UNKNOWN fica fora do denominador. A tag de seleção do tier A foi observada em 67/67 amostras A e não gerou YES sozinha: todo YES do tier A tem gênero oficial da gravação MB.

| Recorte | n | YES | NO | UNKNOWN | Precisão |
|---|---:|---:|---:|---:|---:|
| A | 67 | 67 | 0 | 0 | 100,0% |
| B | 68 | 66 | 0 | 2 | 100,0% |
| C | 68 | 5 | 1 | 62 | 83,3% |
| ALL | 203 | 138 | 1 | 64 | 99,3% |
| Djent | 36 | 25 | 1 | 10 | 96,2% |
| Thrash Metal | 36 | 25 | 0 | 11 | 100,0% |
| V-pop | 35 | 23 | 0 | 12 | 100,0% |

Por tier prioritário: Djent A/B 100% (12/12 e 12/12), Djent C 50% (1 YES, 1 NO, 10 UNKNOWN). Thrash A/B 100%, Thrash C 100% sobre 1 adjudicado e 11 UNKNOWN. V-pop A/B 100%, V-pop C sem adjudicação (12 UNKNOWN).

O único NO é Djent C `ea6a07279eec1e78`: gêneros MB da gravação `heavy metal`, `progressive rock` e `rock`, sem rótulo djent.

Limite desta estimativa: no tier B, 50 dos 66 YES vêm só de rótulo do grupo de lançamento. O adjudicador aceita gênero oficial e tag comunitária desse grupo. Isso é independente da tag de seleção da gravação, mas a tag do grupo ainda é folksonomia. No tier C, 62/68 ficaram UNKNOWN: a precisão de 83,3% descreve só 6 amostras adjudicadas e não autoriza promover o tier.

## Runs

| Run | Resultado | Papel |
|---|---|---|
| 51230666559 | fase 4 | linha de base |
| 51312461457, 51312479706 | canceladas | obsoletas, commit `4740bf20` |
| 51315621120 | falha | dump lia `track.gid` como medium |
| 51315642692 | cancelada | duplicata de pull request |
| 51340270357 | cancelada | substituída antes do dump |
| 51341095593 | cancelada | identidade ok; revisão semântica estourou 240 min |
| 51393082685 | sucesso | medição final desta fase |
| 51393096183 | sucesso | Android CI do HEAD `a2830fba` |

## Recomendação para o Index V2

Nenhum tier está pronto para promoção ao Aria Index V2 de produção.

- Tier A é o único com precisão semântica adjudicada completa (67/67 YES, todas com gênero oficial da gravação) e confirmação forte de 56,7%. Ainda há 20/67 sem prova e 9/67 só com metadado. Thrash A confirma só 4/12.
- Tier B sobe para 22,1% de confirmação, mas V-pop B fica em 0 forte e 12/12 só metadado. A precisão semântica de 100% depende sobretudo de rótulo do grupo de lançamento.
- Tier C tem 23,5% de confirmação, 4 inconclusivos e 62/68 UNKNOWN na revisão semântica. V-pop C e a maior parte de Djent/Thrash C não têm evidência independente suficiente.

Antes de qualquer promoção: manter ISRC ou link Apple como única prova forte; não promover metadado a confirmação; revisar os 7 ambíguos e o NO de Djent C; e não usar o rótulo AMS como verdade de gênero. O matcher desta fase permanece só no estudo.
