# Aria Index — reconciliação de identidade e validação semântica (fases 5 e 6)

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

## Fase 6

Medição: run [51444573095](https://github.com/jssantogit/Aria/actions/runs/51444573095), HEAD `f7d703de`. O workflow terminou verde e o Android CI [51444583953](https://github.com/jssantogit/Aria/actions/runs/51444583953) também. MusicBrainz resolveu 203/203 identidades a partir do cache (`infra=0`, dump 0). A revisão semântica reutilizou o cache e repetiu o resultado da fase 5.

A coleta AMS desta run não serve como taxa de identidade. As primeiras 26 buscas BR fecharam. A partir da amostra 27, consultas passaram a falhar com `AppleMusicWebHttpException`. Houve uma recuperação curta e, da amostra 56 até a 203, a busca ficou incompleta. Resultado: 151/203 amostras com `search_complete=false`, 739 resultados `failed:AppleMusicWebHttpException` e 200 `complete`. A causa publicada foi `ams_search_incomplete` em 138 casos. Uma falha HTTP do AMS não é ausência de catálogo nem ambiguidade de matching.

O matcher da fase 6 aceita ISRC exato mesmo com título ou crédito diferente, e aceita link Apple resolvido. Metadado continua fora da confirmação. A busca passou a olhar releases e, quando o storefront BR não devolvia o ISRC do MusicBrainz, US e, no V-pop, VN.

### Fase 5 → fase 6, confirmação forte

Os números da fase 6 abaixo são os da run 51444573095, inclusive as buscas incompletas. Eles medem o que a run gravou. Não medem o catálogo.

| Fase | Tier | n | Forte | Só metadados | Sem prova | Inconclusivo | Confirmação |
|---|---|---:|---:|---:|---:|---:|---:|
| 5 | A | 67 | 38 | 9 | 20 | 0 | 56,7% |
| 5 | B | 68 | 15 | 25 | 25 | 3 | 22,1% |
| 5 | C | 68 | 16 | 12 | 36 | 4 | 23,5% |
| 5 | ALL | 203 | 69 | 46 | 81 | 7 | 34,0% |
| 6 | A | 67 | 24 | 1 | 3 | 39 | 35,8% |
| 6 | B | 68 | 9 | 4 | 4 | 51 | 13,2% |
| 6 | C | 68 | 5 | 1 | 12 | 50 | 7,4% |
| 6 | ALL | 203 | 38 | 6 | 19 | 140 | 18,7% |

A confirmação forte da fase 6 cai de 69 para 38 porque 13 confirmações sobreviveram só quando o ISRC ou o link BR já tinham aparecido antes da falha seguinte. Das 38 provas fortes, 37 são `AMS_ISRC_MATCH` e 1 é `AMS_EXPLICIT_LINK_MATCH`. Os 140 inconclusivos são 138 buscas AMS incompletas e 2 `ambiguous_candidates` que ainda tinham busca completa.

### Gêneros prioritários na run 51444573095

| Rota | Tier | n | Forte | Só metadados | Sem prova | Inconclusivo |
|---|---|---:|---:|---:|---:|---:|
| Djent | A | 12 | 5 | 0 | 0 | 7 |
| Djent | B | 12 | 4 | 1 | 1 | 6 |
| Djent | C | 12 | 3 | 0 | 1 | 8 |
| Thrash Metal | A | 12 | 3 | 0 | 1 | 8 |
| Thrash Metal | B | 12 | 4 | 0 | 1 | 7 |
| Thrash Metal | C | 12 | 0 | 0 | 3 | 9 |
| V-pop | A | 11 | 11 | 0 | 0 | 0 |
| V-pop | B | 12 | 0 | 2 | 0 | 10 |
| V-pop | C | 12 | 0 | 0 | 1 | 11 |

V-pop A fechou 11/11 nesta run: 10 por ISRC e 1 por link Apple (`EM TIÊN`, Tóc Tiên). V-pop B e C continuam sem prova forte nas amostras cuja busca chegou a terminar.

### Releases irmãos e storefronts US/VN

A evidência MB da fase 6 tem os mesmos 18 links Apple e os mesmos 90 conjuntos de ISRC da fase 5. A busca em releases irmãos não acrescentou link nem ISRC. Confirmações vindas de release irmão: **0**.

Links Apple: 16 resolveram no storefront BR, como na fase 5. Continuam sem resolução direta `1595517354` (V-pop A) e `485207548`.

Storefronts extras: 180 amostras chegaram a consultar US ou VN. Só 29 dessas buscas ficaram completas. Candidatos gravados: 151 linhas `search-us` e 20 `search-vn`. Confirmações cuja prova de ISRC apareceu só fora do BR: **1**, Thrash A `2c6ddef086731912` (`Odds & Frauds`, Voivod). O storefront US devolveu o ISRC `US2420607405`; a busca BR da fase 5 tinha ficado `catalog_br_absent`. Confirmações vindas só do storefront VN: **0**. A busca BR por esse ISRC foi disparada e não gravou linha `isrc-br`.

Nas duas amostras V-pop B que terminaram a busca, US/VN não produziram ISRC nem link. As outras 22 amostras V-pop B/C ficaram com busca incompleta, então esta run não fecha a falta de ISRC desses tiers.

### Reaplicação offline do matcher, só como diagnóstico

A última coleta AMS completa continua sendo a da fase 5 (203/203 buscas `complete`). Reaplicar o matcher da fase 6 sobre essa evidência, sem novas consultas US/VN, muda 15 estados e sobe a confirmação forte para 83/203 (40,9%): A 44/67 (65,7%), B 21/68 (30,9%), C 18/68 (26,5%). Os 7 ambíguos permanecem ambíguos. Isso mostra o efeito do ISRC exato. Não substitui uma run fase 6 com busca AMS completa, e não inclui o ganho US de `Odds & Frauds`.

Nesse diagnóstico, os gêneros prioritários ficam: Djent A 11/12, B 7/12, C 10/12; Thrash A 4/12, B 8/12, C 2/12; V-pop A 11/11, B 0/12, C 0/12. V-pop B segue 12/12 só com metadado, por ISRC ausente. Thrash A continua em 4/12: 4 só metadado e 4 sem prova (`duration_mismatch` em 3, `catalog_br_absent` em `Odds & Frauds` nesta evidência BR).

### Os 7 casos `ambiguous_candidates`

Decisão para os 7: permanecem sem confirmação. Nenhum tem ISRC do MusicBrainz presente numa única faixa AMS, e o desempate por duração e álbum não isola um identificador.

| Amostra | Tier | Gravação | Decisão |
|---|---|---|---|
| `3efbcda8a9898b1b` | disco C | True Love, Sister Sledge | Sem ISRC MB. A duração 282466 ms aproxima `And Now... Again` (282173 ms), mas há dois IDs AMS com o mesmo ISRC `ITQ031300057`, além de versões live e remix. |
| `8ee9ab64cbb72bcc` | rnb B | Truth Without Love, Alicia Keys | O ISRC MB `USRC12004083` não aparece. As faixas AMS repetem `USRC12000366` com a mesma duração 154239 ms. ISRC divergente não confirma. |
| `a695df07522fa15d` | disco C | Love Really Hurts Without You, Billy Ocean | Sem ISRC e sem duração MB. Várias edições com `GBBBM7600007` e `GBAHK9700121`. |
| `ae042225559f828d` | country C | I Was the One, Elvis Presley | Sem ISRC e sem duração. Mistura estúdio, live e remaster, com ISRCs diferentes. |
| `c2d065995b7feb73` | thrash metal C | For Whom the Bell Tolls, Metallica | O release MB é o live de Lisboa em 2009-07-09. A busca devolve o remaster de estúdio e outros lives. Sem ISRC e sem duração, o live de Lisboa não fica isolado. |
| `dd5fbb915a888496` | folk B | Come Along and Ride This Train, Johnny Cash | Sem ISRC e sem duração. Um candidato é o live da TV; o outro é demo. |
| `f542308b7bc38227` | folk B | Farewell to Ireland, The Dubliners | Sem ISRC e sem duração. Duas faixas repetem `IEAOF0700032` e outra traz `IEAOF1600108`. |

Na run 51444573095, só `3efbcda8a9898b1b` e `3a9a5b08b35efea2` ficaram `ambiguous_candidates` com busca completa. `3a9a5b08b35efea2` (Frak The Gods, instrumental, progressive metal B) era só metadado na fase 5; a busca incompleta das outras amostras não reabre os 7 casos acima. A decisão dos 7 usa a coleta completa da fase 5.

### O NO de Djent C `ea6a07279eec1e78`

Gravação: Wise Hands, The Safety Fire, release `Mouth of Swords`. Identidade na fase 5: `AMS_METADATA_ONLY` / `missing_isrc`. Gêneros e tags MB da gravação: `heavy metal`, `progressive rock`, `rock`. Não há rótulo djent independente. A decisão permanece **NO**. A amostra não entra como djent no Index V2. Djent C fica com precisão 50% sobre 2 amostras adjudicadas (1 YES, 1 NO) e 10 UNKNOWN.

### Precisão semântica

Precisão = YES / (YES + NO). UNKNOWN fica fora do denominador. A fase 6 repetiu a fase 5.

| Recorte | n | YES | NO | UNKNOWN | Precisão |
|---|---:|---:|---:|---:|---:|
| A | 67 | 67 | 0 | 0 | 100,0% |
| B | 68 | 66 | 0 | 2 | 100,0% |
| C | 68 | 5 | 1 | 62 | 83,3% |
| ALL | 203 | 138 | 1 | 64 | 99,3% |
| Djent | 36 | 25 | 1 | 10 | 96,2% |
| Thrash Metal | 36 | 25 | 0 | 11 | 100,0% |
| V-pop | 35 | 23 | 0 | 12 | 100,0% |

Por tier prioritário: Djent A 12/12 YES, B 12/12 YES, C 50% (1 YES, 1 NO, 10 UNKNOWN). Thrash A 12/12, B 12/12, C 100% sobre 1 adjudicado e 11 UNKNOWN. V-pop A 11/11, B 12/12, C sem adjudicação (12 UNKNOWN).

No tier B, a precisão de 100% ainda depende sobretudo de rótulo do grupo de lançamento. No tier C, 62/68 são UNKNOWN.

### Política de promoção para o Index V2

Prova exigida, em qualquer tier: ISRC exato da gravação MusicBrainz presente no AMS, ou link Apple do MusicBrainz resolvido para a faixa. Metadado, duração, álbum e rótulo AMS nunca confirmam identidade. Gênero de promoção exige adjudicação semântica independente YES; UNKNOWN não conta como YES; um NO no recorte impede promover aquele gênero/tier.

Nenhum tier e nenhum gênero prioritário é promovido a partir da run 51444573095. A taxa de identidade dessa run está contaminada por falha HTTP do AMS.

Combinações que ficam pendentes mesmo depois de uma coleta AMS completa, com base na última evidência completa e no diagnóstico do matcher:

| Recorte | Situação | Motivo |
|---|---|---|
| V-pop A | pendente de remedição, melhor candidato | 11/11 forte no diagnóstico e na run 51444573095; semântica 11/11 YES. Só promove depois de uma run com busca AMS completa. |
| Djent A | pendente | diagnóstico 11/12 forte e semântica 12/12 YES. Falta 1 prova forte e a remedição. |
| Thrash A | não promover | diagnóstico 4/12 forte. Semântica A é 12/12 YES, mas a identidade não fecha. |
| Demais rotas do tier A | não promover o tier inteiro | o diagnóstico ainda deixa amostras A sem prova forte. |
| V-pop B e V-pop C | não promover | 0 prova forte. B é só metadado por falta de ISRC; C mistura metadado e ausência de prova. V-pop permanece no app e no fluxo. |
| Djent B, Thrash B, tier B em geral | não promover | confirmação forte incompleta; a precisão B depende de rótulo do grupo de lançamento. |
| Djent C, Thrash C, V-pop C, tier C | não promover | Djent C tem o NO `ea6a07279eec1e78`; C tem 62/68 UNKNOWN. |

Critério mínimo para uma promoção futura de um recorte tier/gênero: busca AMS completa, zero falha de infraestrutura na taxa, prova forte em todas as amostras promovidas, precisão semântica 100% com pelo menos uma adjudicação independente por amostra promovida, e nenhum NO. Amostra sem ISRC e sem link Apple fica de fora, mesmo com metadado único.

### O que segue aberto

A run 51444573095 não conclui a identidade da fase 6. A remedição [51476221943](https://github.com/jssantogit/Aria/actions/runs/51476221943) também não fecha a taxa: 147/203 buscas BR ficaram incompletas, todas por HTTP 429, e o job falhou em vez de publicar essa coleta. Os retries curtos depois do primeiro 429 prolongaram o bloqueio. A coleta seguinte espaça as consultas, espera o 429 esfriar e interrompe as buscas BR assim que o ISRC aparece. Até uma run com busca AMS completa, os 7 ambíguos, o NO de Djent C e a falta de ISRC em V-pop B/C permanecem como decidido acima, e nenhum recorte é promovido.
