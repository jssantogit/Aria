# Capas autorais — reprodução das famílias

A grade de revisão mostra pares. À esquerda fica o WebP de referência do pacote congelado. À direita fica a nova exportação. Dancehall é uma correção gráfica isolada. As demais variantes exigem uma associação do banco autoral para o gênero, o papel editorial e, quando aplicável, o período.

## Onde está cada fórmula

| Família | Código em scripts/ | Parâmetros e limites |
| --- | --- | --- |
| Jazz por ano | aria_editorial_closure_pilot.jazz_year | Quadrante 3 de plate-charts.png, DM Serif Display e DM Sans. Troca o ano dentro da área de impressão. |
| Metal por década | aria_editorial_closure_pilot.metal_decade | Dois campos diagonais, Inter e DM Sans. Manter “Anos” e a década. |
| K-pop por ano | aria_editorial_closure_revision e aria_authorial_artwork_render | Quadrante 0 de revision-plates.png. A seleção anual não recebe rótulo de ranking. |
| Panorama e Descobertas de Jazz | aria_editorial_diversity_pilot e aria_authorial_artwork_render | Jazz atual e Jazz sem fronteiras fornecem duas composições diferentes. Reaplicar o tipo sobre a arte sem letras. |
| Estações | aria_editorial_cover_v3.station e paletas de aria_editorial_cover_v4 | Campo de luz, granulação e rótulo inferior. O piloto aplica a paleta da família a Vocal Jazz e Progressive Metal. |
| Rock e K-pop | aria_editorial_crafted_direction.rock e .kpop | Texto impresso sobre a geometria 3D antes do render Cycles. Manter iluminação, materiais e câmera das cenas. |
| Dancehall | aria_editorial_crafted_direction.dancehall | A impressão reserva papel verde no alto à direita para o logotipo. |

## Verificação

O workflow aria-authorial-artwork-render.yml usa os artefatos 18421442944 e 18422346124, confere os hashes e gera comparacao-240.png, comparacao-120.png, os WebP de 1024 e 512 e manifest.json. As entradas referenciam a origem e o hash do controle. As legendas ficam fora da arte.

A escolha da data mais próxima só seleciona amostras existentes para a grade. Nunca substitui uma data solicitada no catálogo. O gerador não associa arte a perfis de artistas nem altera o índice ativo. As seis associações exatas permanecem reservadas. As receitas sem direção definida continuam sem renderização.

Os artefatos de CI têm retenção limitada. Para reproduzir depois da expiração é preciso conservar os pacotes e atualizar as referências verificadas. O contraste de texto composto em 2D e da marca é medido sobre a imagem de trabalho. O lettering dos objetos 3D exige inspeção visual em miniatura.

## Piloto de 01/01/2027

[CI #53193412602](https://github.com/jssantogit/Aria/actions/runs/53193412602) · [Arquivos de revisão](https://github.com/jssantogit/Aria/actions/runs/53193412602/artifacts/18423825113)

![Referências à esquerda, novas variantes à direita](comparacao.jpg)

## Aprovação e diversidade

João aprovou as fórmulas. Os pares mostram a fidelidade de reprodução. Na expansão, evitar repetir o mesmo desenho em capas vizinhas. Uma nova cor, data ou legenda conserva a identidade da composição. Variar a ilustração, o enquadramento, a hierarquia tipográfica e os objetos conforme o contexto musical. Manter a linguagem comum das estações.

O ensaio aria_artwork_diversity.py testa uma janela de dois vizinhos por lado em ordem simulada. Preserva mestres exatos e sinaliza lacunas quando falta uma alternativa compatível. O teste usa identificadores de composição declarados e não mede similaridade visual entre desenhos diferentes. A ordem real do Android ainda precisa ser validada.
