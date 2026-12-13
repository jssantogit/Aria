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

Auditoria MusicBrainz Green no job 151105319964 da execução #49122043165, snapshot 20261210-162346. AMS isolado #49130718665 Green: 52 rotas configuradas (12 curators, 40 styles), 36 styles ricos, 2 abaixo do alvo e 2 parciais. As 281 rotas não configuradas não equivalem a catálogo vazio. A classificação dos curators foi corrigida; gate focado #49139365705 Green. Nenhuma seleção de shards aprovada, nenhum índice ampliado publicado. Sem CI Android geral, APK ou merge.

### Identidade editorial após revisão de grafias

O log original contém 333 linhas, 309 correspondências e 24 não correspondências. Seis grafias revisadas (synth-pop, nu disco, italo-disco, euro-disco, coldwave, samba-rock) elevam a projeção para 315; ainda é necessário reconciliar os MBIDs e a capacidade dos seis no mesmo snapshot.

As 18 rotas remanescentes são: arabic pop, p-pop, chamber music, uplifting trance, progressive death metal, raw black metal, youth crew, choral, celtic folk, space music, drone ambient, reggae fusion, traditional gospel, clube da esquina, música caipira, hokkien pop, banda e soleá. Não excluir rotas nem inferir equivalência. Revisão semântica e evidência oficial são obrigatórias.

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

Total: 13.858 candidatos, 21 partes teóricas; nove dos dez cortes estão no tier de um voto. Isso não comprova relevância nem autoriza particionar o formato atual. Multipart exige contrato de grupo atômico, identidade única, integridade e revogação conjunta; uma parte isolada não comprova a completude do empate. Não ampliar o limite ou selecionar prefixos arbitrários. Priorizar diversidade e confirmação antes de publicar os casos de baixa confiança. Dos 35 underfilled originais, 12 têm zero elegíveis e 23 têm algum candidato; ausência de shard não equivale a inexistência do gênero.

### Reutilização do workspace

O benchmark #49123800377 mediu 0,75 s para exportar as 309 correspondências, 1.011.382 bytes em 287 shards não assinados; preparação 711,86 s. O novo caminho opcional do inventário aceita `--workspace /path/fast-workspace --snapshot YYYYMMDD-HHMMSS --root /path/Aria --output /path/new-report.json`. Confere recibo, hashes de banco/controle/capacidade e identidade de toda a taxonomia; lê o banco imutável. Não aceita workspace de outro snapshot ou combinações com os parâmetros de dumps. O recibo é apenas integridade de scratch confiável, não assinatura de produção. O caminho anterior permanece disponível. Teste sintético adicionado, ainda não executado nesta alteração. O inventário pode ser regenerado após corrigir grafias sem nova descompactação dos dumps.

### Revisão semântica das 18 lacunas

- Uplifting Trance: crosswalk para melodic trance (MBID 13e409d0-fe4a-4dd4-a957-6e06462b085f), conforme descrição oficial e relação externa com Uplifting Trance em https://musicbrainz.org/genre/13e409d0-fe4a-4dd4-a957-6e06462b085f. O gate do inventário exige este MBID; não altera a rota editorial ou aprova shard. Cobertura projetada 316/333, ainda depende do inventário no snapshot.
- Celtic Folk → celtic (gênero oficial sob folk), Banda → banda sinaloense, Música Caipira → sertanejo raiz: candidatos de nomenclatura, não equivalências aplicadas; revisar extensão e aliases. Space Music → space ambient e Traditional Gospel → traditional black gospel têm escopo potencialmente mais estreito; P-Pop → opm tem escopo mais amplo. Não aprovar automaticamente.
- Chamber Music: AMS #49130718665/job 151134338482 read=complete, rich, 24 músicas, 46 álbuns, 12 artistas, 21 lançamentos, 7 seções; manter AMS. Uplifting & Euphoric Trance de Enhanced Music (https://music.apple.com/br/playlist/uplifting-euphoric-trance/pl.11e22f7be86b45e5aa78071fad254c08) é pista de aquisição BR, não rota homologada. Progressive Death Metal aparece em tags de artistas MB (Death, Dan Swanö), sem comprovar volume de gravações. Clube da Esquina é movimento editorial, não inferir gênero pelo título de álbum ou pela tag MPB.
- Script read-only `catalog_musicbrainz_editorial_gap_audit.py` consulta as 18 rotas originais, grafias alternativas, genre/genre_alias do Core, tag e contagens positivas/2+ separadas por entidade (recording, artist, release, release_group) do Derived. Não cria MBID, não equipara tags comunitárias a gêneros, não conta elegibilidade de áudio. Usa helper do exportador experimental fixado em e460861b, input previamente verificado por GPG e hashes conferidos novamente. Testes escritos, ainda não executados; nenhum relatório de snapshot gerado. Preservar as 333 rotas.

### Candidatos AMS para revisão live BR

Pistas públicas consultadas após a auditoria das 52 rotas; nenhuma delas constitui configuração de runtime ou admissão no Aria.

| Rota | Fonte editorial candidata | Storefront observado | Identificador |
|---|---|---|---|
| arabic pop | Arabic Pop Essentials — Apple Music Arabic | BR | pl.13ed4275930a49a3840a9ea81913cc63 |
| música caipira | Música caipira: essenciais — Apple Music | BR | pl.49e0acaa794846e5b339eabe5cacdc4e |
| uplifting trance | Uplifting & Euphoric Trance — Enhanced Music | BR | pl.11e22f7be86b45e5aa78071fad254c08 |
| p-pop | Pop filipino em Áudio Espacial — Apple Music Filipinas | US; BR ainda não verificado | pl.51856740ea2a45c88adb349fd0481419 |
| banda | Al Cien con la Banda — Apple Music Música mexicana | US; BR ainda não verificado | pl.017e24ce703847f8a62376fa74b083ce |
| celtic folk | Celtic Essentials — Apple Music Worldwide | SA; BR ainda não verificado | pl.1c869b680b0940219934e5701b287449 |

Para clubes/cenas e estilos, candidatos precisam de ID, título, curador, storefront e escopo editorial verificados. Não atribuir todo o catálogo de um artista ou do gênero pai ao subgênero. Playlist pública não comprova acesso pelo AMS, cobertura das cinco metas, nem identidade dos itens. Música de Câmara é a única das 18 lacunas originais já configurada e homologada como rich na auditoria; as demais dependem de aquisição nova ou da evidência MB. Não alterar o corpus AMS congelado antes de implementar e validar os contratos dessas rotas.

### Auditoria de diversidade e expansão AMS — continuação

- Script `catalog_musicbrainz_editorial_diversity.py`: mede artistas MBID distintos e maior concentração por artista sobre o tier completo (inclusive overflow) e sobre todo o pool 2+ votos. Não soma buckets nem conta créditos duplicados; unmatched permanece desconhecido. Sem grupos de lançamento no workspace compacto, sem aprovação de shards. Testes escritos.
- Auditoria isolada #49141929277 na branch `audit/editorial-gap-diversity-20261213`, checkout fixado ao commit 53dc45fc e exportador e460861b; usa snapshot histórico 20261210-162346 (GPG/SHA). Executa gates sintéticos, aliases/tags, preparação com seed opcional e fallback exclusivamente em divergência comprovada, reconciliação das 333 rotas e diversidade. Só agregados, nenhum shard publicado, sem CI Android geral.
- AMS: Arabic Pop, Uplifting Trance e Música Caipira entram no mapa de aquisição playlist-led, preservando as 40 rotas de estilo anteriores separadamente. Três seeds BR com validação exata de ID/título/curador/tipo editorial/storefront na resposta nativa. Não admitir a playlist Enhanced Music se o tipo real for não editorial; nenhum allowlist genérico de terceiros. As três rotas estão configuradas, mas não homologadas live; Pop Árabe continua atalho principal na taxonomia editorial e recebe classificação de curator no relatório de cobertura. As demais três pistas estrangeiras continuam sem configuração. Nenhuma CI Android nova; testes escritos.
