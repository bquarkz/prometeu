# PLAN-21 — Ir para declaração no editor PBS

## Objetivo e estado

**Implementação integrada; limitações de validação abaixo.** A navegação para declaração usa o novo núcleo de inteligência do Studio, com PBS como primeiro frontend e [FINDINGS-29](FINDINGS-29.md) como base de engenharia. A consulta usa o documento em memória e uma visão de fontes do projeto e do CORE/SDK, sem reintroduzir o LSP no build ou no runtime.

No macOS, o Spock gráfico cobre atalho em fonte local com buffer não salvo, abertura de fonte CORE real, escolha de alias e bloqueio durante controle da IA. Também cobre a navegação por evento JavaFX sintético com Cmd+clique até uma fonte SDK real, conferindo identidade apresentada, conteúdo, posição do caret e modo somente leitura; cliques secundários e na margem não são consumidos pelo filtro de navegação. O clique nativo pelo Robot não foi validado: a janela de teste não obteve foco do sistema. Não foram executados testes gráficos em Linux ou Windows.

Durante a investigação da falha intermitente na abertura do CORE, confirmou-se que a gravação do estado privado em `.studio/` invalidava indevidamente a visão de análise, mesmo sem alteração dos fontes. A projeção de análise agora ignora essa árvore na raiz, mantendo a observação de fontes, SDK e assets; uma revisão de saúde do VFS também detecta perda e recuperação do watcher entre leituras. O teste gráfico abriu o CORE sem repetição automática. A execução que falhou anteriormente não registrou qual verificação rejeitou a navegação, portanto não é possível afirmar que essa era a única causa da intermitência. Resultados obsoletos continuam rejeitados. Chamadas cujo overload não puder ser confirmado pelo contexto semântico disponível permanecem sem destino confirmado.

O Studio mantém uma linguagem por projeto e uma única aba por fonte. A nova capacidade deve ser opcional por linguagem. Esta fatia não implementa busca de referências, completion, rename, correções automáticas ou navegação de fontes geradas/assets cuja origem ainda não possa ser identificada com segurança.

## Comportamento acordado

1. Oferecer a ação por atalho de teclado e por Ctrl+clique ou Cmd+clique conforme a plataforma, sobre o texto do símbolo. Conferir os atalhos já usados pelo Studio e os keymaps da plataforma; definir e testar um padrão sem conflito, sem presumir que o tratamento atual de `isControlDown` cobre Cmd no macOS.
2. Com um único destino confirmado, abrir ou selecionar a aba existente e posicionar o caret na declaração. Para múltiplos destinos válidos, mostrar uma lista identificando símbolo, origem, arquivo e posição; funcionar tanto com mouse quanto com teclado. Ao acionar sobre um alias importado, oferecer **o item de import e a declaração original**, desde que ambos possam ser identificados com segurança, sem duplicar opções que representem o mesmo local. Um alias ou destino não resolvido não é apresentado como confirmado.
3. Na própria declaração, informar que a pessoa já está nela. Para um tipo primitivo sem arquivo de origem, informar que é primitivo e não possui arquivo de declaração. Para símbolo sem resolução, fonte ausente, capacidade não implementada e falha de análise, oferecer mensagens distintas; uma visão parcial não deve afirmar que um símbolo definitivamente não existe.
4. Incluir histórico de navegação para voltar e avançar, restaurando fonte, caret, seleção e posição de visualização quando ainda forem válidos. Reutilizar a aba existente, inclusive se o documento tiver alterações não salvas. Entradas invalidadas ou fontes removidas devem ser tratadas explicitamente; não navegar para offsets antigos por aproximação silenciosa.
5. Enquanto a IA controla o projeto, desabilitar a navegação pela pessoa. Uma consulta ou escolha em andamento é cancelada quando o controle muda; não abrir o destino depois disso. Ao receber novamente o controle, a ação volta a ficar disponível sobre o estado atual.
6. Se a origem, o destino ou uma dependência necessária mudar durante resolução, escolha ou abertura, não usar o resultado anterior: avisar que o destino mudou e solicitar nova tentativa. Validar também fechamento de aba/projeto, substituição de identidade e troca de SDK. A pessoa decide tentar novamente; não iniciar uma segunda navegação automaticamente.

## Contratos e implementação

### Capacidade de linguagem

Adicionar a `prometeu-studio-language-intelligence` uma capacidade tipada e opcional de declaração, descoberta pelo `LanguageProvider`, independente de JavaFX. O pedido identifica sessão, provedor/linguagem, identidade e revisão da origem, texto imutável, posição UTF-16 e visão de fontes efetivamente consumida. A resposta distingue ao menos destino(s) confirmado(s), declaração atual, primitivo sem origem, nenhum resultado confirmado, análise parcial/indisponível, cancelamento e falha. Não representar indisponibilidade como lista vazia bem-sucedida.

Cada destino deve carregar sua categoria e apresentação, origem e identidade de abertura, revisão/identidade observada, intervalo e dados suficientes para validar a versão analisada. Diferenciar o item local de import da declaração original e conservar alvos distintos de sobrecargas. A resposta é vinculada à captura; não carregar objetos mutáveis de parser ou depender da classe de UI antiga. Posições para UI são offsets UTF-16 validados; spans PBS em bytes UTF-8 são convertidos com o texto exato da mesma fonte e revisão, rejeitando limites inválidos ou meio de par substituto. Tratar explicitamente BOM e normalização de linhas no mapeamento do texto exibido.

Prover a capacidade PBS a partir dos componentes compartilhados com o compilador: parser, tabela de módulos/exports, `PbsSourceBindings` e resolvedor editorial. Não criar outra gramática, segundo resolvedor por nome nem recorrer ao LSP. Revisar a implementação anterior de `definition` antes de reutilizá-la: ela não deve autorizar um nome transitivo sem import, confundir alias/declaração, selecionar sobrecarga por coincidência ou permitir membro privado de outra origem. Gerados e aliases devem apontar apenas para origens confirmadas; quando a origem física ou a identidade não estiver disponível, retornar estado apropriado.

### Visão e ciclo de vida

Evoluir ou extrair a visão de projeto já usada pelo highlight/diagnósticos, sem criar segunda autoridade de conteúdo. A visão contém buffers abertos não salvos, arquivos fechados do VFS, coordenadas e disponibilidade das famílias CORE/SDK. Ela deve fornecer identidade e solicitação de abertura de cada fonte, não apenas seu `Path`: em particular, `.highlight-installed` é caminho sintético de análise, não destino físico. Fontes instaladas abrem pelo mecanismo de origem do SDK/CORE em modo somente leitura e acompanham substituição ou indisponibilidade conforme o documento existente.

Capturar, resolver e converter fora da thread JavaFX; permitir cancelamento cooperativo e descartar resultados ultrapassados. Antes de mostrar uma escolha, ao selecioná-la e antes de abrir/posicionar, validar sessão, controle da IA, aba e revisão da origem, identidade e revisão do destino e dependências/SDK consumidos. A validação na JavaFX não deve esperar leitura de disco ou locks prolongados. Se uma origem não puder ser verificada, não presumir validade. Usar notificações do VFS/documento para invalidar consultas e evitar promessa de observar cada escrita intermediária agrupada pelo watcher.

### Apresentação e histórico

Conectar a ação da aba Code à capacidade nova. O controle recebe offset do clique/caret e apresenta destinos ou estados, sem conter regras PBS. Mostrar a lista perto do caret na invocação por teclado e perto do ponto acionado quando aplicável; permitir foco, seleção, confirmação e cancelamento pelo teclado e leitor de tela. Não capturar clique fora de texto, seleção ou menus de forma indevida. Não criar spinner que bloqueie a edição.

Investigar e reaproveitar as partes de [CodeNavigation](../../studio/prometeu-studio-ui-javafx/src/main/java/p/studio/ui/javafx/code/CodeNavigation.java) que realmente satisfaçam essas garantias; substituir as demais. Remover ligações editoriais antigas que forem substituídas e sondas temporárias, mantendo somente código antigo ainda necessário a outros consumidores explicitamente identificados. Não conservar ponte para `ProjectLanguageService.ReadOnlyView` como fallback da nova navegação.

O histórico pertence à sessão de navegação do workspace, não ao frontend. Registrar a origem apenas após uma navegação bem-sucedida; não registrar falhas, cancelamentos ou escolha abandonada. Voltar/avançar também verifica identidade e disponibilidade, respeita o bloqueio durante a IA e não perde dados de rascunho. Testar reabertura e invalidação; não prometer persistência do histórico entre encerramentos nesta fatia.

## Sequência

1. Inventariar casos reais do resolvedor PBS e do antigo serviço: tipos, parâmetros, locais e campos; métodos e sobrecargas; import, alias e reexport; arquivos irmãos; CORE/SDK; e declaração sob o próprio cursor. Registrar diferenças entre identidade sintática e declaração efetiva, inclusive nomes não importados após a mudança recente no compilador.
2. Definir o contrato de capacidade, resultados, identidade de origem e conversão de coordenadas; acrescentar à captura compartilhada os metadados de abertura/versão que faltarem, com a mesma invalidação de documentos, VFS e SDK.
3. Adaptar o frontend PBS para resolver sobre a visão capturada e os bindings atuais, com cancelamento e estados de análise parcial. Corrigir o núcleo compartilhado quando necessário; não introduzir solução especial por grafia de símbolo.
4. Ligar teclado, Ctrl/Cmd+clique, seletor, abertura em aba única e histórico à capacidade; bloquear durante controle da IA e invalidar em todos os pontos descritos. Remover pontes substituídas e sondas.
5. Validar os cenários abaixo, corrigir falhas e registrar resultados, plataformas e limitações concretas antes de declarar o plano concluído.

## Validação

Priorizar testes unitários determinísticos para resolução local e entre arquivos, declaração/uso de parâmetros e campos, overloads, aliases e reexports; nome não importado, privado, ambíguo ou ausente; primitivos; fonte incompleta; CORE e SDK reais; ausência e recuperação de família instalada; e outros frontends sem capacidade. Verificar spans de UTF-8 para UTF-16 com acentos, caracteres suplementares, BOM e CRLF, sem aceitar posições inválidas. Comparar identidade e regras com o compilador nos mesmos snapshots.

Usar barreiras controladas para edição local, alteração de dependência aberta ou fechada, substituição de SDK, fechamento, exclusão/recriação e mudança de identidade durante resolução, escolha ou abertura; resultado antigo nunca navega. Testar controle e devolução da IA, preservação de rascunho, uma aba por fonte, histórico e seletor por teclado. Confirmar que fontes SDK são abertas com a origem real, não por `.highlight-installed`.

Em `integration-tests`, usar poucos cenários Spock representativos: navegação do projeto a outro arquivo com buffer não salvo; navegação a fonte CORE/SDK real; alias e escolha; e invalidação controlada durante navegação ou controle da IA. Preferir testes unitários para combinações de parser, frontend e apresentação, sem suíte extensa JavaFX/documento nem dependência de Docker. Sondas temporárias devem ser removidas.

Executar os testes pertinentes de frontend, inteligência, documento/contexto e UI, os cenários Spock escolhidos e `make -C tooling format` / `format-check`. Não executar benchmarks. Registrar o sistema e arquitetura realmente exercitados; não afirmar validação em outras plataformas sem executá-la.

## Critérios de conclusão

- Atalho e gesto funcionam na aba Code para referências confirmadas, inclusive fontes de projeto e CORE/SDK, preservando a edição e o rascunho.
- Alias apresenta as duas opções acordadas; múltiplos destinos são selecionáveis por mouse e teclado; primitivos e declaração atual são comunicados conforme combinado.
- Nome não importado, destino ambíguo ou dados indisponíveis não produzem navegação falsa; mudanças, fechamento, substituição do SDK e controle da IA não aplicam resultado obsoleto.
- Voltar/avançar restaura posições válidas; fonte SDK usa sua identidade real e é somente leitura; não há segunda aba para a mesma fonte.
- Testes e formatação passam, as pontes editoriais substituídas e sondas temporárias são removidas e limitações efetivas são registradas.
