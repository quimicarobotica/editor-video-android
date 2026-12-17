# Editor dg.engenhar.ia (Android)

Editor de vídeo para Android, de uso próprio. Kotlin + Jetpack Compose + Media3 (ExoPlayer, Transformer e Effects).

## Etapa 1 (v0.1.0)

- Importar vídeos, fotos e áudio; linha do tempo com blocos de vídeo, áudio e texto
- Dividir, duplicar, mover, excluir e cortar (início/fim) clipes
- Velocidade (0,25× a 4×), volume, silenciar e separar o áudio do vídeo
- Ajustes de imagem: brilho, contraste, saturação, matiz e predefinições
- Texto com cor, tamanho, posição, início e duração
- Marca d'água (emblema Coelho Guedes) e carimbo de data, hora e GPS lidos do próprio vídeo
- Modelo de fiscalização: cartão de abertura com título, embarcação, local, data e inspetor
- Formatos de saída: original, 16:9, 9:16 e 1:1
- Exportação para MP4 em `Filmes/EditorDG`

## Como gerar o APK

1. Abra a aba **Actions** do repositório.
2. Escolha o fluxo **Build APK** e clique em **Run workflow**.
3. Ao terminar (cerca de 5 a 10 minutos), abra a execução e baixe **EditorVideo-debug-apk** em *Artifacts*.
4. Descompacte o ZIP e instale o `app-debug.apk` no Android (permita "instalar apps desconhecidos").

O APK de debug é assinado automaticamente com a chave de debug do Android. Serve para uso próprio e não é para a Play Store.

## Etapa 2 (v0.2.0): ajustes finos de imagem

Aba **Filtros**, por clipe (prévia e exportação usam o mesmo efeito de GPU, em uma passada):

- Luz: exposição, brilho, contraste, realces, sombras, redução de reflexo (aproximada)
- Cor: temperatura, tinta, saturação, vibração, matiz
- Detalhe: nitidez, vinheta
- Curvas: ponto preto, meios-tons, ponto branco
- 10 predefinições (inclui "Sol forte" e "Inspeção nítida"), botão Restaurar e "Aplicar a todos os clipes"

Desde a v0.1.2: faixas de áudio sobrepostas tocam juntas (mixagem) e a exportação usa H.264.

## Próximas etapas

3. Áudio: normalização, equalizador, compressor, redução de ruído, redução automática da música
4. Música gerada por estilo e legendas automáticas (offline)
5. Desfoque de rostos e placas, estabilização, chroma key

## Etapa 3 — Áudio (v0.3.0)

- Cada faixa de áudio tem papel **Música** ou **Voz** (o áudio separado de um vídeo vira Voz).
- Presets: Original, Voz clara, Vento e motor, Nivelar volume, Música suave, Rádio, Graves fortes.
- Ajustes: cortar graves/agudos, reduzir ruído (porta de ruído, não remoção espectral), equalizador de 3 bandas, compressor, fades.
- **Abaixar a música quando houver voz**: a voz é detectada ao exportar (áudio original dos clipes e faixas Voz) e a música cai pelo valor escolhido.
- **Ouvir com ajustes**: gera um trecho de até 20 s da faixa com os efeitos. A prévia do vídeo não toca as faixas extras.

## v0.3.1 — Revisão de interface

- Após exportar: **Abrir vídeo**, **Compartilhar** e **Meus vídeos**.
- **Meus vídeos** (botão 📁 no topo): lista do álbum EditorDG (Filmes/EditorDG) com miniatura, abrir, compartilhar e atalho para a pasta no gerenciador de arquivos.
- Desfazer/refazer, confirmação ao sair com projeto aberto, texto editado numa caixa própria, toque na linha do tempo move o cursor, prévia se adapta à altura da tela, tela fixa em retrato.
- APK assinado com chave fixa (`app/debug.keystore`): a partir desta versão, cada APK novo instala por cima do anterior.
