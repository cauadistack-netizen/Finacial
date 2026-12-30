# Aurora Cam 1.0.1 — candidato de desenvolvimento

Base exata do Claude: Finacial, commit `2d2036f296f53818434934cc3073e2d39eac790e`. O pacote original enviado por Cauã é `com.aurora.cam`, versão 1.0.0 (versionCode 1). A atualização mantém o identificador e usa versionCode 2.

## O que mudou
- Estabilização de mãos com tremor contínuo: não espera imobilidade antes do disparo; orçamento curto de exposição e foco; conjunto limitado de quadros, seleção da referência nítida, identificação por timestamp dos quadros de cada fotografia. OIS apenas quando a câmera declara suporte; fallback AE/FPS quando controle manual não é exposto.
- HDR+ natural: fusão robusta contra movimento, especialmente em textura e cor, compressão tonal suave, sombras e realces com menos halo e controle de nitidez/ruído cromático. Sem emular sensor iPhone ou prometer qualidade física ainda não medida.
- Auto Luz da câmera: cinco perfis por luminância e metadados (luz forte, interna, mista, contraluz, pouca luz), ajuste automático desativável e EV manual preservado. Não usa GPS e não envia imagens.
- Luz local no editor: até 16 pontos, intensidade, exposição e raio suave, reposicionamento, remoção e coordenadas que acompanham recorte/rotação/espelho. Edição não destrutiva, junto a filtros globais. Aplica ao JPEG e à animação baseada em foto.
- 3D 2.5D por parallax: evita reciclar o bitmap original, limita e protege a trajetória das camadas, cancela cenas antigas e impede exportação prematura. Não é reconstrução volumétrica.
- Grade quadrada de efeitos com renderização real dos motores, seleção preservada, cache limitado, descarte de miniaturas fora da tela e prévias representativas para efeitos animados. Sem rosto, a maquiagem informa indisponibilidade em vez de uma falsa prévia.
- Menu da câmera reorganizado: controles principais fixos/acessíveis, categorias e navegação por rolagem; 35 IDs originais mantidos e 8 novos.
- Preservação: 561 ativos originais com hash Git idêntico; 102 classes de nível superior do APK original presentes na compilação nova. 667 caminhos originais preservados, 21 modificados, 15 adicionados antes deste documento.

## Compilar e atualizar
1. Abrir `camera-app` no Android Studio com JDK 17, SDK Android 35 e dependências Gradle. Executar `./gradlew testReleaseUnitTest assembleRelease`.
2. Sem chave original o release **é deliberadamente não assinado**; não desinstalar o APK instalado para testá-lo.
3. No ambiente autorizado que contém o keystore original, configurar as variáveis `AURORA_KEYSTORE_PATH`, `AURORA_KEYSTORE_PASSWORD`, `AURORA_KEY_ALIAS`, `AURORA_KEY_PASSWORD` por meio seguro (não colocar valores no código, Git ou chat). A build compara o SHA-256 do certificado com o APK 1.0.0 original e recusa um certificado diferente.
4. Verificar o APK assinado com o SDK: `apksigner verify --print-certs app-release.apk`; conferir o certificado, package e versionCode antes de instalar por cima. Fazer backup das mídias e configurações sem deletar o app instalado. Validar atualização e dados em Android físico.
5. Se a chave debug original não tiver sido preservada, não é possível produzir atualização assinada compatível apenas com o APK antigo. Não criar outra assinatura e fingir compatibilidade.

## Validação e limites
- Compilação integrada de todas as fontes Kotlin reais com Kotlin/JVM 2.0.21, destino JVM 17, Android API 35 e bibliotecas extraídas do APK próprio para resolução de tipos. Identificadores R sintetizados apenas para essa checagem. Não substitui Gradle, empacotamento, assinatura ou teste físico.
- 3D: varredura geométrica de 18 movimentos, 5 intensidades, 129 fases (1.730.057 verificações com simulação Bitmap/Canvas). Testes adicionais Robolectric estão incluídos, mas não foram executados em dispositivo.
- Luz local: 3.166 verificações Kotlin de projeção, intensidade e máscara.
- Grade: 22 verificações do motor real PartyFx; testes adicionais dos 74 looks, 312 filmes e renderização de catálogo estão incluídos, mas dependem do Android/Robolectric completo.
- O ambiente atual não dispõe de SDK/Gradle completo; downloads oficiais indisponíveis e antigos 38 fluxos Actions falharam antes da compilação. Nenhum APK novo gerado.
- O GitHub ainda não concede escrita para Finacial. A atualização está isolada, sem alterações na branch original.

## Aceitação no POCO M8 5G
Comparar câmera nativa/Aurora com 20 disparos traseiros e frontais, mão livre, luz do dia/interior/contraluz/festa; registrar tempo toque → início exposição → foto disponível, nitidez, halos, tons de pele, ruído, detalhes preservados e recuperação de altas luzes. Testar vídeo, Live Photo, HDR, Retrato, Pro/RAW, galeria, exportações e todos menus/grades. O POCO M8 5G normal tem sensor principal Light Fusion 400 de 50 MP, f/1.8; não presumir OIS do modelo Pro; o código detecta capacidades oficiais do dispositivo.

Referências técnicas: https://www.po.co/global/product/poco-m8-5g/specs/ ; https://research.google/blog/hdr-with-bracketing-on-pixel-phones/ ; https://research.google/blog/night-sight-seeing-in-the-dark-on-pixel-phones/ ; https://developer.android.com/google/play/app-updates
