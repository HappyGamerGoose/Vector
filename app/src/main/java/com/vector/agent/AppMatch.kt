package com.vector.agent

/** Works out which installed app the model means. */
object AppMatch {

    /** One label is a match, none means there is no such app, and several mean the name could be any of them. Two apps can share a label. */
    fun find(name: String, labels: List<String>): List<String> {
        val wanted = simplify(name)
        if (wanted.isEmpty()) return emptyList()
        // Google's apps leave the company out of their names: "Google Maps" is labelled "Maps".
        listOf(wanted, wanted.removePrefix("google")).forEach { exact ->
            labels.filter { simplify(it) == exact }.ifEmpty { null }?.let { return it }
        }
        return labels.filter {
            val label = simplify(it)
            label.length >= 3 && wanted.length >= 3 && (wanted in label || label in wanted)
        }
    }

    fun simplify(text: CharSequence?): String = text?.filter { it.isLetterOrDigit() }?.toString().orEmpty().lowercase()
}
