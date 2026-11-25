# AirTouch 3.0

Controle o **celular** ou o **computador** inteiro com o **dedo indicador**, pela câmera.

| Pasta | O que é |
|---|---|
| `AirTouch.apk` | App pronto para instalar no Android (8.0 ou mais novo) |
| `pc/` | Programa para o computador (Windows, Mac ou Linux) |
| `android/` | Código do app Android |

## Gestos

Levante o indicador com a **palma virada para a câmera**. Cada gesto faz uma coisa só.

| Gesto | Celular | PC |
|---|---|---|
| Mexer o indicador | mexe o cursor (como um mouse) | mexe o mouse |
| Fechar o indicador | o cursor para (reposicione a mão) | o mouse para |
| Abrir o polegar e fechar de novo | toque | clique |
| Pinça (polegar na ponta do indicador), segurando | toque longo | clique direito |
| Pinça e mover | arrastar | arrastar |
| Indicador + dedo do meio, subindo/descendo | rolar | rolar |
| Punho fechado, parado | voltar | voltar (Alt+←) |
| Mão aberta, parada | tela inicial | área de trabalho |
| Três dedos, parado | apps recentes | janelas abertas |
| Indicador + mindinho, parado | notificações | notificações |

O cursor anda o quanto o dedo anda: devagar é preciso, rápido vai longe. Não importa em que parte da câmera a mão está.

## Celular

1. Instale o `AirTouch.apk`. Se já tinha a versão antiga e der erro na instalação, desinstale a antiga antes.
2. Abra o app e siga os passos: câmera → controle do celular (acessibilidade) → baixar a inteligência.
3. Escolha **Este celular** e toque em **LIGAR**.

**Poco / Xiaomi / Redmi:** faça o passo "Importante no Poco / Xiaomi" do app (início automático, bateria sem restrições e cadeado nos recentes). Sem isso, o sistema fecha o AirTouch.

Se aparecer **"O controle travou"**: nos ajustes de acessibilidade, desligue e ligue o AirTouch de novo.
Se o app fechar sozinho, ele mostra **"Copiar erro"** na próxima vez que você abrir. Mande esse texto para análise.

## Computador

1. Instale o **Python 3.11 ou 3.12** (https://www.python.org/downloads/). No Windows, marque **"Add python.exe to PATH"**.
2. Abra a pasta `pc`:
   - **Windows:** clique duas vezes em `Abrir AirTouch PC.bat`
   - **Mac/Linux:** no Terminal, rode `bash abrir-airtouch-pc.sh`
   A primeira vez demora alguns minutos (instala as peças).
3. No programa, escolha uma das opções:
   - **Ligar com a webcam**: usa a câmera do computador.
   - **Usar o celular como câmera**: aparece um endereço e um código. No app do celular, escolha
     **Um computador (PC)**, toque em **Procurar PC na rede** (ou digite o endereço), digite o código e toque em **LIGAR**.
     O celular e o PC precisam estar no mesmo Wi-Fi.

No Mac, permita o programa do Terminal/Python em *Ajustes > Privacidade > Acessibilidade* e *Câmera*.
Pausar a qualquer momento: **Ctrl + Alt + P**.

Dica: deixe a câmera parada, com a mão bem iluminada, a uns 30 a 60 cm.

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
