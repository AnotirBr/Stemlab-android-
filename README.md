# StemLab 🎚️

App Android que separa qualquer música em **até 7 faixas — voz principal, vozes de apoio, bateria, baixo, guitarra, piano e outros** — e gera uma **2ª voz** no tom da música — usando IA que roda **100% no celular** (offline, sem enviar áudio para servidores). Inspirado no Moises.

## Baixar o APK

Cada push na `main` compila o app no GitHub Actions e publica um APK em **[Releases](../../releases/latest)**.
No celular: baixe o `.apk`, abra e permita "instalar apps desconhecidos".

> Na primeira separação o app baixa o modelo de IA escolhido uma vez só (Alta qualidade ~136 MB, Rápido ~80 MB). Depois disso funciona offline.

## Funcionalidades

- Importa áudio **e vídeo** (MP3, M4A/AAC, FLAC, OGG/Opus, WAV, MP4…) pelo seletor de arquivos ou pelo "Compartilhar" de outros apps
- Dois motores, escolhidos ao importar:
  - **Alta qualidade** — 3 modelos em sequência: UVR-MDX-NET Voc_FT isola a voz → HT-Demucs 6 fontes separa os instrumentos do instrumental (sem vazamento de voz) → UVR Karaokê 2 divide **voz principal** e **vozes de apoio**
  - **Rápido** — Spleeter 4 fontes (Deezer), para celulares com pouca memória
- Separação em segundo plano com notificação e tempo restante estimado — pode sair do app
- Mixer multitrack em tempo real: volume, **mudo (M)** e **solo (S)** por faixa, waveform de cada stem
- Presets: Original, Karaokê, Só voz e "Sem X" para cada instrumento (sem guitarra, sem bateria…)
- **Velocidade** (0,5x–1,5x) e **tom** (±12 semitons) independentes, para estudar e transpor
- **Loop A-B** para repetir um trecho
- **Detecção de tom** (perfis Albrecht–Shanahan) com correção manual; mostra o tom transposto
- **2ª voz gerada**: segue a melodia da voz principal (YIN) e canta terça/quinta/sexta diatônica no tom (PSOLA, preserva o timbre)
- **Download** de qualquer faixa ou do mix em M4A ou WAV direto em Downloads/StemLab
- Exporta o mix atual ou qualquer faixa isolada em WAV e compartilha

## Arquitetura

```
core/dsp        Kotlin/JVM puro, 100% testado em CI
  Fft            FFT radix-2 iterativa com twiddles pré-calculadas
  StereoStft     STFT estéreo com 1 FFT complexa por frame (truque L + iR)
  ChunkedWaveformSeparator  HT-Demucs em segmentos de 7,8 s com cross-fade
                 triangular (igual ao apply_model do Demucs); memória constante
  SeparationEngine  Spleeter: pipeline em streaming por blocos: STFT → modelo → máscaras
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

- Modelos de voz: [UVR-MDX-NET Voc_FT e Karaokê 2](https://github.com/Anjok07/ultimatevocalremovergui) (MIT), espelho [masszhou/mdxnet](https://huggingface.co/masszhou/mdxnet)
- Modelo de instrumentos: [HT-Demucs](https://github.com/facebookresearch/demucs) © Meta (MIT), exportação ONNX 6 fontes de [StemSplitio/htdemucs-6s-onnx](https://huggingface.co/StemSplitio/htdemucs-6s-onnx)
- Modelo rápido: [Spleeter](https://github.com/deezer/spleeter) © Deezer (MIT), exportação ONNX 4-stems de [Best-Practice/spleeter-4stems-onnx](https://huggingface.co/Best-Practice/spleeter-4stems-onnx) derivada do [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0)
- [ONNX Runtime](https://onnxruntime.ai) (MIT)
