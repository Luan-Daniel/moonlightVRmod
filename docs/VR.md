# Modo VR (moonlightVRmod)

O moonlightVRmod é um fork do Moonlight para Android que transforma o celular num HMD para o
SteamVR. O vídeo continua vindo do Sunshine/Apollo como sempre; a orientação da cabeça vai por
UDP direto para o **sunshineVRbridge**, um programa que roda no PC do stream.

Este documento cobre o que existe hoje: a fase **C1** do roadmap (envio de pose) e a **C2**
(sensores configuráveis e renderização para as lentes do visor). A leitura do perfil do visor
por QR code e a reprojeção (C3) vêm depois.

## Como usar

1. No PC, rode o sunshineVRbridge (porta UDP padrão 6970).
2. No app, segure o PC na lista e marque **Modo VR**. A opção vale só para esse PC.
3. Inicie um app normalmente. Quando o stream conecta, o celular começa a mandar a pose.
4. Volume para cima recentra o yaw; volume para baixo faz o reset completo.

Configurações em **Configurações > Modo VR**:

| Opção | Padrão | Observação |
| --- | --- | --- |
| Porta da ponte | 6970 | Porta UDP do sunshineVRbridge |
| Taxa dos sensores | 200 Hz | Acima de 200 Hz usa a permissão `HIGH_SAMPLING_RATE_SENSORS` (Android 12+) |
| Fusão de sensores | Sistema, sem magnetômetro | Veja abaixo |
| Enviar aceleração | Ligado | Aceleração linear junto com a pose, para predição na ponte |
| Recentrar pelo volume | Ligado | |
| Repassar controles | Desligado | No modo VR os controles vão direto ao PC |
| Destinos extras | vazio | `host:porta` separados por vírgula, por exemplo um SlimeVR-Server (`192.168.0.10:6969`) |

### Modos de fusão

| Modo | Sensores | Quando usar |
| --- | --- | --- |
| Sistema: giroscópio + acelerômetro | `GAME_ROTATION_VECTOR` | Padrão. Sem interferência magnética, yaw deriva devagar |
| Sistema: + magnetômetro | `ROTATION_VECTOR` | Yaw estável, se não houver metal ou ímã por perto |
| Madgwick | giroscópio + acelerômetro (+ magnetômetro) | Fusão própria; pose nova a cada amostra do giroscópio |
| Mahony | giroscópio + acelerômetro (+ magnetômetro) | Fusão própria com estimativa de bias do giroscópio |

Os filtros próprios começam alinhados pela gravidade (e pelo campo magnético, quando usado) e
devolvem a orientação no mesmo referencial do rotation vector do Android, para a ponte tratar
todos os modos (e o OwoTrack) do mesmo jeito.

## Renderização para as lentes

Com **Renderização para lentes** ligada (padrão), o decoder escreve numa `SurfaceTexture` e um
renderizador OpenGL ES 2.0 desenha o quadro na tela inteira: a metade esquerda do vídeo vai
para o olho esquerdo, a direita para o direito, cada uma passando por uma malha de distorção
da lente. A malha segue o modelo do Cardboard SDK (distorção radial polinomial, campo de visão
limitado pelo visor e pela borda da tela), então os parâmetros do QR code do visor entram
direto (veja abaixo).

| Opção | Padrão | Observação |
| --- | --- | --- |
| Visor VR | Cardboard 2015 | Também Cardboard v1, personalizado e importado do QR code |
| Enviar dados da tela à ponte | Ligado | Protocolo v1: o PC renderiza com a resolução, a taxa e o FOV das lentes do celular |
| Campo de visão da imagem | 90° | Só com a opção acima desligada (por exemplo com o VRto3D); precisa bater com o driver |
| Largura da tela | 0 (automático) | Corrige aparelhos que informam DPI errado |
| Personalizado | valores do Cardboard 2015 | Distância entre lentes, tela-lente, base-lente, k1, k2, FOV |

A resolução do stream é a do quadro lado a lado (os dois olhos). Partes do campo de visão da
lente que a imagem do PC não cobre ficam pretas. Com a opção desligada, o vídeo aparece como
no Moonlight normal e só a pose é enviada, o que serve para testar com o VRto3D no monitor.

O driver do SteamVR carimba o **pose mark** (12 × 4 quadrados pretos e brancos, 192 × 64 px)
no canto superior esquerdo do olho esquerdo de cada quadro, para a reprojeção saber com qual
pose o quadro foi renderizado. O renderizador esconde essa área (repete a linha de pixels logo
abaixo dela), então o usuário não vê o padrão piscando. O cálculo supõe que a tela virtual do
PC tem pelo menos a resolução do stream; se ela for menor, sobra parte do padrão visível.

## Protocolo (v0)

É o protocolo UDP de trackers do SlimeVR, mais duas extensões. A especificação de referência
fica no sunshineVRbridge (`pose_protocol.h` e `docs/protocol.md`); o resumo do lado do cliente:

- Cabeçalho de todo pacote: `int32 tipo`, `int64 número`, big-endian. O número cresce sempre.
- Handshake (3): board `CUSTOM`, MCU `OWOTRACK_ANDROID`, protocolo 22, firmware
  `moonlightVRmod/<versão>`, MAC estável gerado por instalação (localmente administrado).
  Resposta: datagrama cru, byte 3 seguido de `Hey OVR =D 5`.
- Sensor info (15) do sensor 0, reenviado a cada segundo até o ack.
- Cada amostra é um BUNDLE (100) e o número do bundle é o **pose ID**. Dentro: rotação (17,
  quaternion float x, y, z, w), aceleração (4) se ligada, e só para a ponte a extensão
  `POSE_TIMESTAMP` (`0x564D0001`: sensorId, timestamp do sensor em µs, hora do envio em µs).
- Ping (10) da ponte: o cliente responde num bundle com o pong e, só para a ponte, a extensão
  `TIME_SYNC` (`0x564D0002`: pingId, hora do cliente em µs).
- Relógio: `CLOCK_BOOTTIME` (`SystemClock.elapsedRealtimeNanos`), o mesmo do `SensorEvent`.
- Heartbeat (0) a cada segundo sem tráfego; se a ponte ficar 3 s em silêncio, o cliente refaz
  o handshake.
- Recentrar: user action (21), `3` = yaw, `2` = completo. As teclas de volume chegam na
  thread da interface; o envio vai para a thread dos sensores, porque Android derruba o app
  (`NetworkOnMainThreadException`) se um datagrama sai da thread principal.
- v1: `DISPLAY_INFO` (`0x564D0003`) só para a ponte, dentro dos bundles de pose, no primeiro
  bundle depois de conectar e a cada segundo: largura e altura do stream, taxa da tela, IPD
  e as tangentes do campo de visão do olho esquerdo (externa, interna, cima, baixo). O driver
  do SteamVR usa por enquanto um FOV simétrico (o maior lado de cada eixo), e o cliente mapeia
  a imagem do mesmo jeito (`VrRendering.DRIVER_FOV_IS_SYMMETRIC`).

Destinos extras recebem o mesmo fluxo sem as extensões, então um SlimeVR-Server enxerga o
celular como um tracker comum.

### Visor pelo QR code

A maioria dos óculos VR para celular traz um QR code do Cardboard com o perfil das lentes. Em
**Configurações → Modo VR → Importar visor pelo QR code** há três caminhos:

1. Escanear o código com o app da câmera e abrir o link com o moonlightVRmod (o app se
   registra para os links `google.com/cardboard/cfg` e `g.co/cardboard`).
2. Escolher uma foto ou captura de tela do código (lida com ZXing, no próprio celular).
3. Colar o link do código.

Links curtos (o caso mais comum nos visores de terceiros) são seguidos como o Cardboard SDK faz:
só HTTPS, no máximo 5 redirecionamentos, com `HEAD` e sem baixar conteúdo. O link
`g.co/cardboard` é o Cardboard original e vira o perfil Cardboard v1. O app mostra os valores
lidos e só salva depois de **Usar este visor**; o perfil fica em `vr_qr_params` e o visor
passa para **Importado do QR code**.

O preset Cardboard 2015 agora usa os valores do QR code oficial do Cardboard I/O 2015 (o
exemplo do `cardboard.h`), no lugar da aproximação anterior.

## Código

Tudo fica em `com.limelight.vr`, e o código original do Moonlight muda só em poucos pontos:

- `PcView`: item **Modo VR** no menu do PC.
- `Game`: inicia e para a sessão VR junto com o stream, pausa no picture-in-picture, trata as
  teclas de volume, bloqueia controles no modo VR e, com a renderização ligada, entrega ao
  decoder a superfície do renderizador VR.
- `MediaCodecDecoderRenderer`: aceita uma superfície alternativa para decodificar.
- `res/xml/preferences.xml`: categoria **Modo VR**.
- `StreamSettings`: abre a importação do visor e atualiza o visor escolhido na volta.

| Classe | Papel |
| --- | --- |
| `VrSession` | Ciclo de vida: fonte de pose + destinos |
| `VrDestination` | Conexão UDP com um destino (handshake, registro, ping, envio) |
| `VrProtocol` | Montagem e leitura dos pacotes, sem dependência de Android |
| `SystemFusionPoseSource`, `ImuFusionPoseSource` | Leitura dos sensores |
| `fusion/MadgwickFilter`, `fusion/MahonyFilter` | Filtros de fusão próprios |
| `VrSettings` | Preferências, opção por PC e MAC estável |
| `VrStats` | Contadores para a futura tela de diagnóstico (C6) |
| `render/ViewerProfile` | Parâmetros ópticos do visor (mesmos campos do Cardboard SDK) |
| `render/DistortionMesh` | Malha de distorção de cada olho |
| `render/VrVideoRenderer` | Thread GL: `SurfaceTexture` do decoder → dois olhos na tela |
| `VrRendering` | Liga o renderizador ao `Game` (tamanho físico da tela, configurações) |
| `viewer/CardboardDeviceParams` | Leitura do protobuf `DeviceParams` do QR code, sem biblioteca de protobuf |
| `viewer/CardboardUri` | Link do QR code → bytes do perfil, seguindo links curtos |
| `viewer/QrImageDecoder` | Acha o QR code numa imagem (ZXing) |
| `viewer/ViewerImportActivity` | Tela de importação e destino dos links escaneados |

Testes unitários em `app/src/test/java/com/limelight/vr` (`./gradlew testNonRootDebugUnitTest`).
O teste de `VrDestination` roda contra uma ponte falsa no loopback.
