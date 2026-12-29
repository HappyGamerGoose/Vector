package com.vector.agent

/** Works out which installed app the model means. */
object AppMatch {

    /** One label is a match, none means there is no such app, and several mean the name could be any of them. Two apps can share a label. */
    fun find(name: String, labels: List<String>): List<String> {
        val wanted = simplify(name)
        if (wanted.isEmpty()) return emptyList()
        // Google's apps leave the company out of their names: "Google Maps" is labelled "Maps".
        listOf(wanted, wanted.removePrefix("google")).filter { it.isNotEmpty() }.forEach { exact ->
            labels.filter { simplify(it) == exact }.ifEmpty { null }?.let { return it }
        }
        return labels.filter {
            val label = simplify(it)
            label.length >= 3 && wanted.length >= 3 && (wanted in label || (label in wanted && isWordOf(label, name)))
        }
    }

    /** "Clock" is one in "Clock app", but "Phone" isn't in "PhonePe". Scripts without small letters often have no spaces either. */
    private fun isWordOf(label: String, name: String): Boolean {
        val words = name.split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).map(::simplify).filter { it.isNotEmpty() }
        return label.none(Char::isLowerCase) || words.indices.any { first -> words.drop(first).runningReduce(String::plus).any { it == label } }
    }

    /** Whether [text] is in [field], which may have put it in a form of its own, as with phone numbers. */
    fun holds(field: CharSequence?, text: String): Boolean {
        val wanted = simplify(text)
        return if (wanted.isNotEmpty()) wanted in simplify(field) else text.trim() in field?.toString().orEmpty()
    }

    fun simplify(text: CharSequence?): String = text?.filter { it.isLetterOrDigit() }?.toString().orEmpty().lowercase()
}
