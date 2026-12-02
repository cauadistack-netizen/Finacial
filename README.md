# Cofre de Metas

Aplicativo simples de finanças pessoais, gamificado, em um único arquivo (`index.html`).

## O que ele faz

- **Renda mensal**: salário na conta e um cartão benefício que junta alimentação e transporte (um saldo só, com o gasto separado entre comida e transporte).
- **Lançamentos**: gastos e entradas extras por carteira e categoria, com extrato por mês.
- **Livre para gastar**: quanto ainda dá para gastar no mês (e por dia) depois de descontar gastos e a parcela das metas.
- **Metas**: valor, prazo e quanto já tem. O app calcula a parcela mensal, permite guardar e retirar.
- **Dívidas e parcelas**: compras parceladas, empréstimos e contas fixas, com botão de pagar, aviso de atrasadas e projeção dos próximos 12 meses.
- **Raio-X dos gastos** na tela principal: quanto foi em comida e farmácia, gráfico de rosca por tipo, gasto por dia, últimos meses e comparação com o mês passado.
- **Limites por categoria** (opcional).
- **Gamificação**: XP, níveis, sequência de dias registrando, "dia sem gastos", missões mensais e conquistas.
- **Backup**: copiar e importar os dados como texto.

## Como usar

Abra o `index.html` no navegador. Os dados ficam salvos no próprio navegador (localStorage).
Quando publicado como Artifact no claude.ai, os dados ficam salvos na sua conta.

## Beamwright (`mapping.html`)

Projection mapping studio in a single file. Open `mapping.html` in a desktop browser connected to a projector.

- **Surfaces**: corner-pin quads (true perspective), triangles, ellipses, free polygons, warp meshes for curved objects, black masks.
- **Sources**: 26 animated generators with palette presets, colour, gradient, text, test chart, image and video files, camera and screen capture.
- **GIFs**: animated GIFs with transparency from a file, from the phone keyboard (Tenor in Gboard), from a pasted Giphy / Tenor link, or from in-app Giphy / Tenor search with your own API key.
- **Presets**: 11 ready-made shapes (star, heart, arrow, arch...) and 7 physics looks (snow, bubbles, sparks, zero-G...).
- **Per surface**: opacity, blend modes, colour correction, texture fit, soft-edge blending, beat / microphone pulse.
- **Physics**: balls with gravity that collide with every surface outline, with each other and with invisible colliders; emitters, rain, burst tool, hit flash.
- **Show control**: scenes with fades (keys 1-9), master level, blackout, test chart, fullscreen output with on-projector editing, second-window output.
- **Editing**: snapping, rotate / scale handles, undo / redo, copy / paste, layer order, lock / solo, keyboard nudging, autosave, project copy / paste / file export.
