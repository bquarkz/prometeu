# PLAN-22 — Completion PBS no editor

## Estado e objetivo

**Implementação integrada e validada no macOS.** O completion usa o núcleo de inteligência do Studio e PBS como primeiro frontend, com os mecanismos estudados no [FINDINGS-30](FINDINGS-30.md). A capacidade é opcional por linguagem e independente de JavaFX e do LSP antigo.

Os testes de frontend PBS, inteligência, contexto e interface passaram, incluindo visibilidade, imports incompletos, reexports, cancelamento, offsets e preservação de sugestões provisórias. Um fonte ativo sintaticamente incompleto permite sugestões confirmadas de arquivos irmãos, com resultado parcial. Um teste com barreira valida a comparação concorrente das revisões: ele passa com a proteção de geração e falha quando essa proteção é removida temporariamente; a proteção foi restaurada.

Os cenários Spock gráficos passaram juntos no macOS, com a janela efetivamente ativada e eventos de teclado sintéticos: digitação, lista provisória, aceitação por Enter/Tab e undo, além de quatro cenários controlados de espera, cancelamento e expiração. Durante a investigação confirmou-se uma captura inicial temporariamente indisponível que descartava o pedido explícito em silêncio; agora o pedido pode aguardar nova geração e informa indisponibilidade persistente. Não foram executados testes gráficos em Windows ou Linux.

## Comportamentos acordados

1. Oferecer sugestões automaticamente durante a digitação e por atalho explícito; cobrir palavras, símbolos visíveis e membros, imports e declarações do CORE/SDK. Referências a assets ficam fora do alcance inicial.
2. Sugerir símbolos disponíveis no escopo, respeitando os imports. Não sugerir símbolos ainda não importados como se estivessem visíveis; autoimport fica para etapa posterior.
3. Durante recálculo, manter provisoriamente apenas sugestões que ainda possam ser associadas com segurança ao contexto e ao prefixo atual, atualizando a lista ao chegar resultado novo. Visualização provisória não autoriza aplicar uma edição cuja validade não possa ser comprovada.
4. Ao aceitar no meio de um identificador, Enter preserva o texto à direita do caret; Tab substitui o identificador inteiro. Para funções e métodos, inserir nome e parênteses, posicionando o caret para preencher argumentos quando necessário. Evitar duplicar parênteses já existentes.
5. Se uma dependência ou parte do SDK estiver indisponível, mostrar as sugestões confirmadas e avisar discretamente que a análise está incompleta. Não tratar análise parcial como certeza de inexistência.
6. Enquanto a IA controla o projeto, desabilitar completion e cancelar sugestões em andamento até a devolução do controle.

## Contratos e implementação

- Acrescentar ao `prometeu-studio-language-intelligence` uma capacidade opcional de completion descoberta por `LanguageProvider`. Definir tipos públicos independentes de PBS e JavaFX, incluindo pedido, contexto, intervalo de prefixo/substituição, acionamento e resposta. Distinguir resultados completos, parciais, indisponibilidade, cancelamento e falha; lista vazia bem-sucedida não representa erro. Linguagens sem capacidade não precisam implementá-la.
- Capturar uma visão coerente usando documento em memória e fontes do projeto, VFS e CORE/SDK, com disponibilidade, identidade e revisão verificáveis. Preservar a distinção entre resultado calculado e resultado ainda aplicável. Trabalhar fora da thread JavaFX; evitar leitura de disco e espera prolongada na UI. Cancelar cooperativamente pedidos substituídos e rejeitar respostas tardias, mesmo quando o fornecedor não responde ao cancelamento.
- Fazer a validade cobrir sessão, aba, controle da IA, documento, posição/seleção e dependências da captura. Mudança externa ou de outra aba, troca de SDK, fechamento, degradação do watcher e mudança de identidade devem invalidar resultados cuja segurança não possa ser comprovada. A atualização visual provisória escolhida não pode contornar essa verificação ao aceitar.
- Adaptar o frontend PBS a partir do parser, lexer, regras de resolução e `PbsSourceBindings` compartilhados com o compilador. Auditar o serviço editorial anterior antes de reuso: demonstrar escopo, visibilidade, aliases, imports e reexports para locais, membros e fontes instaladas. Passar verificação cooperativa de cancelamento pelos trabalhos longos. Corrigir o núcleo compartilhado quando necessário; não acrescentar uma segunda gramática, resolvedor alternativo por nome, nomes especiais ou fallback para LSP.
- Tratar código incompleto com os mecanismos do parser PBS onde forem suficientes. Usar exemplos reais e testes para decidir se algum contexto isolado com texto sintético é necessário; se for, nunca alterar o documento da pessoa durante análise e manter mapeamento confiável. O uso de cópia com identificador fictício no IntelliJ é referência, não uma exigência de reproduzir PSI.
- Definir e validar as coordenadas: parser e candidatos existentes trabalham em bytes UTF-8; UI/documento usam offsets UTF-16. Converter sobre o texto exato capturado, rejeitar offsets fora do texto ou dentro de sequência UTF-8/par substituto; cobrir caracteres suplementares, acentos, BOM e normalização de linhas. O item deve separar apresentação, identidade, texto a inserir, intervalo de substituição e posição final do caret; não inventar capacidades de edição múltipla que não estejam aprovadas.
- Integrar a lista ao editor sem spinner bloqueante: apresentação acessível próxima ao caret, navegação e aceitação por teclado e mouse, Escape e fechamento em mudança de foco conforme a interação escolhida. Reaproveitar `CodeCompletion` somente onde satisfizer os contratos novos; remover conexões editoriais antigas substituídas e código temporário, sem remover consumidores que ainda sejam efetivamente necessários. Não manter `ProjectLanguageService.completeEditor` como fallback silencioso para a nova capacidade.
- Aplicar a aceitação sobre a revisão validada como uma operação de edição que possa ser desfeita de forma coerente. Se depender de import automático, especificar e validar a operação composta antes de implementá-la; não adicionar import por aproximação nem alterar outras fontes sem contrato explícito. Definir tratamento de conflito quando a captura deixar de ser válida antes da aplicação.

## Sequência

1. Inventariar casos PBS reais de código completo/incompleto, visibilidade e escopo, comparando o serviço editorial atual ao compilador.
2. Definir contratos opcionais de linguagem, resultado, validade e coordenadas; determinar quais garantias a visão compartilhada já fornece e quais precisam de extensão.
3. Implementar a adaptação PBS e corrigir parser/resolução compartilhados onde os testes demonstrarem necessidade, com cancelamento e análise parcial explícita.
4. Integrar apresentação e aplicação à aba Code, conforme os comportamentos aprovados, e remover pontes substituídas e sondas temporárias.
5. Executar os testes pertinentes, validar o fluxo gráfico no sistema disponível e registrar limitações efetivamente observadas.

## Validação

Priorizar testes unitários de prefixo, escopo, palavras, membros e visibilidade, imports/aliases/reexports, arquivos abertos não salvos e fechados, CORE/SDK, fontes incompletas e comentários/strings. Conferir sugestões contra os mesmos bindings e regras do compilador, incluindo símbolos não importados e privados. Cobrir idiomas sem capacidade, contexto parcial, falha e cancelamento.

Usar barreiras determinísticas para digitação durante cálculo, respostas fora de ordem, edição da origem e dependência, mudança externa, atualização de SDK, fechamento e controle/devolução da IA; nenhum resultado obsoleto pode ser aplicado. Testar UTF-8/UTF-16, seleção no meio do identificador, parênteses e undo conforme decidido. Exercitar a lista e uma aceitação representativa em poucos cenários Spock em `integration-tests`, sem depender de Docker; distinguir eventos sintéticos de gestos nativos e relatar plataformas realmente testadas.

Antes de concluir a implementação futura, executar as suítes pertinentes e `make -C tooling format` / `make -C tooling format-check`. Não executar benchmarks. Remover sondas e testes temporários.

## Critérios de conclusão

- A capacidade funciona para os contextos aprovados sem LSP.
- A lista permanece responsiva durante edição e somente aplica substituições válidas sobre uma visão coerente, com tratamento explícito de análise parcial.
- Aceitação, posição do caret e undo seguem os comportamentos escolhidos; tipos/nomes sem import não são tratados como implicitamente visíveis.
- Testes necessários e formatação passam; pontes substituídas e sondas temporárias são removidas e limitações registradas.
