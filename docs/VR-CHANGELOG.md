# Changelog do modo VR

Uma entrada por build entregue para teste, a mais nova primeiro. Cada entrada traz o que mudou
e o que testar no celular.

## 0.1.0 (2026-12-20): primeira release

Primeira versão publicada em
[Releases](https://github.com/Luan-Daniel/moonlightVRmod/releases), com o mesmo código da build
anterior (2026-12-17, noite 2). Funciona com o SunshineVRBridge 0.2.1 ou mais novo (protocolo v2).

### Mudanças

- Versão própria do modo VR: o nome da versão passa a ser `12.2-vr0.1.0` (Moonlight + modo VR);
  é o que a ponte mostra no log ao conectar.
- README novo em inglês: o que é, como os projetos se encaixam, instalação rápida, tabela de
  versões compatíveis, créditos e licenças.
- Workflow de release: quando um `vrmodVersion` novo chega ao `master`, o CI cria a release
  `vr-vX.Y.Z` com a entrada deste changelog, gera o APK do Moonlight VR, anexa e publica
  (assinado com a chave do projeto quando os secrets existem).

### O que testar

1. Instalar o APK da release e conferir que aparece como **Moonlight VR**, ao lado do Moonlight
   oficial.
2. No log da ponte (`bridge.log`), o cliente deve aparecer com `moonlightVRmod/12.2-vr0.1.0`.
3. Uma sessão completa, como na build anterior.

## 2026-12-17 (noite, 2): predição no celular, reprojeção ligada por padrão

Decisão do Gil: predição e timewarp ficam no app, os dois ligados por padrão;
`steamvr_prediction` fica `false` na ponte.

### Mudanças

- **Predição da cabeça pelo giroscópio** (Modo VR > Predição da cabeça, ligada por padrão).
  O giroscópio dá a velocidade de giro direto, com um filtro passa-baixa de 40 Hz, sem derivar
  orientações (o que fazia a predição do SteamVR tremer).
  - A pose enviada à ponte é prevista pela latência medida (amostra → tela, linha
    `pose to screen` do overlay, mais um quadro da tela), até o limite **Predição máxima**
    (80 ms por padrão). Antes da primeira medida usa 40 ms.
  - O timewarp mira o momento em que o quadro aparece: a amostra mais nova é prevista até lá.
  - Destinos extras (SlimeVR) continuam recebendo a rotação sem predição.
- **Reprojeção (timewarp) ligada por padrão** e sem o "experimental" no nome.

### O que testar

1. Ponte com `steamvr_prediction = false` (padrão do PR 5). Reprojeção e predição ligadas.
   Giros lentos e rápidos: deve continuar suave, e o `timewarp` médio deve ficar menor do que
   com a predição desligada (o PC já renderiza perto da pose certa).
2. Giro rápido: com predição, menos borda preta nas laterais.
3. Parar a cabeça de repente: a imagem pode passar um pouco do ponto e voltar. Se incomodar,
   baixar **Predição máxima** (por exemplo 40) e comparar.
4. Desligar só a predição e comparar o tremor em giro lento com a predição ligada.

## 2026-12-17 (noite): contador `stale` corrigido, FRAME_POSE por quadro

O teste do Gil mostrou `stale` em quase todos os quadros. A regra anterior guardava o maior ID
já lido; quando o driver ainda carimbava IDs de uma conexão anterior (maiores) no começo do
stream, todo quadro depois disso parecia atrasado e **a reprojeção ficava desligada em quase
todos os quadros**. Por isso os testes com e sem reprojeção deram o mesmo resultado.

### Mudanças

- Só conta como atrasado um quadro cujo mark repete o anterior (mesmo ID e, com o mark
  alternado da ponte 0.2.1, mesma polaridade), e só com IDs desta conexão.
- Com a predição do SteamVR, quadros seguidos costumam ter o mesmo ID de pose com deltas
  diferentes; o app guardava só o último FRAME_POSE de cada ID e podia aplicar o delta do quadro
  errado. Agora guarda um por paridade de quadro do driver e escolhe pela polaridade do mark.
- Com a ponte 0.2.1 e a predição ligada, o mark traz o número do quadro do driver (RENDER_INFO
  bit 1) e o app busca o FRAME_POSE exato daquele quadro. Quadro sem FRAME_POSE não é reprojetado.

### O que testar

1. Com a ponte nova (predição desligada por padrão) e reprojeção ligada: `stale` deve ficar
   perto de 0 em movimento e `timewarp` deve mostrar um ângulo diferente de zero ao girar.
2. Giro lento e rápido: a imagem deve continuar suave e mais "presa" ao mundo do que com a
   reprojeção desligada.
3. Opcional: `steamvr_prediction = true` com reprojeção ligada, para ver se o tremor some agora.

## 2026-12-17 (tarde): jitter da reprojeção e linha da faixa do mark

Correções a partir do teste do Gil (predição do SteamVR, FOV assimétrico com overscan 1.1 e
mark em 100% estão ok; reprojeção tremia em giros lentos; `mark_strip` deixava uma linha).

### Mudanças

- **Marks atrasados não entram mais na reprojeção.** Em giros lentos o encoder pode manter os
  blocos do mark como estavam enquanto a imagem em volta muda: o app lia o ID antigo, girava
  a imagem um quadro a mais e voltava no quadro seguinte (o "exagera e volta"). Agora um mark
  que não é mais novo que o anterior é tratado como atrasado e aquele quadro não é reprojetado.
- **Sem FRAME_POSE, sem reprojeção.** Com a predição do SteamVR ligada, se o FRAME_POSE de um
  quadro não chegou o app não reprojeta esse quadro (antes reprojetava contando com a pose sem
  a predição, o que também exagera).
- **Leitor do mark aceita o mark invertido** (preto no branco), para a ponte poder alternar o
  mark com o inverso a cada quadro e o encoder nunca conseguir pular os blocos.
- **`mark_strip`: as 4 primeiras linhas de cada olho repetem a linha de baixo**, escondendo a
  mistura com a faixa (filtro bilinear, croma 4:2:0, deblocking do decoder).
- Linha `VR:` do overlay ganhou `stale` (marks atrasados) e `no FRAME_POSE`.

### O que testar

1. Reprojeção ligada, giro lento e uniforme: o tremor sumiu ou diminuiu? Anotar os números
   `repeat` e `stale` da linha `VR:` durante o giro lento.
2. Se ainda tremer: repetir com `steamvr_prediction = false` no driver. Se sumir assim, o
   problema está no caminho do FRAME_POSE; se continuar, está no próprio warp ou nos sensores.
3. `mark_strip = true`: a linha fina no topo da imagem sumiu?

## 2026-12-17: duas builds, leitura do pose mark, reprojeção experimental

### Mudanças

- Protocolo v2 com a ponte (precisa do sunshineVRbridge PR 4): o app usa o **FOV que o driver
  realmente renderiza** (RENDER_INFO), inclusive assimétrico ou com overscan, e a faixa do
  mark acima dos olhos. Com a **predição nativa do SteamVR** ligada na ponte, a reprojeção
  usa a rotação de fato renderizada (FRAME_POSE).

- Duas builds a cada CI: **original** (nome e ID do Moonlight, artefato `apks-original`) e
  **Moonlight VR** (`com.limelight.vrmod`, artefato `apks-vrmod`), que instala ao lado do
  Moonlight oficial e da original.
- O app lê o pose mark de cada quadro e sabe com qual pose o PC renderizou.
- Nova linha `VR:` no overlay de desempenho: taxa de leitura do mark, latência pose → tela e
  ângulo do timewarp.
- Reprojeção só de rotação (timewarp), experimental e desligada por padrão:
  **Configurações > Modo VR > Reprojeção (experimental)**.
- Porta da ponte: valores inválidos agora são recusados com um aviso, em vez de voltar
  calados para 6970.

### O que testar

1. Instalar os dois APKs de debug (`apks-original` e `apks-vrmod`) e confirmar que aparecem
   como "Moonlight (Debug)" e "Moonlight VR (Debug)", lado a lado com o Moonlight oficial.
2. Com **Mostrar estatísticas de desempenho** ligado, ver a linha `VR:` durante o stream.
   Esperado: `pose mark` perto de 100% e `pose to screen` estável. Anotar os números.
3. Ligar **Reprojeção (experimental)** e girar a cabeça devagar e depois rápido:
   - a imagem deve ficar mais "presa" ao mundo, sem tremer nem andar para o lado contrário;
   - se a imagem andar para o lado errado ou tremer, anotar em qual eixo (yaw, pitch, roll) e
     a orientação do celular no visor (topo à esquerda ou à direita).
4. Mudar a porta da ponte para um valor inválido (0 ou 70000): deve aparecer um aviso e o
   valor antigo continua.
5. Repetir o teste das teclas de volume (recentro) nas duas builds.
6. Com a ponte do PR 4: testar `fov = symmetric`, depois `asymmetric` no `[render]` do
   `sunshineVRbridge.ini`. A imagem deve continuar com a escala certa (objetos sem esticar
   nem "nadar" quando a cabeça gira). Com a faixa do mark ligada, o retângulo do canto deve
   sumir de vez.
7. Com a predição do SteamVR ligada na ponte e a reprojeção ligada no app: a imagem não deve
   "passar do ponto" ao parar de girar a cabeça.
