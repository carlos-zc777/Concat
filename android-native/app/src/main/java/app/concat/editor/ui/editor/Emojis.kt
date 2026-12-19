// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui.editor

/**
 * Words and the emoji they bring up, Spanish and English, written plain
 * (lower case, no accents, see [plain]). A word matches its own entry, or
 * one it begins with when the entry is five letters or more ("dinero" in
 * "dineral" does not, "explosion" in "explosiones" does).
 */
internal val EMOJI_WORDS: Map<String, String> = mapOf(
    // money and work
    "dinero" to "💰", "money" to "💰", "millones" to "💰", "millions" to "💰", "rico" to "🤑", "rich" to "🤑",
    "pagar" to "💸", "gratis" to "🆓", "free" to "🆓", "trabajo" to "💼", "work" to "💼",
    // feelings
    "miedo" to "😱", "fear" to "😱", "terror" to "😱", "susto" to "😨", "scary" to "😨", "risa" to "😂", "gracioso" to "😂",
    "funny" to "😂", "triste" to "😢", "sad" to "😢", "llorar" to "😭", "amor" to "❤️", "love" to "❤️", "enojado" to "😡",
    "angry" to "😡", "sorpresa" to "😮", "wow" to "😮", "increible" to "🤯", "amazing" to "🤯", "loco" to "🤪", "crazy" to "🤪",
    "feliz" to "😄", "happy" to "😄", "pensar" to "🤔", "think" to "🤔", "secreto" to "🤫", "secret" to "🤫",
    // the world
    "fuego" to "🔥", "fire" to "🔥", "agua" to "💧", "water" to "💧", "hielo" to "🧊", "ice" to "🧊", "tierra" to "🌍",
    "earth" to "🌍", "mundo" to "🌍", "world" to "🌍", "espacio" to "🚀", "space" to "🚀", "cohete" to "🚀", "luna" to "🌙",
    "moon" to "🌙", "estrella" to "⭐", "star" to "⭐", "sol" to "☀️", "sun" to "☀️", "rayo" to "⚡", "lightning" to "⚡",
    "lluvia" to "🌧️", "rain" to "🌧️", "volcan" to "🌋", "volcano" to "🌋", "oceano" to "🌊", "ocean" to "🌊", "mar" to "🌊",
    "planta" to "🌱", "plant" to "🌱", "arbol" to "🌳", "tree" to "🌳",
    // living things
    "perro" to "🐶", "dog" to "🐶", "gato" to "🐱", "cat" to "🐱", "hormiga" to "🐜", "ant" to "🐜", "abeja" to "🐝",
    "bee" to "🐝", "pez" to "🐟", "fish" to "🐟", "tiburon" to "🦈", "shark" to "🦈", "serpiente" to "🐍", "snake" to "🐍",
    "dinosaurio" to "🦖", "dinosaur" to "🦖", "bacteria" to "🦠", "virus" to "🦠", "cerebro" to "🧠", "brain" to "🧠",
    "corazon" to "❤️", "heart" to "❤️", "fantasma" to "👻", "ghost" to "👻", "monstruo" to "👹", "monster" to "👹",
    "muerte" to "💀", "death" to "💀", "muerto" to "💀", "dead" to "💀", "calavera" to "💀",
    // things
    "bomba" to "💣", "bomb" to "💣", "explosion" to "💥", "explosiones" to "💥", "coche" to "🚗", "carro" to "🚗",
    "car" to "🚗", "avion" to "✈️", "plane" to "✈️", "telefono" to "📱", "celular" to "📱", "phone" to "📱",
    "computadora" to "💻", "computer" to "💻", "libro" to "📚", "book" to "📚", "musica" to "🎵", "music" to "🎵",
    "comida" to "🍔", "food" to "🍔", "pizza" to "🍕", "cafe" to "☕", "coffee" to "☕", "casa" to "🏠", "house" to "🏠",
    "reloj" to "⏰", "tiempo" to "⏰", "time" to "⏰", "llave" to "🔑", "key" to "🔑", "regalo" to "🎁", "gift" to "🎁",
    // sport and winning
    "futbol" to "⚽", "football" to "⚽", "soccer" to "⚽", "gol" to "⚽", "goal" to "⚽", "balon" to "⚽", "copa" to "🏆",
    "trofeo" to "🏆", "trophy" to "🏆", "campeon" to "🏆", "champion" to "🏆", "ganar" to "🏆", "win" to "🏆",
    "record" to "🥇", "primero" to "🥇", "mejor" to "👑", "best" to "👑", "rey" to "👑", "king" to "👑",
    // signs
    "peligro" to "⚠️", "danger" to "⚠️", "cuidado" to "⚠️", "careful" to "⚠️", "prohibido" to "🚫", "banned" to "🚫",
    "error" to "❌", "mistake" to "❌", "nunca" to "❌", "never" to "❌", "verdad" to "✅", "true" to "✅", "correcto" to "✅",
    "idea" to "💡", "pregunta" to "❓", "question" to "❓", "misterio" to "🕵️", "mystery" to "🕵️", "rapido" to "⚡",
    "fast" to "⚡", "fuerte" to "💪", "strong" to "💪", "ojo" to "👀", "mira" to "👀", "look" to "👀",
    "ciencia" to "🔬", "science" to "🔬", "historia" to "📜", "history" to "📜", "dato" to "🤓", "fact" to "🤓",
)

/** The emoji [word] brings up, or none. */
internal fun emojiFor(word: String): String? {
    val bare = plain(word)
    if (bare.length < 2) return null
    EMOJI_WORDS[bare]?.let { return it }
    return EMOJI_WORDS.entries.firstOrNull { (stem, _) -> stem.length >= 5 && bare.startsWith(stem) && bare.length - stem.length <= 3 }?.value
}

/**
 * Where an emoji would come up: at most one every [gap] seconds, never on a
 * filler, the same emoji not twice in a row. Each as the word and its emoji.
 */
internal fun emojiPicks(words: List<HeardWord>, gap: Double = 3.0): List<Pair<HeardWord, String>> {
    val out = ArrayList<Pair<HeardWord, String>>()
    for (word in words.sortedBy { it.start }) {
        if (word.filler) continue
        val emoji = emojiFor(word.text) ?: continue
        val last = out.lastOrNull()
        if (last != null && (word.start - last.first.start < gap || last.second == emoji)) continue
        out += word to emoji
    }
    return out
}
