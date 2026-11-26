# Aurora Cam — câmera computacional para Poco M8 5G (e outros Android 10+)

App de câmera nativo (Camera2 API) com **fotografia computacional própria**, no estilo do HDR+ da GCam.
**Não precisa de root**: no Android moderno a Camera2 já vem liberada para apps.

## Modos
| Modo | O que faz |
|---|---|
| **FOTO (HDR+)** | Burst de 2–15 quadros subexpostos → alinhamento por tiles → fusão robusta anti-fantasma → tone mapping local (sombras sobem, céu não estoura) → nitidez com limiar → JPEG |
| **NOITE** | 4–30 quadros longos com ISO baixo. Com o celular apoiado/tripé (giroscópio), usa até 1 s por quadro. Ganho automático + redução de ruído de cor mais forte |
| **PRO** | ISO, obturador (até o limite do sensor, ex. 30 s), foco manual com *focus peaking*, balanço de branco, EV, histograma, **RAW DNG**, resolução máxima (50 MP se o fabricante liberar) |
| **VÍDEO** | 4K/1440p/1080p, 30/60 fps, HEVC ou H.264 com bitrate alto, estabilização eletrônica + OIS, áudio estéreo 48 kHz |

Extras: zoom por pinça e botões (0.6x/1x/2x…), troca para lentes com ID próprio (ultra-wide/macro quando expostas), toque para focar/medir (toque longo cancela),
timer 3/10 s, grade 3x3 / 4x4, nível eletrônico, flash/lanterna, 4:3 ou 16:9, volume = disparador,
opção de salvar a foto original junto para comparar, e uma tela com tudo que cada câmera do aparelho expõe.

Fotos vão para `DCIM/AuroraCam`.

## Pipeline (app/src/main/java/com/aurora/cam/processing)
1. `YuvFrame` — copia cada quadro YUV do ISP (o quadro mais nítido entre os 3 primeiros vira referência).
2. `Aligner` — pirâmide: global 1/16 → global 1/4 → global exato → tiles 64×64 na escala 1/4 + refinamento em resolução cheia.
3. `Merger` — fusão por blocos 2×2 com peso pela diferença normalizada pelo ruído medido na própria cena (anti-fantasma). Acumula com mais de 8 bits de precisão.
4. `Finisher` — tone mapping local em luz linear com "ombro" suave nas altas luzes, saturação, redução de ruído de cor, nitidez com limiar.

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
