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

## Estado atual

Organização e script read-only preparados. Nenhum dump novo processado, densidade não medida nesta rodada, nenhuma seleção de shards aprovada, nenhum índice gerado ou publicado. Testes adicionados mas não executados. A ampliação deve permanecer dentro da frente atual, sem novos providers nem outra arquitetura de índice.
