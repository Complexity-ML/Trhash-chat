package fr.complexityai.trhash

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Le modèle vit au niveau du processus, pas de l'écran : une rotation ou une recréation
 * de l'Activity ne recharge pas le modèle et ne coupe pas le thread de travail.
 */
object Engine {
    val worker: ExecutorService = Executors.newSingleThreadExecutor()
    @Volatile var tokenizer: BpeTokenizer? = null
    @Volatile var model: TrHashModel? = null
    @Volatile var loading = false
}
