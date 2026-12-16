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

## Próximas etapas

2. Imagem: exposição, nitidez, balanço de cor, curvas, vinheta
3. Áudio: normalização, equalizador, compressor, redução de ruído, redução automática da música
4. Música gerada por estilo e legendas automáticas (offline)
5. Desfoque de rostos e placas, estabilização, chroma key
