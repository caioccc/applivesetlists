# Estratégias para refatorar o Android (Live Setlists)

## Objetivo
- App Android apenas como player de setlists sincronizadas do desktop.
- Fluxo: lista de setlists sincronizadas -> abrir setlist -> player ao vivo.
- Remover: Busca, Biblioteca, Marcadores, download/busca YouTube, edição de marcadores.
- Reduzir tamanho do APK (causa principal medida: assets antigos + libs nativas FFmpeg/youtubedl em 3 ABIs).

## Estratégia de produto (UI)
- Tela 1 (única fora do player): lista de setlists sincronizadas, com botão `Sincronizar`.
  - Card: thumbnail, nome, qtd músicas, duração total.
  - Toque abre o player da setlist.
- Sincronização: modal ao tocar `Sincronizar` (QR + URL/token manual), reaproveitando `SyncPrefs`/scanner já existentes.
- Tela 2 (player full-screen):
  - Topo: voltar (`< Setlists` / título da setlist) e contexto "AO VIVO".
  - Faixa horizontal de músicas da setlist: 1 toque = carrega; 2 toques = toca.
  - Card da música atual: thumb/fallback cinza escuro + nome, artista, BPM/tom, aviso quando sem MP3.
  - Timeline: barra 0:00-fim, cursor, marcadores de seção clicáveis; chips de seção abaixo.
  - Transporte: anterior / tocar-pausar / parar / próxima.
  - Mixer vertical por canal: slider volume + `M` (mute) + `S` (solo exclusivo).
  - Canais: Click, Pad 1 Shimmer, Pad 2 Guitar, Pad 3 Custom, Loop, FX.
  - `⚙ Execução`: BPM do click, tom do pad, repetir seção.
- Regras de áudio:
  - Pad só inicia no Play; fade-out no Stop/troca de música.
  - Click/Loop/FX iniciam mutados; desmutar FX para ouvir MP3 (quando FX = faixa de música).
  - Loop/FX ocultos quando a música não tiver o asset correspondente.
  - Solo: ao ativar S em um canal, desativa S dos outros.

## Estratégia de sync (desktop -> Android)
- Manter contrato atual do desktop (`/api/sync/manifest`, `/api/sync/audio/{syncId}`, `/api/sync/thumbnail/{id}`, `/api/sync/loop/{id}`, `/api/sync/click`, `/api/sync/pad/{layer}/{name}`).
- Manifest já traz: músicas com `audio_available`, `thumbnail_file`, BPM/tom original/custom, duração, seções, cifras, loop, pad_tone + assets disponíveis.
- Android deve baixar apenas setlists marcadas (manifest já filtra) e seus assets:
  - DB: guardar `thumbnail`, `thumbnail_path`, `audio_available`, metadados já existentes.
  - Worker: baixar click + pads dos tons usados + thumbnail + loop + MP3 quando existir.
  - Não pular música sem MP3: criar/atualizar registro com `audioAvailable=false`.
  - Remover do banco local setlists/songs sync que saíram do manifest.
- Resolução de pad: `filesDir/synced-assets/pads/<layer>/<name>.<ext>` -> asset empacotado (`Pads/<name>.m4a` / `sounds/...`) -> sem canal.

## Estratégia de redução de APK
- Remover dependências pesadas não usadas:
  - `io.github.junkfood02.youtubedl-android:library` e `:ffmpeg` (trazem .so grandes por ABI).
- Restringir ABI: `ndk { abiFilters += listOf("arm64-v8a") }` (avaliar armeabi-v7a só se necessário).
- Habilitar minificação no release/standalone:
  - `isMinifyEnabled = true`
  - `isShrinkResources = true`
  - `proguard-rules.pro` mínimo.
- Limpar `app/src/main/assets`:
  - manter apenas click/count-in e pads fallback mínimos (ou mover fallback para download sob demanda).
  - não commitar assets gerados (`.gitignore` já ignora `assets/`).
- Revisar `build/` antigo (não entra no source, mas confunde medição).

## Estratégia Git/tamanho do repo
- O histórico tinha blobs grandes em `app/src/main/assets`.
- Reescrita feita com `git filter-branch` removendo `app/src/main/assets` do histórico e `git push --force`.
- Backup local: `refs/original/refs/heads/master`.
- Limpeza local opcional (destrutiva para backup/reflogs):
  - `git update-ref -d refs/original/refs/heads/master`
  - `git reflog expire --expire=now --all`
  - `git gc --prune=now --aggressive`
- Não executar GC agressivo sem confirmar que não precisa recuperar o backup.

## Pontos de atenção / decisões pendentes
- `FX` no desktop hoje não é asset separado; no protótipo foi mapeado para o volume da faixa de música (MP3). Confirmar se haverá faixa FX real no sync.
- `SectionTimelineView`/layout antigo pode ser removido; o player novo deve implementar timeline simples compatível com `Section`.
- `LocalDb` com bump de versão destrutivo (`DROP TABLE`) é aceitável só para app em reconstrução; para migração real, trocar por `ALTER TABLE`.
- Validar build: `gradlew :app:assembleDebug` e medir APK release/standalone.
- Confirmar comportamento offline: sem sync, lista vazia; com sync prévio, tocar com assets locais + fallback empacotado.
