# Aria Index — reconciliação de identidade e validação semântica (fases 5 e 6)

Estudo independente. Sem alteração de `main` ou da PR #250. A promoção de V-pop A em 2026-12-24 usa só o registro de allowlist; o matcher de estudo continua fora do APK. Snapshot congelado `20261216-002810`. Amostra estratificada idêntica à fase 4 (203 gravações; seed `aria-depth-p4-20261216-v1`). Medição final: run [51393082685](https://github.com/jssantogit/Aria/actions/runs/51393082685), HEAD `a2830fba`.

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

A recomendação vigente está na seção da fase 6, depois da coleta AMS completa. O parágrafo abaixo registra o estado ao fim da fase 5.

Nenhum tier estava pronto para promoção ao Aria Index V2 de produção ao fim da fase 5.

- Tier A é o único com precisão semântica adjudicada completa (67/67 YES, todas com gênero oficial da gravação) e confirmação forte de 56,7%. Ainda há 20/67 sem prova e 9/67 só com metadado. Thrash A confirma só 4/12.
- Tier B sobe para 22,1% de confirmação, mas V-pop B fica em 0 forte e 12/12 só metadado. A precisão semântica de 100% depende sobretudo de rótulo do grupo de lançamento.
- Tier C tem 23,5% de confirmação, 4 inconclusivos e 62/68 UNKNOWN na revisão semântica. V-pop C e a maior parte de Djent/Thrash C não têm evidência independente suficiente.

Antes de qualquer promoção: manter ISRC ou link Apple como única prova forte; não promover metadado a confirmação; revisar os 7 ambíguos e o NO de Djent C; e não usar o rótulo AMS como verdade de gênero. O matcher desta fase permanece só no estudo.

## Fase 6

Medição válida: run [51521921283](https://github.com/jssantogit/Aria/actions/runs/51521921283), HEAD `52168dae`. As 203 buscas AMS fecharam `complete` (628/628 consultas). MusicBrainz resolveu 203/203 pelo cache (`infra=0`, dump 0). Android CI [51521926162](https://github.com/jssantogit/Aria/actions/runs/51521926162) passou. A revisão semântica repetiu a fase 5.

Duas coletas anteriores não entram na taxa. A run [51444573095](https://github.com/jssantogit/Aria/actions/runs/51444573095) terminou verde com 151/203 buscas incompletas e 138 `ams_search_incomplete`. A run [51476221943](https://github.com/jssantogit/Aria/actions/runs/51476221943) falhou com 147/203 buscas em HTTP 429. Falha HTTP do AMS não é ausência de catálogo.

O matcher da fase 6 aceita ISRC exato mesmo com título ou crédito diferente, e aceita link Apple resolvido. Metadado continua fora da confirmação. Quando o storefront BR não devolve o ISRC do MusicBrainz, a coleta consulta US e, no V-pop, VN.

### Fase 5 → fase 6, confirmação forte

| Fase | Tier | n | Forte | Só metadados | Sem prova | Inconclusivo | Confirmação |
|---|---|---:|---:|---:|---:|---:|---:|
| 5 | A | 67 | 38 | 9 | 20 | 0 | 56,7% |
| 5 | B | 68 | 15 | 25 | 25 | 3 | 22,1% |
| 5 | C | 68 | 16 | 12 | 36 | 4 | 23,5% |
| 5 | ALL | 203 | 69 | 46 | 81 | 7 | 34,0% |
| 6 | A | 67 | 45 | 10 | 12 | 0 | 67,2% |
| 6 | B | 68 | 21 | 24 | 19 | 4 | 30,9% |
| 6 | C | 68 | 18 | 11 | 34 | 5 | 26,5% |
| 6 | ALL | 203 | 84 | 45 | 65 | 9 | 41,4% |

A confirmação forte sobe de 69 para 84. Das 84 provas fortes, 83 são `AMS_ISRC_MATCH` e 1 é `AMS_EXPLICIT_LINK_MATCH`. Os 9 inconclusivos são todos `ambiguous_candidates`, com busca completa. Mediana AMS: 5453 ms.

No tier A restam 22 amostras sem prova forte: 10 só com metadado e 12 sem prova. Thrash A confirma 5/12.

### Gêneros prioritários

| Rota | Tier | n | Forte | Só metadados | Sem prova | Inconclusivo |
|---|---|---:|---:|---:|---:|---:|
| Djent | A | 12 | 11 | 0 | 1 | 0 |
| Djent | B | 12 | 7 | 3 | 2 | 0 |
| Djent | C | 12 | 10 | 1 | 1 | 0 |
| Thrash Metal | A | 12 | 5 | 4 | 3 | 0 |
| Thrash Metal | B | 12 | 8 | 2 | 2 | 0 |
| Thrash Metal | C | 12 | 2 | 1 | 7 | 2 |
| V-pop | A | 11 | 11 | 0 | 0 | 0 |
| V-pop | B | 12 | 0 | 12 | 0 | 0 |
| V-pop | C | 12 | 0 | 5 | 7 | 0 |

V-pop A fecha 11/11: 10 por ISRC e 1 por link Apple (`EM TIÊN`, Tóc Tiên). A amostra `a9c48c17f9ad3e2d` confirma por ISRC com duração divergente acima de 3 s; o ISRC continua sendo a prova. Djent A fica em 11/12: `CRITIKAL BILBO` (`5ce9dca32d4d7f33`) tem ISRC MB `QZNWU2650471`, e a única faixa AMS devolvida traz outro ISRC e outro crédito. Thrash A sobe de 4/12 para 5/12 com `Odds & Frauds`. As outras 7 de Thrash A são 4 só metadado, por ISRC ausente, e 3 `duration_mismatch`.

### Releases irmãos e storefronts US/VN

A evidência MB da fase 6 tem os mesmos 18 links Apple e os mesmos 90 conjuntos de ISRC da fase 5. Confirmações vindas de release irmão: **0**.

Links Apple: 16 resolveram no storefront BR. Continuam sem resolução direta `1595517354` e `485207548`.

Confirmações cuja prova apareceu só fora do BR: **1**, Thrash A `2c6ddef086731912` (`Odds & Frauds`, Voivod), ISRC `US2420607405` no storefront US. A fase 5 tinha classificado essa amostra como `catalog_br_absent`. Confirmações vindas só do storefront VN: **0**.

V-pop B e C: as 24 amostras consultaram VN e US, e nenhuma ganhou ISRC ou link Apple. V-pop B permanece 12/12 só com metadado, por ISRC ausente. V-pop C permanece 0 forte.

### Casos ambíguos

Os 7 ambíguos da fase 5 continuam sem confirmação. A coleta completa acrescentou mais 2, ambos antes classificados só com metadado. Nenhum dos 9 tem ISRC do MusicBrainz numa única faixa AMS.

| Amostra | Tier | Gravação | Decisão |
|---|---|---|---|
| `3efbcda8a9898b1b` | disco C | True Love, Sister Sledge | Sem ISRC MB. A duração aproxima `And Now... Again`, mas há dois IDs AMS com o mesmo ISRC, além de live e remix. |
| `8ee9ab64cbb72bcc` | rnb B | Truth Without Love, Alicia Keys | O ISRC MB `USRC12004083` não aparece. As faixas AMS repetem `USRC12000366`. ISRC divergente não confirma. |
| `a695df07522fa15d` | disco C | Love Really Hurts Without You, Billy Ocean | Sem ISRC e sem duração MB. Várias edições com ISRCs diferentes. |
| `ae042225559f828d` | country C | I Was the One, Elvis Presley | Sem ISRC e sem duração. Mistura estúdio, live e remaster. |
| `c2d065995b7feb73` | thrash metal C | For Whom the Bell Tolls, Metallica | Release MB: live de Lisboa, 2009-07-09. Sem ISRC e sem duração, esse live não fica isolado. |
| `dd5fbb915a888496` | folk B | Come Along and Ride This Train, Johnny Cash | Sem ISRC e sem duração. Live da TV e demo. |
| `f542308b7bc38227` | folk B | Farewell to Ireland, The Dubliners | Sem ISRC e sem duração. Duas faixas repetem um ISRC e outra traz outro. |
| `3a9a5b08b35efea2` | progressive metal B | Frak The Gods (Instrumental), Periphery | Sem ISRC MB. BR e US devolvem a mesma duração 211071 ms, com ISRCs diferentes (`USYFZ0904808` e `USYFZ1335502`). O sufixo instrumental não separa as faixas. |
| `8e8e37e18b58b67d` | thrash metal C | For Whom The Bell Tolls, Metallica | Release MB: live de East Rutherford, 2023-08-06, duração 284000 ms. A busca devolve o remaster de estúdio e outros lives. Nenhum título isola East Rutherford. |

### O NO de Djent C `ea6a07279eec1e78`

Gravação: Wise Hands, The Safety Fire, release `Mouth of Swords`. Gêneros e tags MB da gravação: `heavy metal`, `progressive rock`, `rock`. Não há rótulo djent independente. A decisão permanece **NO**. A amostra não entra como djent no Index V2. Djent C fica com precisão 50% sobre 2 amostras adjudicadas (1 YES, 1 NO) e 10 UNKNOWN.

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

Prova exigida: ISRC exato da gravação MusicBrainz presente no AMS, ou link Apple do MusicBrainz resolvido para a faixa. Metadado, duração, álbum e rótulo AMS nunca confirmam identidade. Gênero de promoção exige adjudicação semântica independente YES. UNKNOWN não conta como YES. Um NO no recorte impede promover aquele gênero/tier.

Critério mínimo de um recorte tier/gênero: busca AMS completa, zero falha de infraestrutura, prova forte em todas as amostras do recorte, precisão semântica 100% com adjudicação independente em cada amostra, e nenhum NO.

| Recorte | Situação | Motivo |
|---|---|---|
| V-pop A | promovido em 2026-12-24 | 11/11 com prova forte e 11/11 YES semântico. O registro `docs/aria-index-v2-promotion.json` é a allowlist. |
| Djent A | pendente | 11/12 forte e 12/12 YES. Falta a prova de `CRITIKAL BILBO`. |
| Thrash A | pendente | 5/12 forte. Semântica A é 12/12 YES, e a identidade não fecha. |
| Tier A inteiro | pendente | 45/67 forte. 22 amostras A não têm ISRC nem link resolvido. |
| V-pop B e V-pop C | pendente | 0 prova forte depois de BR, VN e US. B é só metadado. |
| Djent B, Thrash B, tier B | pendente | confirmação forte incompleta; a precisão B depende de rótulo do grupo de lançamento. |
| Djent C, Thrash C, V-pop C, tier C | pendente | Djent C tem o NO `ea6a07279eec1e78`; C tem 62/68 UNKNOWN. |

### O que segue aberto

## Promoção de V-pop A — 2026-12-24

Joao autorizou a promoção em 2026-12-24. O registro reversível está em `docs/aria-index-v2-promotion.json`. A política lê esse registro. `enabled: false` desfaz a promoção sem reescrever a evidência da fase 6.

Entram só as 11 gravações V-pop A da run [51521921283](https://github.com/jssantogit/Aria/actions/runs/51521921283), todas com prova forte e YES semântico. Metadado sozinho não promove. MusicBrainz continua sendo a fonte de gênero e identidade. Apple Music fornece equivalente e imagem. A ordem visual permanece artista > álbum > faixa > gradiente.

| sample_id | MBID | Gravação | Prova | AMS |
|---|---|---|---|---|
| `232f27c2a7e004a4` | `2c284935-29c2-4d65-a5d7-78c6d3d1c03e` | Em Là Nhà — TIEP. | ISRC `QT6E92690475` | `6784125856` |
| `24e624847682f60c` | `45ea7610-d1fd-47c7-acab-24dcb893e1f8` | Ngọt Ngào Bên Em — TIEP. | ISRC `QT6E92690473` | `6784125854` |
| `2c715acf974e05e6` | `850c85ad-ae1a-46bc-b900-55ca28e052bf` | Cà phê — MIN | ISRC `FR2X42288930` | `1784208119` |
| `3a7808b901b285b1` | `68f8cf10-96b0-4f03-a76f-e26d7f256ade` | Đoạn tuyệt nàng đi (remix version) — Phát Huy T4 | ISRC `FRX872152123` | `1882492911` |
| `3b314126184e9dbb` | `de83ee25-9faf-41c8-898a-f8fc110b666a` | EM TIÊN — Tóc Tiên | link Apple | `6812978489` |
| `54a178a4bb99a242` | `71b150c4-f41a-4557-ba3b-ef46ab421be1` | Phiên Bản Limited — TIEP. | ISRC `QT6E92690471` | `6784125852` |
| `6bb34efcd790b8a3` | `9bd387ef-05c2-48d5-92b3-49891745cc34` | Chuyện Tình Đôi Ta — TIEP. | ISRC `QT6E92690472` | `6784125853` |
| `997dbd02250711f6` | `5e6ab2ae-244c-470e-bae0-5039a65bfaab` | Đi Trốn Với Anh — TIEP. | ISRC `QT6EU2618884` | `6786969407` |
| `a80cd65b95243e5a` | `8bcd7479-435d-4504-97dd-bad94ad863a1` | Khoảnh Khắc Đó — TIEP. | ISRC `QT6E92690474` | `6784125855` |
| `a9c48c17f9ad3e2d` | `bd3b0a9d-00ea-408a-8d54-688f72b2a153` | Thanh Xuân Rực Rỡ — TIEP. | ISRC `QT3F42639969` | `6775298324` |
| `aa259280bbec7a96` | `7753736f-46e1-44a0-86c3-67bdd3847484` | Đừng Làm Trái Tim Anh Đau — Sơn Tùng M-TP | ISRC `VNA0M1936465` | `1749963740` |

Continuam pendentes: Djent A, Thrash A, o restante do tier A, V-pop B, V-pop C, e todos os tiers B e C. Os 9 ambíguos e o NO de Djent C `ea6a07279eec1e78` ficam fora. Esta promoção não publica índice novo e não altera `main`.
