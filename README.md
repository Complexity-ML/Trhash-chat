# TR-HASH Chat (Android)

App Android native (Kotlin + ONNX Runtime Mobile) qui fait tourner **TR-HASH-MoE-200M-160B-SFT** (export `q4f16`, ~138 Mo) **entièrement sur le téléphone**, hors ligne une fois le modèle présent.

## Compiler

1. Ouvrir le dossier dans **Android Studio** (Ladybug ou plus récent), laisser la synchro Gradle se faire.
   Si Android Studio signale l'absence du wrapper, accepter qu'il le génère (Gradle 8.14.3).
2. Brancher le téléphone (débogage USB activé) → **Run ▶**.
   Ou : *Build › Build App Bundle(s) / APK(s) › Build APK(s)* → `app/build/outputs/apk/`.

En ligne de commande (avec Gradle installé) : `gradle wrapper` puis `./gradlew assembleRelease`
→ `app/build/outputs/apk/release/app-release.apk` (signé avec la clé debug, installable directement).

## Modèle : embarqué ou téléchargé

- **Embarqué** : copier `model_q4f16.onnx` dans `app/src/main/assets/`. L'APK pèse ~140 Mo de plus, mais l'app marche hors ligne dès l'installation.
- **Téléchargé** : ne rien mettre. Au premier lancement, l'app télécharge
  `onnx/model_q4f16.onnx` depuis `aethoria-ai/TR-HASH-MoE-200M-160B-SFT` et le garde en cache.

L'app essaie d'abord le modèle embarqué, puis le téléchargement.

## Ce que fait l'app

- Tokenizer BPE byte-level réimplémenté en Kotlin (`BpeTokenizer.kt`), identique au `tokenizer.json` HF (vérifié sur 209 chaînes).
- Format de prompt = `chat_template.jinja` du modèle (`User:\n…\n\nAssistant:\n…</s>`), précédé de `<s>`.
- Génération avec cache KV fp16, conversation multi-tours (les anciens échanges sont retirés au-delà de 2 048 tokens).
- Deux modes : **Créatif** (T = 0,7, top-p 0,9, pénalité de répétition 1,15) et **Précis** (greedy, pénalité 1,2).
- Bouton **Stop** pendant la génération, **Nouveau** pour vider la conversation.

## Fichiers

- `MainActivity.kt` — interface (sans dépendance AndroidX) et boucle de chat
- `TrHashModel.kt` — inférence ONNX, cache KV, échantillonnage
- `BpeTokenizer.kt` — tokenizer
- `ModelManager.kt` — copie depuis les assets ou téléchargement HF
