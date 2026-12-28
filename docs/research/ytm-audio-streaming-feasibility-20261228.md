# Estudo isolado — Reprodução musical via streaming (YTM)

**28/12/2026 — pesquisa, não implementação.** Branch baseada em `19f5797978a3aec8e1b3668ebd49862cea700517` da engine candidata, sem alterar a branch que Astra está implementando. Solicitação de João: opção "Reprodução via streaming" em Reprodução, ao lado de Prévia, somente gravação musical oficial, nunca versão de vídeo tocando como se fosse faixa normal. Nenhum APK, merge ou alteração de produção.

## 1. Evidência e conclusão da viabilidade

- [Auditoria YTM original](https://github.com/jssantogit/Aria/blob/19f5797978a3aec8e1b3668ebd49862cea700517/docs/research/youtube-music-provider-audit-20261227.md): ytmusicapi usado como referência funcional, InnerTubeX como referência Kotlin, nenhum novo dependency de reprodução. Catálogo, detalhes, páginas de artistas/álbuns e recomendações de rádio de metadados são suportados. Playback/download excluídos na integração.
- [InnerTubeX, README pinado em 9470423464f7ed4de400810feb8bb3a42f2b7303](https://github.com/MetrolistGroup/innertubex/blob/9470423464f7ed4de400810feb8bb3a42f2b7303/README.md): confirma suporte técnico declarado a streaming de áudio e vídeo, licença GPL-3.0. Sua presença como referência não significa que o Aria incorporou a biblioteca, nem que seu uso seja autorizado para reprodução do catálogo musical.
- [APIs públicas do YouTube](https://developers.google.com/youtube/apis) e [políticas de desenvolvedor](https://developers.google.com/youtube/terms/developer-policies): não foi identificada uma API pública licenciada de reprodução musical nativa de áudio para o Aria. O player de vídeo não satisfaz a solicitação; reprodução de áudio isolado, player oculto ou acesso fora das permissões não satisfazem o contrato. É necessária uma integração de áudio expressamente autorizada antes de ativar streaming nativo. A abertura explícita do app oficial é uma ação externa, não streaming nativo.
- **Resultado:** arquitetura de seleção/admissão viável; streaming YTM operacional não validado. A implementação atual permanece metadata-only. Não houve consulta de mídia, download, reprodução, extração, alteração de dependência ou tentativa de contornar restrições.

## 2. O que o Aria já consegue distinguir (inspeção estática)

| Arquivo | Evidência | Implicação |
| --- | --- | --- |
| YouTubeMusicFoundation.kt | `isAllowedAudioTrack` aceita somente tipo ATV explícito; nulo/vazio não passam. `isExplicitlyVideo` rejeita OMV, UGC e faixas privadas, mas retorna falso para desconhecido. | Para reprodução, negar por ausência de classificação positiva; o simples fato de não ser vídeo explicitamente não comprova uma faixa. ATV é evidência de catálogo, não prova de autorização de áudio. |
| YouTubeMusicParser.kt | O parser de linhas responsivas rejeita tipos e IDs contraditórios, mas permite tipo ausente em linhas SONG para metadados. Durações contraditórias tornam-se nulas. | Não promover automaticamente os resultados SONG do catálogo para ativos tocáveis. Não tratar duração nula ou conflito como correspondência positiva. |
| YouTubeMusicModels.kt | Itens têm ID nativo em escopo de mercado/tipo, artistas, álbum, duração e tipo de mídia potencialmente nulos. | Precisamos de prova positiva de identidade e tipo para o mesmo registro nativo, não somente um nome ou thumbnail. |
| YouTubeMusicOperationRegistry.kt | Catálogo público permitido; reprodução/download excluídos. | A auditoria não muda a lista de operações permitidas. |
| ProviderCapabilityRegistry.kt | Capacidade YTM de catálogo e arte; não há AUDIO_PLAYBACK ou DOWNLOAD YTM. Apple Music limitada a prévias. | A opção streaming tem estado e opt-in separados, sem herdar permissões de catálogo, arte ou preview. |
| CanonicalRemotePlayback.kt | A fila remota usa ID canônico de gravação, ativo e provider; nenhuma credencial persiste no identificador lógico. | Reusar essa fronteira para um futuro adaptador autorizado; não substituir gravação nem expor credenciais à fila. |
| YouTubeMusicCatalogProviderTest.kt | Testes existentes de rejeição de OMV/UGC, metadados ATV, duração, continuidade, isolamento de catálogo e ausência de playback/download. | Base de regressão: confirma filtros de catálogo, não prova playback/licença. |

## 3. Contrato de produto para uma integração futura autorizada

- Uma opção explícita **Reprodução via streaming** em Biblioteca e reprodução, separada de Prévias, Biblioteca, servidores próprios, extensões e Downloads. Padrão: indisponível enquanto nenhum adaptador de áudio autorizado oferecer a capacidade.
- Modo automático prioriza arquivo local, servidor próprio e outras fontes de reprodução autorizadas. Seleção de metadados por AMS/Spotify/YTM não implica permissão de áudio.
- Identidade tipada confirmada do artista, gravação, edição, versão e correspondência temporal; coincidência de nome isolada é insuficiente. A seleção da gravação permanece independente da fonte.
- Admitir somente um recurso de áudio musical oficial cuja identidade corresponde à faixa escolhida e cuja autorização e disponibilidade são positivas e atuais. Se um vídeo musical, live, remix, cover, edição alternativa ou outra versão representa gravação diferente, recusá-lo. Uma versão live ou remix pode ser escolhida deliberadamente na própria entidade, nunca como substituição silenciosa.
- Se tipo de mídia desconhecido, crédito divergente, identidade ambígua, duração contraditória, ausência de direito/estado de reprodução ou permissão revogada: retornar indisponível para aquela fonte, não iniciar áudio. Não fazer fallback para vídeo, não usar apenas o título como substituto, não baixar automaticamente.
- Adotar fila canônica e fronteiras de sessão já existentes, revogação por capacidade sem atingir Biblioteca/Downloads, sem clipes e sem dados de áudio protegidos em cache.

## 4. Matriz de provas a executar antes de qualquer integração

Todos os casos metadata-only ou com mídia original de teste/autorizada; nenhum fetch de catálogo protegido para testes de áudio.

| Caso | Esperado |
| --- | --- |
| Mesma obra, mesma gravação, tipo de áudio comprovado, ativo autorizado | Elegível |
| Faixa oficial mas sem prova de reprodução autorizada | Indisponível |
| Mesmo título: versão de vídeo, clipe oficial ou lyric video | Rejeitado |
| UGC, cover, upload privado não autorizado ou desconhecido | Rejeitado |
| Dois IDs conflitantes na mesma linha ou tipo ausente | Rejeitado para reprodução, mesmo quando metadado catalogável |
| Outra versão (show, remix, edição alterada) | Não substituir gravação selecionada |
| Duração/autor/edição incompatível | Rejeitado; investigar identidade separadamente |
| Preview 30s habilitado e streaming desligado | Preview somente, sem promover para faixa completa |
| Revogação durante resolução | Cancelar/discard; fila preserva identidade |
| Retorno após offline/erro | Apenas fontes autorizadas e elegíveis; nunca buscar vídeo nem disparar download |
| Credenciais/contas em fila persistida | Nenhuma informação confidencial |
| Sem fonte apta | Estado honesto de indisponibilidade |

Antes de adicionar qualquer operação de mídia: obter documentação de acesso/licença de uma integração nativa de áudio autorizada, testar com ativos autorizados ou sintéticos, medir versão/tipo, controle de sessão, disponibilidade e integridade. Não transformar classificação ATV em autorização de reprodução. A documentação atual não permite declarar a etapa pronta para implementação de streaming YTM funcional.

Referência de interface: [Contrato de Experiência musical](https://app.notion.com/p/444fe7e229fd8176828ec335be4f9fd2?pvs=204). A capacidade é posterior à estabilização da engine; este branch preserva a pesquisa sem alterar runtime.
