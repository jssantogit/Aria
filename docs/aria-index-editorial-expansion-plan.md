# Fechamento do catálogo dinâmico — plano de ampliação do Aria-Index (2026-12-13)

## Escopo decidido

- AMS e MusicBrainz como únicos catálogos editoriais; iTunes apenas funções auxiliares. Fanart.tv e TheAudioDB adiados.
- A seleção inicial contém 65 atalhos principais e 268 estilos, totalizando 333 rotas canônicas. Atalho principal e posição hierárquica são independentes (Metal também é filho de Rock).
- Somente filhos imediatos em Subgêneros; navegação no final da página.
- Power Metal, não Hard Metal; MBID oficial f0b0aa5f-ed81-456b-85ab-492002a29eeb. Não criar alias automático de Hard Metal.
- A existência editorial de um estilo não comprova sua presença no vocabulário oficial, cobertura por provedor nem elegibilidade para shard.

## Revisão de cobertura editorial (13/12)

- C-pop, T-pop, V-pop, P-pop, pop indiano, J-rock, Filmi, Bhangra, Dangdut e clássica indiana acrescentados. C-pop, K-pop e J-pop são atalhos e filhos diretos de Pop. C-pop possui Mandopop, Cantopop e Hokkien Pop como filhos diretos; correspondência exata do Hokkien Pop e P-pop no vocabulário oficial ainda não comprovada.
- África: Afrobeats, Afrobeat (distinto), Amapiano, Highlife, Kizomba e Kuduro. América Latina/Caribe: Pop latino, regional mexicana, Bachata, Merengue, Cumbia, Tango, Calypso, Soca e Zouk. Brasil: Axé, Choro, Frevo, Brega e Carimbó. Outros: Fado, Flamenco, New Age, Experimental, Ska, Pop árabe e Pop turco. Os agrupamentos desta revisão são apresentação editorial, não novas equivalências de identidade.
- Páginas de cena regional são atalhos curatoriais, não classificações universais. A capacidade de aquisição AMS/MB e os rótulos exatos serão auditados; sem correspondência, não inferir MBID nem aprovar shard. Trilhas sonoras, música infantil e coleções de atividade/ambiente não foram misturadas automaticamente à taxonomia musical.
- Referências: https://musicbrainz.org/genres ; https://musicbrainz.org/genre/b4cc27f0-6734-4f1e-b586-6eba7588f13f ; https://music.apple.com/us/room/6456176470 ; https://www.pari.org.ph/the-rise-of-filipino-music/ .

## Ordem de execução

1. Congelar/revisar o inventário editorial; distinguir rotas, títulos, pais diretos, rótulos nativos e MBIDs. Identificar equivalências de ortografia comprovadas, sem aproximar estilos por nome. Estilos sem correspondência exata permanecem pendentes; tags livres não viram gêneros automaticamente.
2. Reutilizar a auditoria global de capacidade do exportador validado em 9948341cc7d8a023e3c58cfc3b69f6a3515cb509. Para produção, usar core e derived do mesmo snapshot oficial, com verificação de assinatura/hash e controles independentes. O relatório histórico serve de referência, não como comprovação de uma geração nova.
3. Gerar SOMENTE inventário de planejamento com scripts/catalog_musicbrainz_editorial_inventory.py. A saída cruza as rotas atuais com a tabela oficial e as estatísticas do snapshot: MBID, positivos, elegíveis oficiais não-vídeo, elegíveis com >=2 votos, capacidade tie-complete. Não cria shards. Medir separadamente diversidade de artistas (identidades distintas no conjunto inteiro, não somas de buckets), grupos de lançamento e álbuns oficiais. Medir AMS por rota e storefront BR: músicas, álbuns, artistas, lançamentos, módulos úteis e duplicação. Métricas ausentes são desconhecidas, nunca zero.
4. Classificar cada rota: AMS bem coberto; complemento MB prioritário; MB como catálogo principal quando AMS não admite conteúdo; insuficiente/pendente. Preservar os 12 controles existentes para regressão. Não rejeitar estilo só por pouca densidade: permitir descoberta live sem shard. Selecionar shards com evidência e ganho de diversidade. Manter metas anteriores (12 músicas, 12 álbuns, 8 artistas, 4 lançamentos, 5 seções) como metas editoriais, não como licença para inventar conteúdo.
5. Parametrizar o exportador de produção (hoje TAGS, contagem de roundtrip e validações fixadas em 12), preservando verificação independente, identidade de MBID, tiers completos, áudio oficial, integridade e revogação. Avaliar orçamento de requisições e distribuição. Limites atuais: 1024 candidatos/shard, 1.200.000 bytes/shard, 32.000.000 bytes de payload total, 8192 entradas no manifesto. Validar bytes efetivos e não truncar empates arbitrariamente. Não ampliar limites sem medir memória, instalação e latência.
6. Só após revisão da seleção e validação do exportador, gerar e assinar uma versão ampliada no mesmo Aria-Index, com snapshot e manifesto verificáveis. Reutilizar shards compatíveis quando permitido; não modificar a geração instalada in-place, nem substituir o floor por uma geração inválida.
7. Validar colaboração, navegação/scroll, latência, arte, relevância, diversidade e duplicação cross-provider por identidade comprovada. Uma CI consolidada após implementação; APK e smoke físico antes de merge.

## Auditoria preparada (13/12)

- A tabela de grafias MusicBrainz passa a ser única em `CanonicalGenreTaxonomy.kt`, consumida pelo ViewModel (catálogo, artistas/popularidade e resolução assinada) e pelo inventário Python. Rota e título não são o predicado de consulta. Funk Carioca não é sinônimo automático de Funk Brasileiro: preservada a rota `funk carioca`, corrigido o título. As cinco correspondências explícitas são hip-hop/hip hop, rnb/r&b, alt-country/alternative country, regional mexican/regional mexicano e corridos tumbados/corrido tumbado.
- Para um snapshot com core/derived previamente verificados pela etapa GPG/SHA do workflow de produção, executar somente a auditoria: `python3 scripts/catalog_musicbrainz_editorial_audit.py --exporter /path/exporter --core /path/mbdump.tar.bz2 --derived /path/mbdump-derived.tar.bz2 --snapshot YYYYMMDD-HHMMSS --scratch-parent /path/scratch --output /path/new-report`. Exige checkout limpo no SHA 9948341c. Produz control.json, capacity.json e editorial-inventory.json; publica o diretório de relatórios apenas após sucesso dos três passos. Não verifica a assinatura dos dumps por si só, não gera shards e não acessa o repositório Aria-Index.
- AMS: `AmsTrackGenreAndHeroLiveTest.editorialRouteReadinessInventory` lista todas as rotas e seu suporte no código, sem rede. `editorialCoverageBatch` requer AMS_EDITORIAL_AUDIT_LIVE=1 e AMS_EDITORIAL_AUDIT_TAGS com 1–8 rotas separadas por |. Executa o produtor real BR + projeção final, registra cobertura e tempo; read=not_configured/timeout/denied/stale/failed não equivale a zero. Um resultado parcial não equivale a sucesso integral.
- Recuperados logs históricos do controle Green #47375365697, job 145188904550, snapshot 20261202-002233: 322.520 associações positivas, 310.322 elegíveis e 66.550 elegíveis com >=2 votos (soma das 12 linhas observadas); isso não mede as demais 321 rotas. O conector não retornou os artefatos dessa execução. Nova auditoria integral e medições AMS ainda pendentes.

## Estado atual

Auditoria MusicBrainz integral Green na execução isolada #49141929277, snapshot oficial 20261210-162346: 316/333 correspondências aceitas (94,9%), 17 sem MBID aceito e 18 rotas na fila de revisão (uma delas é o alias revisado Uplifting Trance → Melodic Trance). AMS live anterior #49130718665 Green: 52 rotas configuradas (12 curators, 40 styles), 36 styles ricos, 2 abaixo do alvo e 2 parciais. O código agora configura 55 rotas (12 curators + 43 styles), incluindo Arabic Pop, Uplifting Trance e Música Caipira; as três novas rotas ainda aguardam homologação live. Nenhum shard aprovado, nenhum índice ampliado publicado. Auditoria isolada #49147566889 está medindo targets 12/24/48/96 e export completo; CI Android geral, APK e merge continuam adiados.

### Identidade editorial após revisão de grafias

O inventário reconciliado no snapshot 20261210-162346 confirma 316/333 (94,9%). As cinco correspondências editoriais originais são hip-hop → hip hop, rnb → r&b, alt-country → alternative country, regional mexican → regional mexicano e corridos tumbados → corrido tumbado. Seis variantes ortográficas adicionais são synth-pop, nu disco, italo-disco, euro-disco, coldwave e samba-rock. Uplifting Trance tem alias MusicBrainz revisado para Melodic Trance (MBID 13e409d0-fe4a-4dd4-a957-6e06462b085f), contabilizado como correspondência editorial revisada, não como nome exato.

As 17 rotas efetivamente sem MBID aceito são: arabic pop, p-pop, chamber music, progressive death metal, raw black metal, youth crew, choral, celtic folk, space music, drone ambient, reggae fusion, traditional gospel, clube da esquina, música caipira, hokkien pop, banda e soleá. A fila de revisão ainda contém 18 rotas porque inclui Uplifting Trance, já mapeada por alias revisado. Não excluir rotas nem inferir equivalência por semelhança; tags comunitárias continuam evidência separada.

### Capacidade dos dez empates acima de 1024

| Rota | Candidatos no tier completo | Votos no corte | Partes mínimas de 1024 |
|---|---:|---:|---:|
| tango | 1198 | 1 | 2 |
| hardstyle | 1148 | 1 | 2 |
| dub techno | 1254 | 1 | 2 |
| hard techno | 2212 | 1 | 3 |
| gypsy jazz | 1117 | 1 | 2 |
| technical death metal | 1266 | 1 | 2 |
| brutal death metal | 1995 | 1 | 2 |
| old school death metal | 1288 | 1 | 2 |
| melodic hardcore | 1047 | 1 | 2 |
| neofolk | 1333 | 2 | 2 |

Total: 13.858 candidatos no conjunto dos dez overflows; nove cortes estão em um voto e um em dois votos. No target12/cap1024: 270 rotas cabem, 36 estão underfilled (12 sem nenhum candidato e 24 com algum) e 10 excedem o limite por empate. Isso não comprova relevância nem autoriza particionar o formato atual. Multipart exige contrato de grupo atômico, identidade única, integridade e revogação conjunta; uma parte isolada não comprova a completude do empate. Não ampliar o limite nem selecionar prefixos arbitrários. Priorizar diversidade e confirmação antes de publicar os casos de baixa confiança.

### Reutilização do workspace

O benchmark #49123800377 havia medido 711,86 s de preparação. A auditoria integral #49141929277 reduziu a preparação seeded para 448,26 s (7 min 28 s; pico 243.520 KiB); o workspace compacto caiu de 1.078.775.808 para 295.964.672 bytes em 17,19 s. A auditoria das lacunas levou 309,16 s. No controle de 12 gêneros, o exportador rápido foi byte-equivalente ao anterior: 19.757 bytes, 4,059563 s no caminho antigo contra 0,020526 s no novo. O export integral de 316 rotas nos targets 12/24/48/96 está em execução na #49147566889; ainda não publicar shards nem alterar limites. O workspace single-pass, compactação, projeção rápida, exportador e respectivas regressões foram incorporados ao PR #246 no commit `b5386932` (23 scripts/fixtures/testes); o workflow de produção ainda usa o exportador anterior e não foi migrado. O novo caminho opcional do inventário aceita `--workspace /path/fast-workspace --snapshot YYYYMMDD-HHMMSS --root /path/Aria --output /path/new-report.json`. Confere recibo, hashes de banco/controle/capacidade e identidade de toda a taxonomia; lê o banco imutável. Não aceita workspace de outro snapshot ou combinações com os parâmetros de dumps. O recibo é integridade de scratch confiável, não assinatura de produção.

### Revisão semântica das 18 lacunas

- Uplifting Trance: crosswalk para melodic trance (MBID 13e409d0-fe4a-4dd4-a957-6e06462b085f), conforme descrição oficial e relação externa com Uplifting Trance em https://musicbrainz.org/genre/13e409d0-fe4a-4dd4-a957-6e06462b085f. O gate do inventário exige este MBID; não altera a rota editorial ou aprova shard. Cobertura projetada 316/333, ainda depende do inventário no snapshot.
- Celtic Folk → celtic (gênero oficial sob folk), Banda → banda sinaloense, Música Caipira → sertanejo raiz: candidatos de nomenclatura, não equivalências aplicadas; revisar extensão e aliases. Space Music → space ambient e Traditional Gospel → traditional black gospel têm escopo potencialmente mais estreito; P-Pop → opm tem escopo mais amplo. Não aprovar automaticamente.
- Chamber Music: AMS #49130718665/job 151134338482 read=complete, rich, 24 músicas, 46 álbuns, 12 artistas, 21 lançamentos, 7 seções; manter AMS. Uplifting & Euphoric Trance de Enhanced Music (https://music.apple.com/br/playlist/uplifting-euphoric-trance/pl.11e22f7be86b45e5aa78071fad254c08) é pista de aquisição BR, não rota homologada. Progressive Death Metal aparece em tags de artistas MB (Death, Dan Swanö), sem comprovar volume de gravações. Clube da Esquina é movimento editorial, não inferir gênero pelo título de álbum ou pela tag MPB.
- Script read-only `catalog_musicbrainz_editorial_gap_audit.py` consulta as 18 rotas originais, grafias alternativas, genre/genre_alias do Core, tag e contagens positivas/2+ separadas por entidade (recording, artist, release, release_group) do Derived. Não cria MBID, não equipara tags comunitárias a gêneros, não conta elegibilidade de áudio. Usa helper do exportador experimental fixado em e460861b, input previamente verificado por GPG e hashes conferidos novamente. Testes escritos, ainda não executados; nenhum relatório de snapshot gerado. Preservar as 333 rotas.

### Fontes AMS configuradas — homologação live pendente

A inspeção direta do catálogo BR confirmou cinco playlists exatas para as três rotas novas. Os seeds estão no código, mas a homologação do produtor real ainda depende da CI consolidada e do smoke. Não confundir identidade pública com cobertura aprovada.

| Rota | Playlist | Curador | Tipo | Identificador |
|---|---|---|---|---|
| Arabic Pop | Pop árabe: essenciais | Apple Music: árabe | editorial | pl.13ed4275930a49a3840a9ea81913cc63 |
| Arabic Pop | Pop árabe: hits | Apple Music: árabe | editorial | pl.6fcb091df0ea47ba8226a0c45ec3a060 |
| Uplifting Trance | Uplifting & Euphoric Trance | Enhanced Music | external | pl.11e22f7be86b45e5aa78071fad254c08 |
| Uplifting Trance | Uplifting Trance - Pure Euphoria & Energy | Black Hole Recordings | external | pl.9267a69da5b845a5a6ab6bb3278bc6da |
| Música Caipira | Música caipira: essenciais | Apple Music | editorial | pl.49e0acaa794846e5b339eabe5cacdc4e |

As duas playlists externas de Uplifting Trance são permitidas individualmente por ID, título, curador, tipo `external` e storefront BR; nenhuma regra genérica para playlists externas foi criada. Os itens continuam sujeitos a revalidação de identidade, trilhas, álbuns e cobertura. Música Caipira tem apenas uma playlist de estilo exata confirmada; seu mínimo de fontes foi reduzido para uma exceção explícita, mas somente se os demais pisos continuarem satisfeitos (12 músicas, 12 álbuns, 8 artistas e 4 lançamentos).

### Outras pistas ainda não configuradas

| Rota | Fonte candidata | Storefront observado | Identificador |
|---|---|---|---|
| P-pop | Pop filipino em Áudio Espacial — Apple Music Filipinas | US; BR não verificado | pl.51856740ea2a45c88adb349fd0481419 |
| Banda | Al Cien con la Banda — Apple Music Música mexicana | US; BR não verificado | pl.017e24ce703847f8a62376fa74b083ce |
| Celtic Folk | Celtic Essentials — Apple Music Worldwide | SA; BR não verificado | pl.1c869b680b0940219934e5701b287449 |

Música de Câmara permanece coberta pelo caminho nativo AMS e foi homologada como rich na auditoria anterior. Para as demais lacunas, playlist pública não comprova cobertura das cinco metas nem identidade dos itens. Não atribuir todo o catálogo de um artista ou do gênero pai ao subgênero.

### Auditoria de diversidade e expansão AMS — continuação

- Script `catalog_musicbrainz_editorial_diversity.py`: mede artistas MBID distintos e concentração por artista nos tiers completos dos targets 12, 24, 48 e 96 (inclusive overflow), além do pool 2+ votos. Não soma buckets nem conta créditos duplicados; unmatched permanece desconhecido. O pool 2+ é teto de viabilidade, não lista exportada. O workspace compacto ainda não mede diversidade de álbuns/grupos de lançamento. Nenhum shard aprovado.
- Auditoria #49141929277 Green na branch `audit/editorial-gap-diversity-20261213`, snapshot 20261210-162346, GPG/SHA conferidos. Resultado target12: 181/316 categorias têm oito artistas no tier completo; 183/316 têm oito no pool 2+ votos. Os conjuntos não são aninhados: 110 em ambos, 71 somente no tier completo, 73 somente no pool 2+, 62 em nenhum. Esses números medem possibilidade, não composição final nem aprovação.
- A resolução adaptativa seleciona, por gênero, o menor target íntegro (12/24/48/96) que alcança oito artistas distintos; quando nenhum alcança o piso, escolhe o maior pool íntegro disponível, e não publica gêneros sem candidatos ou com overflow em todos os targets. A seleção usa tiers completos, não corta empates. Falhas/rejeições não contam para a diversidade. O descriptor do manifesto aceita o único target assinado por gênero e rejeita manifestos ambíguos com múltiplos targets sem seleção explícita. O runtime já consome o target do descriptor assinado; o bundle real adaptativo ainda não foi homologado nem publicado.
- Em `61786b57`, o script `catalog_musicbrainz_editorial_bundle.py` passou a montar um bundle adaptativo não assinado a partir do workspace validado, reconciliando snapshot, 333 rotas, MBIDs, histogramas completos, recomendações, descriptors e SHA-256 dos payloads. A verificação impede divergências entre relatório, shard e `expected.properties`.
- O gerador respeita o limite de instalação do Android: **32.000.000 bytes para todos os shards juntos**, além do limite de 1.200.000 bytes por shard e 1.024 candidatos por tier. Se ultrapassar o teto global, falha fechado; não trunca nem omite conteúdo silenciosamente.
- O roundtrip Android agora valida todos os shards e a assinatura do bundle completo, instala o mesmo pacote pelo `MusicBrainzDurableBundleStore`, reabre e reautentica os bytes persistidos, e executa revalidação MusicBrainz real numa amostra representativa de gêneros. O tamanho do bundle e a amostra live são independentes.
- Workflow `.github/workflows/musicbrainz-editorial-adaptive-roundtrip.yml` preparado para `workflow_dispatch` e push restrito à branch de auditoria dedicada. Baixa/verifica snapshot oficial, gera workspace, escolhe target por gênero, assina apenas em scratch, valida todos os shards, instalação durável/reabertura e 12 gêneros live; três gêneros adicionais são testados com piso live de oito artistas. Publica apenas métricas agregadas. **Ainda não foi disparado.**
- A execução #49147566889 terminou Red somente no agregador final: `KeyError: complete_tier` ao incluir rotas unmatched, que não possuem esse campo. Download, assinatura GPG/SHA, workspace e cálculos por rota concluíram. Reconstituindo a política adaptativa sobre os 316 registros logados (não é bundle exportado): 294 rotas selecionáveis; 22 skips (12 sem candidatos e 10 com overflow em todos os targets); distribuição 12=204, 24=43, 48=28, 96=19; 257 atingem oito artistas e 37 ficam best-effort; 40.739 candidatos completos. Não houve export/benchmark final, assinatura de produção ou publicação; bytes reais do pacote ainda pendentes. Corrigir o agregador antes de qualquer reexecução.
- AMS: Arabic Pop, Uplifting Trance e Música Caipira entram no mapa de aquisição playlist-led, preservando as 40 rotas baseline. Fontes BR agora verificadas diretamente: duas playlists editoriais de Pop árabe (Apple Music: árabe), duas playlists profissionais externas de Uplifting Trance (Enhanced Music e Black Hole Recordings) aceitas somente por ID/título/curador/tipo `external` exatos, e uma playlist editorial de Música caipira (Apple Music). Os seeds não homologam as rotas live; continuam pendentes os testes de cobertura e riqueza. Nenhuma CI Android nova, APK ou merge.

### Migração de produção e transporte agrupado — 13/12

- A seleção live usa a identidade oficial do descriptor via inventário (não o ID editorial), com 12 gêneros representativos e três provas de oito artistas contidas nessa amostra. Regressões de aliases, rotas ausentes e divergências de target/rows. Propriedades de roundtrip agora usam UTF-8 nos produtores e consumidores Python/Kotlin; preservam Tropicália e demais tags internacionais.
- A distribuição legada baixava N+2 assets individualmente sob um orçamento de 45 s. Novo transporte `ARIAMBPK` v1, sem compressão, agrupa manifesto, assinatura e shards em um asset `bundle-N.bin`. Framing estrito, count e limites de manifesto/assinatura/shard/total; nenhum nome de arquivo vindo do payload; rejeita truncamento e bytes extras. A assinatura ECDSA e hashes dos shards continuam a autoridade. Cliente atualizado aceita releases antigas e novas; clientes antigos não reconhecem o formato agrupado. A promoção deve ser coordenada com APK atualizado. Sem aumento do teto de payload nem mudança de esquema assinado.
- O publisher verifica staging, upload draft, unpack, readback autenticado e igualdade de todos os arquivos antes de promover. O workflow de produção agora usa o exportador rápido adaptativo para snapshots novos, com fallback snapshot-only se o seed da API divergir; geração = epoch do snapshot, contagem derivada e prova live amostral. Bootstrap fixo histórico preservado. Agendamento proposto duas vezes por semana (seg/qui) para não deixar janela mensal maior que a validade de 14 dias. Alterações apenas no draft, não executadas em produção.
- A prova adaptativa passa a exigir que Python gere o asset efêmero e Kotlin leia os mesmos bytes pelo parser real, instale pelo provisioner e reautentique o armazenamento; relatório rejeita prova ausente, extra ou inconsistente. A validação integrada nova ainda não foi executada.
- Execução #49172087497 Red no fixture negativo de diversidade (contadores de identidade/evidência divergiam antes de atingir a asserção pretendida); corrigido em 6611885e sem relaxar o gate. #49172226206: gates Python Green, Red na resolução do plugin Gradle KSP 2.3.11, antes de compilar Kotlin ou baixar dumps. #49172517606: gates Python Green (incluindo framing, publicação sintética agrupada, UTF-8 e seleção live), preparação JVM em execução no checkpoint 6978d67c (tree da branch de auditoria 446795e9). A prova integrada adicionada em 7cad0acc é posterior a esse checkpoint. Nenhuma alteração de versão KSP, CI Android geral, APK, assinatura de produção, publicação ou merge. Diversidade de álbuns/grupos de lançamento ainda não comprovada.
