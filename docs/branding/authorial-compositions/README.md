# Diversidade de composição

Cada linha da [grade](variantes.jpg) representa a mesma identidade. As colunas mostram alternativas para seleção, e não uma sequência de reprodução.

* Jazz por ano usa ilustração com saxofone, piano com título vertical, fotografia de ambiente com escrita manual ou cartaz com moldura.
* Metal por década usa campo diagonal, amplificador, impressão angular ou braço de guitarra. A indicação “Anos” faz parte do título.
* Panorama de Jazz alterna título em grande escala, cartaz com moldura, pintura instrumental e fotografia de ambiente.
* Descobertas de Jazz alterna colagem, fotografia com caligrafia, pintura gestual e fotografia de piano.

## Como selecionar

Em `scripts/aria_artwork_compositions.py`, a função `options` associa gênero e papel a uma lista de desenhos permitidos. Imagens reutilizadas entre papéis mantêm o mesmo identificador de composição. A função `draw` recebe a identidade e o desenho. O ano ou década vem da identidade. Os mestres ficam reservados.

Em `scripts/aria_artwork_diversity.py`, `select_shelf` resolve a sequência visível por programação dinâmica. O custo prioriza preencher os espaços respeitando a distância entre desenhos, depois a preferência determinística por identidade. Com distância dois, cada trio consecutivo tem desenhos distintos se existirem opções compatíveis. Conflitos entre mestres são sinalizados. Uma coleção sem solução permanece pendente. Para preservar uma página já exibida, o consumidor deve manter as escolhas confirmadas ao acrescentar novas páginas.

## Limites do ensaio

A comparação estrutural considera a distribuição de bordas verticais e horizontais numa grade 16 × 16 antes de desenhar tipografia e marca. A distância de 0,32 é um limiar experimental. O teste inclui uma inversão de cores como controle negativo. Essa medida ajuda a detectar cópias, sem garantir originalidade estética.

O ensaio de ordem cobre as sequências reais de cada família em dois sentidos. O teste de periodicidade descarta ciclos fixos de três ou quatro que cubram toda a série testada. Ele não impede toda repetição distante ou parcial. A verificação de catálogo usa ordem simulada e distingue uma opção selecionada de um WebP efetivamente renderizado. O Android não foi alterado.

[CI](https://github.com/jssantogit/Aria/actions/runs/53195463867) · [Arquivos](https://github.com/jssantogit/Aria/actions/runs/53195463867/artifacts/18424091507)

![Quatro composições por coleção](variantes.jpg)
