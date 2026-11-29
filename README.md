# StemLab 🎚️

App Android que separa qualquer música em **4 faixas — voz, bateria, baixo e outros instrumentos** — usando IA que roda **100% no celular** (offline, sem enviar áudio para servidores). Inspirado no Moises.

## Baixar o APK

Cada push na `main` compila o app no GitHub Actions e publica um APK em **[Releases](../../releases/latest)**.
No celular: baixe o `.apk`, abra e permita "instalar apps desconhecidos".

> Na primeira separação o app baixa os modelos de IA (~80 MB, uma vez só). Depois disso funciona offline.

## Funcionalidades

- Importa áudio **e vídeo** (MP3, M4A/AAC, FLAC, OGG/Opus, WAV, MP4…) pelo seletor de arquivos ou pelo "Compartilhar" de outros apps
- Separação em 4 stems com Spleeter (Deezer) via ONNX Runtime, em segundo plano com notificação de progresso — pode sair do app
- Mixer multitrack em tempo real: volume, **mudo (M)** e **solo (S)** por faixa, waveform de cada stem
- Presets: Original, Karaokê, Só voz, Sem bateria, Sem baixo
- **Velocidade** (0,5x–1,5x) e **tom** (±12 semitons) independentes, para estudar e transpor
- **Loop A-B** para repetir um trecho
- Exporta o mix atual ou qualquer faixa isolada em WAV e compartilha

## Arquitetura

```
core/dsp        Kotlin/JVM puro, 100% testado em CI
  Fft            FFT radix-2 iterativa com twiddles pré-calculadas
  StereoStft     STFT estéreo com 1 FFT complexa por frame (truque L + iR)
  SeparationEngine  pipeline em streaming por blocos: STFT → modelo → máscaras
                 Wiener (somam 1) → iSTFT com overlap-add; memória constante
  ResamplingSource  resampler windowed-sinc (Blackman) em streaming
  Wav            writer em streaming + reader memory-mapped (seek O(1))

app
  separation/    ModelManager (download atômico + retry), OnnxStemEstimator
                 (FP16/FP32, buffers diretos reutilizados, fallback automático)
  audio/         AudioDecoder (MediaExtractor + MediaCodec → PCM)
  work/          SeparationWorker (WorkManager foreground, cancelável, serializado)
  player/        MultitrackPlayer (thread de áudio dedicada, AudioTrack float,
                 rampas de ganho sem cliques, seek lock-free, PlaybackParams)
  data/          Room (biblioteca) + SongRepository
  ui/            Jetpack Compose + Material 3, MVVM com StateFlow
```

Por que as faixas somam exatamente a música original: as máscaras são normalizadas entre os stems e aplicadas ao espectro complexo da mistura (fase original preservada). Isso é verificado em teste (`stemsSumToMixture`).

## Build local

Requer JDK 17 e Android SDK 35.

```bash
./gradlew :core:dsp:test          # testes do motor de DSP
./gradlew :app:assembleRelease    # APK em app/build/outputs/apk/release
```

### Assinatura de release (opcional)

Sem configuração, o APK de release é assinado com a chave de debug (instalável, mas não publicável na Play Store). Para usar sua própria chave, crie os secrets no repositório:

| Secret | Conteúdo |
|---|---|
| `STEMLAB_KEYSTORE_BASE64` | `base64 -w0 release.jks` |
| `STEMLAB_KEYSTORE_PASSWORD` | senha do keystore |
| `STEMLAB_KEY_ALIAS` | alias da chave |
| `STEMLAB_KEY_PASSWORD` | senha da chave |

## Créditos e licenças

- Modelos: [Spleeter](https://github.com/deezer/spleeter) © Deezer (MIT), exportação ONNX 4-stems de [Best-Practice/spleeter-4stems-onnx](https://huggingface.co/Best-Practice/spleeter-4stems-onnx) derivada do [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0)
- [ONNX Runtime](https://onnxruntime.ai) (MIT)
