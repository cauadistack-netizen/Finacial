# AirTouch 12.0

Controle o **celular** ou o **computador** como uma **tela de toque no ar**, com o dedo indicador.

| Pasta | O que é |
|---|---|
| `AirTouch.apk` | App pronto para instalar no Android (8.0 ou mais novo) |
| `pc/` | Código do programa do PC (o `AirTouch.exe` fica em Releases) |
| `android/` | Código do app Android |

## Estabilizador de tremor (ligado por padrão)

Feito para quem tem **tremor essencial** (ou qualquer tremor):

- **Mede o tremor sozinho, o tempo todo,** sem precisar calibrar. Ele separa a vibração rápida (4 a 12 vaivéns por segundo) do movimento que você quer fazer.
- **Zona macia:** tremidas pequenas quase não mexem o cursor, e movimentos de verdade passam na hora. O cursor nunca "gruda e pula".
- **Toques:** a pinça encosta em 2 quadros (uma apertadinha rápida já conta). Para soltar, o app usa a mediana de 5 quadros, então a mão vibrando não solta sem querer.
- **O toque cai na média** de onde o cursor estava um pouco antes, não num ponto só.
- **Tolerância para arrastar** cresce com o tamanho do seu tremor. Segurar parado vira toque longo, não arrasto.
- **Itens do menu maiores.**
- Liga e desliga nos ajustes, no celular e no PC.

Num teste com tremor simulado (6 vaivéns por segundo, na mão e no dedo), o cursor ficou totalmente parado com o estabilizador. Toques, toque longo e arrastar continuaram funcionando.

## Controle remoto (opção nos ajustes)

Igual à ideia do Spatial Touch: **poucos gestos grandes, sem mirar nada**, de até uns 2 metros. Feito para vídeos e redes sociais (Reels, TikTok, Shorts, YouTube).

| Gesto | Ação |
|---|---|
| ✋ Mão rápido para **cima** | próximo vídeo / rolar |
| ✋ Mão rápido para **baixo** | anterior |
| ✋ Mão rápido para a **esquerda** | voltar |
| ✋ Mão rápido para a **direita** | avançar 10 s |
| 🤏 **Pinça** rápida (polegar na ponta do indicador) | pausar / continuar |
| 🤏🤏 **Pinça dupla** | curtir ❤ |
| 🤏 **Pinça segurando** e subir/descer a mão | volume |

Os movimentos são medidos em "tamanhos de mão", então valem igual de perto e de longe. Mão parada, andando devagar ou um "pulo" da leitura da IA não disparam nada. Os limites foram ajustados com gravações reais da IA.

Para mexer em tudo com um cursor, ligue o **Modo cursor** nos ajustes. Ele está descrito abaixo.

## Modo cursor (tela de toque no ar)

- ☝️ **Aponte com o indicador:** o cursor fica na ponta do dedo.
- 🤏 **Pinça** (encostar o polegar na ponta do indicador):
  - **apertadinha** = toque / clique
  - **apertar e segurar parado** = toque longo / clique direito
  - **apertar e mover a mão** = arrastar / rolar (a tela anda quase o dobro da mão)
  - no celular: segurar e depois mover = toque longo e arrastar, por exemplo para mover um ícone
- **Juntar os dedos não tira o cursor do lugar.** O cursor fica preso na junta da base do indicador mais a distância até a ponta, medida com os dedos abertos.
- **Funciona em qualquer ângulo:** a pinça é medida na imagem, em relação ao tamanho da palma. O polegar precisa estar na **ponta** do indicador e longe da base dele, por isso o punho não conta. Em fotos reais (sinal de "OK" girado em 8 direções, inclinado, de lado e de longe), a pinça foi reconhecida em 22 de 22 casos, e nenhuma das 76 outras poses (punho, apontando, V, joinha, mão relaxada) foi confundida com ela. O anel do cursor enche conforme os dedos se aproximam.
- Prefere tocar dobrando o dedo? Desligue a pinça nos ajustes.
- ⚡ **Dedo rápido para cima = próximo** (feed, reels). **Rápido para baixo = anterior.**

**Navegação igual à do seu celular (gestos do HyperOS):** faça a pinça **na borda** e deslize. A borda acende em verde quando o cursor chega nela.

| No ar | Celular | PC |
|---|---|---|
| De baixo para cima | Início | Área de trabalho |
| De baixo para cima e segurar | Apps recentes | Todas as janelas |
| Na borda de baixo, para o lado | Trocar de app | Trocar de janela (Alt+Tab) |
| Da esquerda (ou direita) para dentro | Voltar | Voltar (só pela esquerda) |
| De cima para baixo, lado esquerdo | Notificações | Notificações |
| De cima para baixo, lado direito | Central de controle | Central de ações |

Tocar na borda **sem deslizar** é um toque normal (serve para botões perto da borda). No PC, para rolar, use os botões ▲ ▼ na direita (segure).

## Celular

1. Instale o `AirTouch.apk`. Se já tinha a versão antiga e der erro na instalação, desinstale a antiga antes.
2. Abra o app e siga os passos: câmera → controle do celular (acessibilidade) → baixar a inteligência.
3. Escolha **Este celular** e toque em **LIGAR**.

**Poco / Xiaomi / Redmi:** faça o passo "Importante no Poco / Xiaomi" do app (início automático, bateria sem restrições e cadeado nos recentes). Sem isso, o sistema fecha o AirTouch.

Se aparecer **"O controle travou"**: nos ajustes de acessibilidade, desligue e ligue o AirTouch de novo.
Se o app fechar sozinho, ele mostra **"Copiar erro"** na próxima vez que você abrir. Mande esse texto para análise.

## Computador (Windows)

**Não precisa instalar nada.**

1. No GitHub do repositório, abra **Releases → "AirTouch PC para Windows"** e baixe o **`AirTouch.exe`**.
2. Clique duas vezes. Na primeira vez, se aparecer "O Windows protegeu o computador", clique em **Mais informações → Executar assim mesmo**. O programa não tem a assinatura paga da Microsoft.
3. Escolha uma das opções:
   - **Ligar com a webcam**: usa a câmera do computador.
   - **Usar o celular como câmera**: aparece um endereço e um código. No app do celular, escolha **Um computador (PC)**, toque em **Procurar PC na rede** (ou digite o endereço), digite o código e toque em **LIGAR**. O celular e o PC precisam estar no mesmo Wi-Fi.

O `.exe` é montado sozinho pelo GitHub (`.github/workflows/airtouch-pc-windows.yml`) toda vez que o programa do PC muda. Antes de publicar, ele faz um autoteste no próprio Windows.

Pausar a qualquer momento: **Ctrl + Alt + P**. Se o programa fechar por erro, o motivo fica em `C:\Users\<você>\.airtouch\erro.txt`.

## O que mudou na 12.0

- **Novo jeito de tocar (padrão): APROXIMAR a mão da câmera.** Chegar perto rapidinho (uns 3 a 5 cm) = encostar; afastar = soltar.
  - aproximar e afastar = toque · aproximar e ficar parado = toque longo · aproximar e mover = arrastar/rolar
  - chegar perto **devagar** não toca (o app compara com o tamanho da mão de meio segundo antes)
  - o cursor não escorrega quando a mão chega perto: o app desfaz o efeito da perspectiva
  - a pinça e dobrar o dedo continuam como opção em Ajustes → "Como tocar"
- **Menu em roda: um "L" em cada mão** (indicador para cima, polegar para o lado, outros dedos fechados), parado meio segundo. Abre e fecha. A mão aberta não abre mais o menu (para não repetir função).
- Igual no PC.

## O que mudou na 11.5

- **Pinça com os outros dedos fechados agora toca.** Antes, o app achava que era um punho e recusava. Agora ele usa a medida 3D da IA: no punho, a ponta do indicador encosta na palma (1,7 a 2,0 cm da base do dedo); na pinça ela fica longe (4 a 7 cm), seja qual for a posição dos outros dedos. Punho e joinha continuam sem tocar.
- **O app diz por que a pinça não contou:** "JUNTE MAIS O POLEGAR NA PONTA" ou "PARECE PUNHO: ABRA UM POUCO O INDICADOR".

## O que mudou na 11.4

- **Altura da mão ajustável (Ajustes → "Altura da mão"):** a área da câmera que vira a tela agora fica **mais baixa por padrão**, para quem trabalha sentado e com o braço apoiado. Arraste para a direita para baixar mais e para a esquerda para voltar a usar com a mão alta. Também no PC.

## O que mudou na 11.3

- **Gasta bem menos bateria:**
  - sem mão na frente da câmera por 3 s, a IA passa a olhar só ~4 vezes por segundo (antes era o tempo todo). Quando a mão aparece, volta ao normal em menos de 0,3 s;
  - com a **tela apagada** ou **pausado**, a câmera desliga de vez e liga sozinha quando você volta;
  - o desenho na tela não fica mais se redesenhando sem parar (antes era 90 a 120 vezes por segundo, mesmo sem nada mudar).

## O que mudou na 11.2

- **Cursor sem travar nem teleportar:** o estabilizador antigo segurava o cursor e depois pulava. O novo usa uma zona macia. No teste com tremor, o cursor ficou 3× mais perto da mão (atraso de 0,097 para 0,033 da tela).
- **Leitura errada da IA ignorada:** se um único quadro marcar a mão longe, ele é descartado. Se o quadro seguinte confirmar, o cursor vai.
- **Pinça sem salto** ao abrir os dedos depois de tocar.
- **Toque com pinça reconhece bem mais rápido** (antes, com o modo tremor, precisava segurar ~0,3 s) e aceita pinças um pouco mais abertas. Punho fechado continua não tocando.

## O que mudou na 11.1

- Corrigido: a pinça não funcionava. A medida 3D da IA erra quando os dedos se encostam: numa pinça real ela marcava de 3,3 a 6 cm, e eu exigia menos de 2,5 cm.
- Agora a pinça é medida na imagem, em relação à palma. Funciona em qualquer ângulo, testado em fotos reais (22 de 22 pinças reconhecidas e 0 de 76 outras poses confundidas).

## O que mudou na 11.0

- A pinça é o jeito padrão de tocar: apertadinha = toque, apertar e mover = arrastar.
- Ela é medida em 3D (centímetros reais entre o polegar e a ponta do indicador).
- Juntar os dedos não tira mais o cursor do lugar.
- Funciona junto com o estabilizador de tremor.

## O que mudou na 10.3

- Corrigido: arrastar abria o item que estava embaixo. No plano B, as deslizadas muito curtas eram entendidas pelo Android como toque. Agora cada uma é bem maior que o limite de toque do próprio celular. Um teste com o serviço real do Android, num simulador, confere isso.

## O que mudou na 10.2

- Arrastar e rolar em tempo real:
  - Se o sistema do celular cancelar o "dedo contínuo" (alguns, como o HyperOS, fazem isso), o app troca na hora para pequenas deslizadas seguidas, 20 por segundo, acompanhando a mão.
  - Enquanto arrasta, a tela segue a mão por um filtro rápido, sem o atraso do estabilizador de tremor.
  - Saiu a "linha" (elástico): agora aparece só o ponto onde o dedo está encostado.

## O que mudou na 10.1

- Estabilizador de tremor (tremor essencial), ligado por padrão no celular e no PC.
- O modo cursor, com todas as opções, voltou a ser o principal. O controle remoto fica nos ajustes.

## O que mudou na 10.0

- Novo modo **controle remoto** no estilo do Spatial Touch, agora o padrão no celular: gestos grandes de mão, cada um com uma ação pronta.
- Calibrado com gravações reais da IA de mão:
  - deslize rápido ≈ 1,5 "mão" em 0,3 s;
  - mão parada ≈ 0,02;
  - andando devagar ≈ 0,12;
  - o limite ficou em 0,9.
- O modo cursor continua disponível nos ajustes.

## O que mudou na 9.2

- O toque agora usa o ângulo real do dedo em 3D, e não o tamanho do dedo na imagem. Isso acaba com:
  - os toques sem parar;
  - o "ficar pressionado" depois de arrastar;
  - o toque falso ao abaixar ou inclinar a mão.
- Fechar a mão em punho não dispara mais o "deslize rápido".
- Testado com fotos reais pela IA:
  - girar e abaixar a mão por 6 segundos: nenhum toque (dobra medida de 9° a 38°; o toque começa em 55°);
  - apontando → punho → apontando: nenhuma ação.

## O que mudou na 9.1

- Toque longo e arrastar não se confundem mais:
  - No celular, o dedo virtual fica encostado, e o Android decide igual a uma tela de verdade. A tremida da mão não mexe o dedo, e segurar e depois arrastar funciona.
  - No PC, a área de tolerância ficou maior e precisa ser ultrapassada de verdade.

## O que mudou na 9.0

- Saiu o "L" com o polegar. O toque agora é dobrar o indicador, como tocar numa tela, sem o cursor sair do lugar. A pinça fica como opção.
- A mão holográfica ficou do tamanho de um cursor, presa nele.

## O que mudou na 8.2

- O PC não precisa mais de Python: agora é um único `AirTouch.exe`, com a inteligência da mão já dentro dele.

## O que mudou na 8.1

- Arrastar mais firme:
  - Se a câmera perde a mão por um instante (movimento rápido), o arrasto continua.
  - Uma tremida na leitura do polegar não solta mais.
  - A tela anda quase o dobro do que a mão anda (no PC, 1,3×).
- Menos movimento para mais resultado: a "tela no ar" agora ocupa 40% da câmera (antes 60%).
- Menus em roda com submenus no celular (Apps, Mídia, Sistema), abrindo com animação.
- Visual: rastro de cometa no cursor e "elástico" mostrando o arrasto.
- Corrigido: terminar um zoom às vezes dava um toque a mais.

## O que mudou na 8.0

- Menu de comandos prontos com a mão aberta (abrir apps, curtir, tocar/pausar, volume, print).
- Duas mãos: zoom. No PC, teclado holográfico.
- Visual sci-fi: mão holográfica, mira, bordas acesas, menu em roda e vibração no toque.
- O desenho da tela foi testado em imagens geradas (sem precisar do celular).

## O que mudou na 7.0

- O toque é com a mão em L: fechar o polegar no indicador toca, e abrir solta. Empurrar o dedo e a pinça saíram.
- Movimentos prontos: dedo rápido para cima ou para baixo rola um item (feed, reels).
- Só toca depois de ver o polegar aberto. Uma mão que aparece já fechada, ou um punho, não toca.

## O que mudou na 6.0

- A navegação é igual à do celular com gestos: deslizar a partir das bordas (início, recentes, trocar de app, voltar, notificações e central de controle). Os botões da lateral saíram do celular.
- A "tela no ar" subiu na câmera: com o dedo na borda de baixo, a mão inteira continua visível para a IA.
- Testado com uma foto real de mão passando pela IA: os 6 gestos de borda e o arrastar funcionaram.

## O que mudou na 5.0

- Funciona como uma tela de toque no ar: o cursor fica na ponta do indicador, e empurrar o dedo para frente é o toque.
- Opção de tocar com a pinça, no lugar de empurrar.
- Testado com uma foto real de mão passando pela IA: empurrar e voltar dá exatamente um toque. Chegar perto devagar e mexer para o lado não tocam.

## O que mudou na 4.0

- Muito mais simples: só mexer a mão e fazer a pinça. Os gestos de punho, V, três dedos, chifrinho e o polegar "arminha" saíram.
- Voltar, início, recentes e notificações (no PC: rolar, voltar, área de trabalho e janelas) viraram botões na lateral da tela.
- O cursor segue a palma: juntar os dedos não tira o cursor do lugar.

## O que mudou na 3.0

- Os olhos foram removidos. Agora tudo é com o dedo indicador, e o download da inteligência caiu de 25 MB para 8 MB.
- Corrigido: movimentos lentos eram ignorados, e o cursor parecia travado quando você mexia devagar.
- O clique não tira mais o cursor do lugar: é o polegar que mexe, não a ponta do indicador.
- Apontar com o polegar encostado (o jeito normal) não clica sem querer, nem fechar a mão.
- Rolagem com dois dedos, como num touchpad.
- Testado com fotos reais de mãos: apontando, V, punho e mão aberta são reconhecidos certo.

## O que mudou na 2.3

- Nenhuma função repetida: mão e olhos se completam.
  - No modo "mãos e olhos", os olhos levam o cursor e a mão ajusta e faz as ações. Piscar não clica mais nesse modo.
  - A pinça do dedo do meio, que fazia a mesma coisa que arrastar, agora é a rolagem automática.
  - Clicar olhando parado substitui a piscada em vez de existir junto com ela.
  - Só olhos ganhou "voltar" (fechar os olhos por mais tempo).

## O que mudou na 2.2

- A mão funciona como um mouse: o cursor não fica mais preso no canto quando a mão está num canto da imagem da câmera.
- Passo novo no app para Poco/Xiaomi/Redmi, que fecham apps em segundo plano.

## O que mudou na 2.1

- O cursor dos olhos não fica mais preso no fim da tela. Ele usa a direção do rosto junto com os olhos e se recentraliza sozinho se você mudar de posição.
- A rolagem olhando para a borda agora vem desligada (antes rolava sem parar quando o cursor ficava preso embaixo).
- O cursor está bem mais liso: a IA não fica mais entupida de quadros, a imagem é menor, e o cursor desliza entre uma leitura e outra (no celular e no PC). A webcam do PC também não acumula mais quadros atrasados.

## O que mudou na 2.0

- **Controle do PC**, pela webcam ou usando o celular como câmera.
- O cursor segue a palma. Antes ele só andava com o indicador esticado e travava fácil.
- O arrastar é de verdade: o "dedo" fica encostado na tela e segue a mão. Antes ele só deslizava quando você soltava.
- A mão aberta não abre mais os apps recentes sem querer. Os gestos de segurar só valem com a mão parada.
- Fechar a mão não conta mais como toque.
- A calibração dos olhos agora usa 5 pontos (antes era só o centro), e **Recalibrar** funciona, também no modo PC.
- O clique olhando parado vem desligado (antes causava toques sem querer). A piscada normal não clica.
- O app avisa quando o serviço de acessibilidade travou. Antes ele mostrava "ligado" e não fazia nada.
- Botão de pausar no app e na notificação.
- O app funciona com o celular deitado.
- Novos ajustes: alcance da mão e modo rápido (GPU).

## Compilar

- Android: `cd android && ./gradlew assembleDebug` (precisa do Android SDK). Testes: `./gradlew testDebugUnitTest`
- Testes do PC: `cd pc && python test_engine.py`
