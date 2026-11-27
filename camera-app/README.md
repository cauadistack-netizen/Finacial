# Aurora Cam — câmera computacional para Poco M8 5G (e outros Android 10+)

App de câmera nativo (Camera2 API) com **fotografia computacional própria**, no estilo do HDR+ da GCam.
**Não precisa de root**: no Android moderno a Camera2 já vem liberada para apps.

## Modos
| Modo | O que faz |
|---|---|
| **FOTO (HDR+)** | Burst de 2–15 quadros subexpostos → alinhamento por tiles → fusão robusta anti-fantasma → tone mapping local (sombras sobem, céu não estoura) → nitidez com limiar → JPEG |
| **NOITE** | 4–30 quadros longos com ISO baixo. Com o celular apoiado/tripé (giroscópio), usa até 1 s por quadro. Ganho automático + redução de ruído de cor mais forte |
| **RETRATO** | Burst HDR+ como o FOTO + fundo desfocado como lente: IA separa pessoa x fundo, borda refinada pela imagem (cabelo/cachos), desfoque em disco em luz linear sem halo, luzes viram bokeh. Barra ◐ ajusta a "abertura" (f/16 a f/1,4). Ao vivo no preview. |
| **PRO** | ISO, obturador (até o limite do sensor, ex. 30 s), foco manual com *focus peaking*, balanço de branco, EV, histograma, **RAW DNG**, resolução máxima (50 MP se o fabricante liberar) |
| **VÍDEO** | 4K/1440p/1080p, 30/60 fps, HEVC ou H.264 com bitrate alto, estabilização eletrônica + OIS, áudio estéreo 48 kHz |

**Brilho na tela**: barra ☀ nos modos FOTO e NOITE (-2 a +2 EV), lembrada separadamente para cada modo. Toque no valor para voltar ao padrão.
O modo Noite agora vem mais natural (um pouco mais escuro, -0.7 EV); escurecer desliga o clareamento automático.

**Live Photo** (botão ◉ Live no modo FOTO): o app grava continuamente ~1,5 s em baixa resolução e, ao fotografar,
junta 1,5 s antes + 1,5 s depois. Salva como **Motion Photo** (`AUR_….MP.jpg`, padrão Google: JPEG + XMP + MP4 no fim),
que a galeria da Xiaomi e o Google Fotos reproduzem; outros apps veem uma foto normal. O instante da foto é marcado no vídeo.
Com o estabilizador ligado, o clipe é estabilizado (trajetória suavizada + corte de ~9%): no teste, tremor de 20 px/quadro caiu para 1,8 px.

O vídeo da Live é **revelado com o mesmo pipeline da foto**: ~1080p (1440x1080 em 4:3), cada quadro fundido com os vizinhos
alinhados (anti-fantasma igual ao da foto; +4,7 dB de redução de ruído no teste, o máximo teórico para 3 quadros),
tone mapping local, cor e nitidez da foto, brilho uniformizado entre quadros (corrige o "apagão" quando o AE trava para o HDR),
H.264 High até 24 Mbps. Os quadros ficam em memória nativa, então isso não tira memória do HDR da foto.
A foto é salva na hora; o vídeo é revelado em segundo plano (~15–25 s) e anexado ao mesmo arquivo.

**Estabilizador forte** (ligado por padrão, para quem treme muito):
1. Ao tocar, o app espera o momento mais firme (giroscópio, máx. ~1,2 s) antes de disparar.
2. O tempo de cada quadro é limitado pelo tremor medido — com a Live ativa, medido na própria imagem (já descontando o OIS), senão pelo giroscópio (≈1,5 px de borrão no máximo), compensado com ISO maior e mais quadros.
3. Quadros tremidos (nitidez < 62% da referência) são descartados antes da fusão.
4. Alinhamento aguenta deslocamentos de até ~190 px entre quadros.
5. No vídeo, usa o modo de estabilização mais forte que o aparelho expõe (*preview stabilization*, Android 13+) + OIS.

Lentes que falham ao abrir (ou abrem sem imagem) são ocultadas automaticamente; dá para restaurar em ⚙ → Lentes.

**VÍDEO com qualidade de foto (processamento Aurora na GPU)** — cada quadro, em tempo real (OpenGL ES 3):
1. Miniatura de luminância (180 px) → CPU mede o movimento com precisão sub-pixel (erro ≤ 0,25 px no teste).
2. Redução de ruído temporal: mistura com o quadro anterior **alinhado**, rejeitando o que se moveu (mesma ideia anti-fantasma da foto).
3. HDR de vídeo: grava ~0,7 EV mais escuro para proteger céu/luzes e recupera sombras com o mesmo tone mapping local da foto.
4. Cor, contraste e nitidez com limiar iguais aos da foto.
5. Estabilizador digital próprio (com o Estabilizador forte ligado): trajetória suavizada + corte de ~16%; no teste, tremor de 3,25 px/quadro caiu para 0,21 px. Panorâmicas são seguidas.
O mesmo processamento aparece no preview. Se a GPU falhar, o app volta sozinho para a gravação direta (ou desligue em ⚙ → Vídeo).

**Beleza e maquiagem ✨** (FOTO/NOITE), guiadas pela malha 3D de 478 pontos do rosto (MediaPipe Face Landmarker, roda no aparelho, sem internet):
- Pele: suavização por separação de frequências (manchas somem, poros ficam), uniformização de cor, olheiras, oleosidade e "luz suave 3D" (normais da malha).
- Preservação do tom: a cor média da pele depois do efeito é forçada a ser igual à original (não clareia).
- Barba/bigode/sobrancelhas detectados e excluídos automaticamente.
- Lip tint (natural, berry, coral, tijolo, cacau), blush (terracota, pêssego, rosado, bronze) e iluminador (dourado, champagne, bronze), com intensidade; o iluminador fica mais forte onde a superfície encara a luz.
- Na foto, a malha também roda em duas passadas (recorte do rosto em alta resolução).
- Pele forte mas natural: além da suavização, remove pontualmente espinhas, manchinhas e vermelhidão (fechamento morfológico), devolvendo só textura do tamanho de poro.
- Glow (aspecto úmido sem clarear), aegyo-sal, sombra, lip tint em degradê (coreano) com brilho labial, blush mais alto (coreano).
- IA de segmentação (MediaPipe Selfie Multiclass, Apache 2.0) separa pele do rosto de cabelo, fone, mão e fundo pixel a pixel.
- Detecção de pelos: muito escuro = pelo; moderadamente escuro só com textura de fios (sombra lisa e manchinhas não contam).
- Manchas removidas com compensação local (a mancha some sem clarear a região).
- Blush "rubor" (vermelho natural de quem bebeu: bochechas altas, ponte e um pouco da ponta do nariz, cor relativa à própria pele), "sunburn" (W) e clássico; iluminador pêssego (laranja suave).
- Transição suave: o efeito vai sumindo numa faixa larga depois do contorno do rosto (inclui pescoço pela IA); zona de barba protege bigode/cavanhaque ralos.
- 8 looks prontos: Pele, Natural, Rubor, Coreano, Glow dourado, Terracota, Vinho, Marcante — cores escolhidas pelas recomendações para pele morena média de subtom quente.
- 📷 Copiar make de uma foto: detecta o rosto na foto escolhida e copia batom (cor e degradê), blush marcado e sombra colorida; a cor é adaptada à luz/pele. O iluminador não é copiado (o brilho natural da pele confunde a medição).
- Versão Kotlin validada contra o protótipo (diferença média < 0,2/255).
O modelo `face_landmarker.task` é do Google MediaPipe (Apache 2.0).

**Beleza ao vivo no preview (IA + GPU)** — modos FOTO/NOITE, ligado no ✨ ("Ver ao vivo no preview"):
- IA em outra thread (~10–20×/s): malha 3D do rosto (MediaPipe, modo vídeo, suavizada no tempo), segmentação pele/cabelo
  a cada 3 análises, medição da cor da pele/boca e estimativa da direção/dureza da luz.
- GPU a cada quadro: a malha é desenhada com "pesos" por vértice (pele, lábio, blush, iluminador, olheira, glow, barba)
  → máscaras suaves; filtro bilateral separável + mipmaps; composição final em Lab com as mesmas fórmulas da foto.
- Recorte da IA girado junto com o rosto (linha dos olhos) e busca inicial pela posição do celular: com o celular deitado o erro cai de 17% para 0,31% do rosto; inclinado 45°, de 1,69% para 0,29%.
- Leitura da imagem para a IA assíncrona (PBO): a GPU não para esperando.
- Sombra de olho ao vivo; olhos e boca aberta protegidos; batom com borda nítida (pesos negativos fora do lábio).
- Rastreio do rosto em duas passadas: depois de achar o rosto, a IA analisa um recorte 320×320 só dele (erro médio cai de 0,64% para 0,33% do rosto; boca de 0,65% para 0,33%), com filtro One Euro (tremor parado −70%, sem atraso perceptível).
- Conferido com um emulador numpy dos shaders nas fotos de calibração (preview ≈ foto final); shaders validados com glslang.
- **Sem "sombra" atrasada**: a IA do rosto responde alguns quadros depois; agora o rosto é rastreado a CADA quadro
  (recorte 64×64, erro médio 0,45% do rosto em fotos reais — `FaceTrackTest`) e as máscaras de pele/maquiagem são
  deslocadas para a posição atual. O recorte enviado à IA também segue o rastreio.
- A foto salva continua com o processamento completo.

**Catálogo de maquiagem: 10 categorias × 100 opções** (✨ → Catálogo): Batom (25 cores × fosco/cremoso/gloss/degradê coreano),
Contorno labial, Blush (clássico/coreano/rubor/sunburn), Iluminador (suave/molhado/cintilante/intenso), Sombra, Delineador
(fino/gatinho/gráfico/esfumado/inferior), Rímel (10 cores × 10 volumes), Sobrancelha (natural/preenchida/definida/laminada/suave),
Contorno/bronzer (suave/esculpido/bronzeado de sol/nariz) e **Artístico** (sardas, glitter, strass, estrelas, corações,
lágrimas de glitter, delineado gráfico, pintura, glitter nas maçãs, bolinhas × 10 cores, incluindo arco-íris). Cada categoria
guarda a sua escolha e a sua intensidade; dá para combinar livremente.
- 10 **looks artísticos** prontos: Festival, Euphoria, Neon, Sardas, Estrelinha, Boneca, Gótica, Disco, Sereia, Carnaval.
- Traços (delineador, rímel, contorno labial) e carimbos (glitter, estrelas, corações) são geometria presa à malha do rosto
  (`MakeupGeometry`), com bordas suaves; posições do glitter são estáveis (sementes fixas por região).
- Contorno escurece multiplicando (mantém textura e subtom) e recua sobre pontos de luz; sobrancelha preserva os fios.
- Por enquanto as categorias novas (delineador, rímel, sobrancelha, contorno, artístico) aparecem na **foto salva**; o preview ao vivo mostra pele, batom, blush, iluminador e sombra.

**Retrato com profundidade** (⛰ abaixo do ◐): 0% = fundo todo igualmente desfocado; 100% = o que está perto da pessoa
fica quase nítido e o desfoque cresce com a distância (pseudo-profundidade a partir da máscara da IA), como numa lente de verdade.
Funciona na foto e no preview.

**Estabilizador para tremor forte**: o campo de alinhamento é interpolado entre os blocos com amostragem sub-pixel
(compensa também a rotação da mão: sem "costuras" retangulares; teste `ShakeMergeTest` com quadros girados ±0,7°:
36,75 → 38,30 dB). O tremor é medido pelo pico recente (não só pela média), então a exposição por quadro encurta de
verdade; com tremor forte usa 15 quadros, alvo de 1 px de borrão por quadro, referência escolhida entre 6 quadros e
descarte mais rigoroso dos quadros tremidos.

**Captura limpa + Editor**: a câmera tira a foto normal (fusão multi-quadro, estabilizada, sem beleza na hora —
com pouca luz a IA do rosto errava e a make caía no lugar errado). A exposição mede pelo **rosto** (detecção do sensor) e a
revelação faz **"luz no rosto"**: se o rosto está escuro contra a luz, clareia só ele, sem estourar céu/janela
(`FaceFillTest`: rosto 17 → 33, céu igual). O ✨ abre o **Editor** com a última foto: Beleza/make com prévia na própria foto
(looks, pele, catálogo 10×100), Ajustes (exposição, contraste, realces, sombras, brancos, pretos, temperatura, matiz,
saturação, vibração, desbotado, nitidez, vinheta, grão), Filtros, Figurinhas 3D (90, Microsoft Fluent Emoji — MIT) e as
animadas, Texto (Great Vibes, Pacifico, Playfair, Cinzel, Dancing Script, Monoton — Google Fonts/OFL; estilos limpo,
contorno, neon, cromado, dourado), Corte (4:5, 1:1, 9:16, 3:4, 16:9, girar, espelhar), 3D e Festa. Salva **foto JPEG em
resolução máxima** (tudo refeito em resolução cheia) ou **vídeo MP4**. Vídeo: ajustes de cor, trecho, velocidade, som original.

**Galeria, Reels e Meu feed**: a miniatura da câmera abre a **galeria interna** (fotos/vídeos do app; tocar = editar;
segurar = selecionar vários). **Live Photos** abrem como foto ou como o **vídeo da Live** (extraído do Motion Photo).
**🎬 Reels / photo dump**: vários posts em 9:16, mesmo filtro (estilo do feed), 12 transições (dissolver, corte, zoom
entrando/saindo, deslizar ←/↑, chicote, giro, glitch, flash, círculo, coração), trocas na batida da música (BPM detectado),
durações 15/30/60/90 s e exportação MP4 com a música. **📱 Meu feed**: prévia do perfil (grade com miniaturas animadas e
feed rolável com o vídeo visível tocando em loop). **Fundo do 3D** reconstruído por PatchMatch (preenchimento sensível ao
conteúdo). **Objetos**: vários efeitos ao mesmo tempo + o próprio objeto recortado se mexendo (girar, flutuar, balançar,
pulsar, quicar, órbita, chover cópias, chover por trás de você), com o lugar dele remendado.

**Correções de câmera**: detecção de rosto em modo simples + modo "prioridade de rosto" do próprio sensor (sem reconfigurar
o preview a toda hora, que fazia engasgar); revelação em baixa prioridade e sem ocupar todos os núcleos (preview fluido
enquanto a foto é processada). "Luz no rosto" só em pele (cor relativa ao brilho, calibrada nas fotos: pele 0,18–0,41,
teto/parede ~0, cabelo ~0,02) e no máx. ~+1,2 EV — sem auréola clara em volta da cabeça.
**Objetos com silhueta real**: além da caixa do detector, a IA de recorte por toque (MediaPipe "magic touch", Apache 2.0)
acha até onde o objeto termina; tela brilhando, neon e "vibrar" seguem a forma (TV inclinada etc.).

**Editor — expansão**: ⚡ **Auto** (mede a foto: exposição, sombras, altas luzes, balanço de branco; pele natural se tiver
rosto; objetos) e ⭐ **Estilo do feed** (salva a receita criativa — filtro, intensidade, cor, grão, vinheta — e aplica em toda
foto depois de normalizá-la: o perfil fica unificado). 🪄 **Objetos**: IA EfficientDet-Lite2 (Apache 2.0, ~80 tipos, no
aparelho) + interações animadas presas ao objeto (vapor, fumaça, tela brilhando, vibrar com a música, corações, borboletas,
pétalas, brilhos, velocidade, notas, fogo, neon); objetos que a IA não conhece (caixinha de som, airfryer) são marcados com o
dedo. **61 filtros em 8 categorias**, a maioria animada (poeira/cintilação/rolo de filme, REC de filmadora, VHS, bokeh,
brilhos, faixa de luz, holográfico, lasers, strobo, brilho pulsando). **18 movimentos 3D** (zigue-zague, oito, espiral,
pêndulo, quicar, onda, cinema, afastar, pulso, câmera na mão…) e fundo reconstruído sem "fantasma" da silhueta.
**216 figurinhas 3D** (Fluent Emoji, MIT), **19 fontes** (Google Fonts, OFL), 7 estilos de texto. Batom mais realista
(borda esfumada, mais cor nos vincos, brilhos preservados). A rolagem dos painéis não volta mais ao início.

**🎬 Aurora Studio** (botão 🎬 na câmera, toque longo na miniatura, ou "Compartilhar → Aurora Studio" na galeria):
- **Foto 3D (parallax)**: a IA recorta você, o fundo atrás é reconstruído (extensão da textura a partir da borda) e uma
  câmera virtual se mexe; cada camada é deformada por malha conforme a pseudo-profundidade. Movimentos: Órbita, Zoom 3D,
  Vai e vem, Respirar, Vertigo, Subida; profundidade e duração do ciclo ajustáveis.
- **42 adesivos animados** vetoriais em 6 coleções (Y2K, Glitch, Pop, Girly, Aesthetic, Festa). No 3D cada adesivo tem
  profundidade e modo: *Sai de trás* (nasce atrás de você e sai pela frente), *Órbita* (gira em volta, passando por trás),
  *Atrás de mim*, *Na frente*, *Chuva*. Arrastar, pinçar (tamanho) e girar com dois dedos.
- **15 filtros aesthetic**: Y2K digicam (data laranja), Filme 35mm, Dreamy, Clean girl, Cyber, VHS 2000, Indie, Golden hour,
  Noir, Sépia, Lomo, Polaroid, Rosé, Glitter — com grão, brilho difuso (GPU, Android 12+), luz vazando, vinheta, RGB.
- **Festa (vídeo)**: edição no ritmo (BPM 80–170): Vai e volta (stutter), Rebobina DJ, Velocity, Eco neon, Strobo, Mix festa;
  zoom de impacto, flash e RGB nas batidas. Sai sem som, para pôr a música no Instagram/TikTok já no ritmo.
- **Travadas tipo jogo** (escolha uma): Lag de jogo, Stutter, FPS caindo, Congela, Rebobina, Ping-pong, Diva, Mix — e
  **efeitos** independentes (ligue quantos quiser): Glitch de jogo, HUD (FPS/ping + "carregando"), Zoom no impacto, Flash,
  RGB, Tremida, Rastro neon, Strobo, Zoom no rosto, Aura, Brilhos. **Música opcional**: sem música as travadas são
  irregulares como um lag de verdade; com música caem nas batidas. BPM por arquivo do celular (detecção automática; a música
  entra no MP4), por "Ouvir" (microfone — ex.: Spotify tocando) ou "Toque no ritmo". O Spotify não libera o áudio para
  outros apps, então músicas de lá servem só para pegar o BPM. `MusicTest`: BPM ±0,7, fase ≤ 23 ms.
- **Exporta MP4 H.264** (até 1080×1920, 30 qps) salvo em DCIM/AuroraCam e abre "Postar em…" (Instagram, TikTok, WhatsApp…).

**Estabilização de vídeo por giroscópio** (tipo iPhone/Samsung): compensa os 3 giros da mão (inclusive rolagem) e a
"gelatina" do sensor; opções *Super estável* e *Horizonte travado*. Os eixos/sinais do giroscópio em relação à imagem são
**auto-calibrados** comparando o giro com o movimento medido na imagem (inteira e metades) — fica salvo por câmera.
Teste `GyroStabTest` (3 "aparelhos" simulados com eixos trocados): calibração exata, tremor ÷10, giro ÷4–6.

**Foto mais rápida**: sem esperas fixas antes da rajada (estabilizar ≤ 0,45 s, foco só se não estiver focado, exposição sem
espera fixa de 700 ms) e o botão volta logo após a rajada — a revelação continua em segundo plano (até 2 fotos ao mesmo tempo).

**Correção de travamento**: a câmera/GPU agora fecham fora da thread principal (antes o fechamento esperava a GPU, que
esperava a tela: ao voltar para o app o preview ficava preso); reabrir espera o fechamento anterior.

Extras: zoom por pinça e botões (0.6x/1x/2x…), troca para lentes com ID próprio (ultra-wide/macro quando expostas), toque para focar/medir (toque longo cancela),
timer 3/10 s, grade 3x3 / 4x4, nível eletrônico, flash/lanterna, 4:3 ou 16:9, volume = disparador,
opção de salvar a foto original junto para comparar, e uma tela com tudo que cada câmera do aparelho expõe.

Fotos vão para `DCIM/AuroraCam`.

## Pipeline (app/src/main/java/com/aurora/cam/processing)
1. `YuvFrame` — copia cada quadro YUV do ISP (o quadro mais nítido entre os 3 primeiros vira referência).
2. `Aligner` — pirâmide: global 1/16 → global 1/4 → global exato → tiles 64×64 na escala 1/4 + refinamento em resolução cheia.
3. `Merger` — fusão por blocos 2×2 com peso pela diferença normalizada pelo ruído medido na própria cena (anti-fantasma). Acumula com mais de 8 bits de precisão.
4. `Finisher` — tone mapping local em luz linear com "ombro" suave nas altas luzes, saturação, redução de ruído de cor, nitidez com limiar.

3b. Campo de deslocamento contínuo (bilinear entre os centros dos blocos, sub-pixel): sem costuras quando a mão gira.

Teste automatizado (`PipelineTest`): burst sintético com tremor + ruído + objeto móvel → **+8,9 dB de PSNR com 8 quadros** (teórico ≈ 9 dB), sem fantasma.

## Compilar
```
./gradlew assembleRelease        # APK em app/build/outputs/apk/release/
./gradlew testReleaseUnitTest    # testes do pipeline
```
O GitHub Actions (`.github/workflows/camera-apk.yml`) também gera o APK a cada push.

## Limites honestos
- O app recebe quadros YUV já processados pelo ISP; a GCam trabalha em RAW. Ainda assim a fusão multi-frame faz diferença enorme em sombras e no escuro.
- Quais lentes aparecem (ultra-wide, macro) e se há RAW/manual dependem do que a Xiaomi libera para apps de terceiros. Veja em ⚙ → "Câmeras deste aparelho".

## Visual Y2K, filmes reais, cenas Pro e receitas

- **Visual "Colorido Y2K"** em todo o app (câmera, editor, galeria, Reels): rosa/lilás/azul-bebê, botões em gradiente, títulos em Shrikhand. O "Meu feed" continua com cara de app de fotos.
- **Meu feed**: na primeira vez o app pede o seu @ e nome do perfil (antes vinham nomes de exemplo).
- **312 filmes reais** (Kodak Portra/Ektar/Gold, Fuji Velvia/Provia/Superia, Ilford, Polaroid, Agfa…) no editor (com miniaturas), em vídeo, no Reels (mesmo filme no dump inteiro) e na captura do modo Pro. Convertidos de HaldCLUTs para cubos 25³ (erro médio 0,77/255).
  - *RawTherapee Film Simulation Collection* (Pat David e colaboradores) e *PictureFX* (Marc Roovers) — licença **CC BY-SA 4.0**; textos das licenças em `assets/luts/`.
- **~60 cenas do modo Pro** (dia ensolarado, pôr do sol, lua, noite urbana, interiores, movimento, longa exposição, retrato…) calculadas a partir da tabela de valores de exposição (EV100) da fotometria: ISO e obturador vêm de `t = N²/2^EV · 100/ISO` para a abertura e o ISO máximo do celular.
- **Receitas (Snapseed/Lightroom)**: cole o texto de uma receita ("Brilho +15, Ambiente +30, Contraste −10, Calor +8…") em Ajustes → Colar receita, e salve as suas. Os looks do próprio Snapseed são compartilhados como QR code em formato fechado, então o app lê as receitas em texto que as pessoas publicam.

## IA de partes, mão no vídeo, linha do tempo, música tocando e GIFs

- **✂ Partes (IA)**: mãos, braços, pernas, pescoço, rosto, cabelo, roupa, acessórios, pessoa, fundo — e os objetos marcados. Escolha o que fica **sem filtro** (cor original) e o que **sai do quadro** (a foto vira uma polaroid/moldura e a parte escapa dela, pulando, balançando ou na batida). Funciona em foto e em vídeo (quadro a quadro). MediaPipe Selfie Multiclass + Hand Landmarker (21 pontos) + Pose Landmarker; bordas refinadas por filtro guiado.
- **Mão e rosto no vídeo**: figurinha/texto **preso ao rosto** ou **à mão**, ou **🤏 pegar e jogar** — junte polegar e indicador perto do texto para pegar, arraste, abra a mão para jogar (voa, cai, gira e quica); com as duas mãos em pinça, afastar aumenta.
- **🫳 Jogar com o dedo** (foto e vídeo): solte a figurinha com força e ela é arremessada com física.
- **Letras animadas**: caindo uma a uma, onda, digitando, pulando, balançando, explodindo.
- **⏱ Linha do tempo**: tira do vídeo com corte, régua com agulha (pausa no ponto), faixas de cada figurinha/texto (entra/sai/move/dividir) e a música.
- **Música tocando agora**: com a permissão de "acesso a notificações", a barra mostra capa, nome, artista e controles do Spotify/YouTube Music/etc. A batida ao vivo (som do celular pelo Visualizer, ou microfone) faz os botões e o feed dançarem e sincroniza a prévia do editor e do Reels. O áudio de apps de streaming não é gravado no vídeo exportado (adicione a mesma música no Instagram).
- **GIFs**: leitor de GIF próprio; figurinhas GIF por arquivo, link (GIPHY, Tenor, páginas com GIF) ou busca no GIPHY/Tenor com a sua chave grátis de desenvolvedor; um GIF aberto no editor vira vídeo editável. GIFs e Live Photos animam no "Meu feed".
- **Ícones pixelados** estilo desktop anos 2000 (desenhados no app) nas abas e botões.
- **Dump com variação**: filme base do feed + "🎲 Variar no mesmo estilo" (cada foto com um filme da mesma família) ou filme só numa foto.

## Recorte fino, fundo de verdade, pixel art e visual retrô

- **Recorte fino (Matte)**: a máscara da IA é refeita na resolução da foto por filtro guiado e a cor da borda é descontaminada — sem degraus nem contorno claro em volta do rosto/cabelo (3D, "sai do quadro", "sem filtro").
- **Sai do quadro**: o braço/manga de fora vai junto com a mão (só pelo lado por onde ela sai), o "pulo" é uma sombra que cresce (emenda perfeita) e funciona também no **parallax 3D**.
- **🫨 Fundo de verdade**: quadros de uma Live Photo (a tremedeira da mão) ou de um vídeo curto no mesmo lugar são alinhados ao fundo e mostram o que estava atrás de você; a IA só completa o que nenhum quadro mostrou.
- **Makes mais suaves**: intensidades padrão menores e bordas ~35% mais esfumadas.
- **Pixel art**: 12 filtros (8-bit, Game Boy, Pixel vaporwave, Pixel girly, 16 bits suave, Arcade, 1-bit rosa, Carregando…, cute.exe, Janela retrô, Corações pixel, Desktop vaporwave) e 27 figurinhas pixel animadas. Fontes VT323 e Silkscreen (OFL, `assets/fonts/OFL-pixel-fonts.txt`).
- **Visual**: janelas retrô com barra de título em degradê, botões "gel", fundo vaporwave (sol listrado e grade), ícones pixelados.
