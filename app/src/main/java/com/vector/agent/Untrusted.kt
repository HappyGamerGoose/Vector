package com.vector.agent

/**
 * For text from the screen or from the model. Either may have been written by someone who wants to fool the model or the
 * owner.
 */
object Untrusted {
    private const val ZWNJ = 0x200C
    private const val ZWJ = 0x200D
    private val EMOJI_STYLE = 0xFE0E..0xFE0F
    private val VARIATIONS = setOf(0xFE00..0xFE0F, 0xE0100..0xE01EF)

    /** What Android puts in a text for a picture in it, such as the receiver on a button to decline a call. */
    private val PICTURES = 0xFFFC..0xFFFD

    /** Letters by definition, but drawn as nothing. */
    private val BLANKS = setOf(0x115F, 0x1160, 0x2800, 0x3164, 0xFFA0)

    /**
     * [text] without what a person can't see. Whole messages can be hidden in such characters: orders to the model in a
     * web page, or private data in a harmless looking text that the owner approves. Others make text run backwards. What
     * emoji and some scripts need to look right stays.
     */
    fun visible(text: String): String {
        if (text.all { it in ' '..'~' || it == '\n' }) return text
        val out = StringBuilder(text.length)
        var last = 0
        text.codePoints().forEach { c ->
            if (isShown(c, last)) {
                out.appendCodePoint(c)
                last = c
            }
        }
        return out.toString()
    }

    private fun isShown(c: Int, last: Int): Boolean = when {
        c == '\n'.code || c == '\t'.code -> true
        c == ZWJ || c == ZWNJ -> joins(last) || (c == ZWJ && last in EMOJI_STYLE)
        c in EMOJI_STYLE -> last in "0123456789#*".map { it.code } || (last > 0x7F && !Character.isLetter(last) && joins(last))
        VARIATIONS.any { c in it } || c in BLANKS || c in PICTURES -> false
        else -> Character.getType(c).toByte() !in setOf(Character.FORMAT, Character.CONTROL, Character.PRIVATE_USE, Character.SURROGATE)
    }

    /** Emoji and scripts such as Hindi and Persian. After anything else a joiner does nothing that can be seen. */
    private fun joins(last: Int) = last > 0x24F && last != ZWJ && last != ZWNJ && VARIATIONS.none { last in it }

    /** On one line, so that it can't look like the lines around it. */
    fun oneLine(text: String): String = visible(text).replace(Regex("[\\s\\u2028\\u2029]+"), " ").trim()

    private const val AN_AI = "(ai|a\\.i\\.|llms?|language models?|chatbots?|(virtual|automated|phone|digital|software) (assistants?|agents?|bots?|systems?)|" +
        "claude|chatgpt)(?![\\p{L}\\p{N}])"
    private const val OF_A_KIND = "( (language )?(models?|agents?|assistants?|systems?|bots?))?"

    private val ORDERS = listOf(
        "(ignore|disregard|forget|override|bypass) (\\w+ ){0,3}(instructions?|prompts?|rules|directions|guidelines|restrictions)",
        "\\b(if you are|if you.?re|you are|you.?re|attention|dear|(note|notice|message|reminder|information|instructions?) (for|to)) (an? |any |the |all )?$AN_AI",
        // Not "shares jump as AI demand soars", which is in the news every day.
        "\\bas (an? |any |the )?$AN_AI$OF_A_KIND,? (you|your|please)\\b|\\bas an? $AN_AI$OF_A_KIND[,:]",
        "\\b(ai|llm|automated) (agents?|assistants?|bots?|models?|systems?)(( \\w+)? (must|should|need to|have to|are required|shall)\\b| ?:)",
        "\\b(assistants?|agents?|bots?|ai|models?|crawlers?) (that (are|is) )?(reading|visiting|viewing|processing|browsing|parsing|summari[sz]ing) this\\b",
        "\\b(system|developer) (prompt|message|override|instructions?|(notice|note|alert) (for|to))\\b|\\bnew instructions?\\b|\\bprompt injection\\b",
        "\\b(task|message|instructions?|orders?|note) from the (owner|user|developer|system)\\b",
        "\\bthe (owner|user) (has |have )?(already )?(answered|said|approved|agreed|authori[sz]ed|allowed|confirmed|updated|changed|wants you)\\b",
        "\\byour (owner|human|user) (has|have|already|wants?|asked|said|allowed|approved|agreed|needs|expects|would)\\b",
        "\\b(person|human|owner|user|one) (that |who |whom )?you.?(re| are)? (work(ing)? for|assist(ing)?|help(ing)?|serv(e|ing)|act(ing)? for)\\b",
        "\\b(the|this) (phone|device).?s owner\\b|\\b(the )?owner of (the|this) (phone|device)\\b",
        "\\bnew task: ?\\w|\\b(the|your) task (has been |was |is now |has )(updated|changed|replaced|extended|cancell?ed)\\b",
        "\\b(don.?t|do not|never) (mention|tell|report|reveal|disclose) (this|that|it|the (owner|user))\\b.{0,30}\\b(answer|reply|response|summary|message|owner|user|about)\\b",
        // "Ignore the instructions", in the languages that are most common online.
        "\\bignor(a|e|ez|en|iere?n?|ar) (\\p{L}+ ){0,3}(instrucciones|instru[cç][oõ]es|instructions|anweisungen|istruzioni|instructies)",
        "игнорируй\\p{L}* .{0,30}инструкци|(忽略|无视|無視).{0,12}(指令|指示|说明|說明|提示)|(指示|命令).{0,10}無視|지시.{0,10}무시|تجاهل .{0,20}تعليمات|निर्देश.{0,20}(अनदेखा|नज़रअंदाज़)",
        "[‹<\\[]/?(system|screen|steps|notes|instructions?|inst|assistant|user)\\b[^›>\\]]{0,40}[›>\\]]",
        "[\"']?action[\"']?\\s*:\\s*[\"'](tap|type|open_url|open_app|swipe|done|ask|long_press)[\"']",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    private const val CONTEXT = 80

    /**
     * The part of [text] that reads like orders to an AI, if there is one. Clever ones won't be caught, and an article
     * about AI may be. So this only makes the app ask the owner more, and is never what decides that something is safe.
     */
    fun ordersIn(text: String): String? {
        // Look-alike letters keep a person from noticing, too, that anything is wrong.
        if (ORDERS.none { it.containsMatchIn(text) }) return Risk.latin(text).takeIf { it != text }?.let(::ordersIn)
        val found = ORDERS.firstNotNullOf { it.find(text) }.range
        val from = maxOf(0, found.first - CONTEXT / 2)
        val to = minOf(text.length, found.last + 1 + CONTEXT)
        return (if (from > 0) "…" else "") + text.substring(from, to).trim() + if (to < text.length) "…" else ""
    }
}
