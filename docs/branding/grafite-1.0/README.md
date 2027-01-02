# Aria Grafite 1.0 — aprovado em 02/01/2027

Grafite acetinado como identidade principal, Porcelana como alternativa. Símbolo autoral arredondado com travessão ondulado; assinatura com SF Pro Display Semibold e compensação óptica. Os SVG de assinatura já contêm contornos, não fontes.

- Área visível de referência 72 dp, camada adaptativa 108 dp: altura do símbolo 43,2 dp (60%); largura aproximada 46,9 dp. Centro óptico (54; 53,712); silhueta também usada na camada monocromática e nos ícones de notificação/UI.
- Fundo radial grafite (#292929 → #101010); porcelana (#FFFFFF → #EDEDED). Marca nativa sólida de alto contraste para leitura em tamanhos pequenos. Porcelana reaproveita o alias LauncherGlassLight; todos os 13 aliases e escolhas persistidas continuam disponíveis, com geometria e contraste atualizados. As cores de destaque âmbar da interface não mudam.
- Ícones finais de referência: prévia de 24/48/72/112 px e máscara circular; não equivale a captura física. A forma da face do ícone instalado é determinada pelo launcher Android. O vetor de fundo cobre toda a camada e o símbolo fica separado na camada foreground. As assinaturas vetoriais também estão disponíveis como assets do app para superfícies que usam o wordmark. SVG histórico Notation 2.1 preservado apenas como referência.
- Teste de regressão: `python3 scripts/verify-aria-android-identity.py`. CI Android compila e exercita o app; validação visual física no S23 permanece necessária.
