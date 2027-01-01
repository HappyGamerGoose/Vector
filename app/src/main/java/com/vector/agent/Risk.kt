package com.vector.agent

import android.view.inputmethod.EditorInfo
import java.net.IDN
import java.net.URI
import java.net.URISyntaxException
import java.text.Normalizer

/**
 * The app's own rules about which steps involve the owner, so that this doesn't rest on the model alone.
 * Buttons are recognised by their names, in English best and in other languages by the most common words, and by what
 * the app's own code calls them. For the rest the model's "risky" flag is what counts.
 */
object Risk {
    private const val RISKY = "send|pay|buy|purchase|place (an? |my |your )?(order|bid)|order now|reorder|check ?out|" +
        "(proceed|continue|go) to pay(ment)?|make (a )?payment|subscribe|renew|upgrade|top ?up|recharge|donate|transfer|withdraw|" +
        "sell|bid|delete|erase|remove|clear (all|data|storage|history|cache)|discard|deactivate|disable|turn off|" +
        "publish|post|repost|tweet|retweet|reply|confirm|submit|approve|accept|agree|sign up|register|join|" +
        "share (now|location|my|your|with)|block|unblock|unfriend|unfollow|reset|call|dial|sos|emergency|book|reserve|" +
        "hold (the |my |your |these )?(seats?|spots?|tables?|tickets?|rooms?)|sign out|log out|" +
        "(?<!fast[ -])forward(?! ?\\d)|invite|wipe|format (the |this )?(\\w+ )?(card|drive|disk|storage)|overwrite|trash|empty (the )?(bin|cart)|" +
        "force stop|(leave|exit) (the |this )?(group|channel|chat|server|call)|" +
        "(complete|finish) (order|booking|payment)|request (money|payment)|free trial|(start|begin) (\\w+ )?trial|" +
        "add (a )?(card|payment method|bank account)|go live|apply now|cast vote|vote|e-?sign|sign (here|document|and)|" +
        "change (your |my )?(password|pin|passcode|e-?mail|phone number)|" +
        // These hand over the owner's identity.
        "continue as|(sign|log) in (as|with)|continue with (google|facebook|apple)|use (saved |this |your )?(password|passkey)|" +
        "cancel \\w+"

    /** These change what apps, including this one, are able to do, so the owner is asked even with approvals off. */
    private const val SECURITY = "allow|permit|grant|authori[sz]e|while using the app|only this time|install|uninstall|play protect|" +
        "unknown apps|restricted settings|developer options|(usb|wireless) debugging|device admin|screen lock|factory reset|" +
        "erase all data|vpn|usage access|notification access|over other apps|modify system settings|" +
        "start now|start recording|share (your |the )?(entire )?screen|share one app|oem unlocking|unlock bootloader|" +
        "ca certificate|set as default"

    private val RISKY_WORDS = Regex("\\b($RISKY)\\b", RegexOption.IGNORE_CASE)
    private val SECURITY_WORDS = Regex("\\b($SECURITY)\\b", RegexOption.IGNORE_CASE)

    /** The commonest names of such buttons in other languages. */
    private const val RISKY_ELSEWHERE = "enviar|mandar|pagar|comprar|eliminar|borrar|suscribirse|transferir|confirmar|publicar|aceptar|" +
        "llamar|responder|bloquear|desactivar|hacer pedido|realizar pedido|cerrar sesión|" + // Spanish
        "excluir|apagar|(?<!\\p{L} )remover|assinar|aceitar|ligar|fazer pedido|sair da conta|" + // Portuguese
        "envoyer|payer|acheter|supprimer|effacer|s.abonner|transférer|confirmer|publier|accepter|appeler|répondre|bloquer|désactiver|" +
        "valider|passer (la |ma )?commande|se déconnecter|" + // French
        "senden|absenden|bezahlen|zahlen|zahlungspflichtig bestellen|kaufen|bestellen|löschen|entfernen|abonnieren|überweisen|bestätigen|" +
        "veröffentlichen|posten|akzeptieren|zustimmen|anrufen|antworten|blockieren|deaktivieren|kündigen|abmelden|" + // German
        "invia|inviare|paga|acquista|compra|ordina|elimina|cancella|rimuovi|abbonati|trasferisci|conferma|pubblica|accetta|chiama|" +
        "rispondi|blocca|disattiva|" + // Italian
        "verzenden|versturen|betalen|kopen|verwijderen|wissen|abonneren|overmaken|bevestigen|plaatsen|accepteren|bellen|blokkeren|" + // Dutch
        "wyślij|zapłać|kup|kup teraz|zamów|usuń|potwierdź|opublikuj|zadzwoń|akceptuj|" + // Polish
        "отправить|оплатить|заплатить|купить|заказать|удалить|подписаться|перевести|подтвердить|опубликовать|принять|позвонить|ответить|" +
        "заблокировать|надіслати|сплатити|купити|видалити|підтвердити|" + // Russian, Ukrainian
        "gönder|öde|satın al|sipariş ver|sil|kaldır|abone ol|onayla|yayınla|kabul et|yanıtla|engelle|" + // Turkish
        "kirim|hantar|bayar|beli|hapus|padam|langganan|konfirmasi|setuju|balas|blokir|" + // Indonesian, Malay
        "gửi|thanh toán|mua|mua ngay|đặt hàng|xóa|xoá|đăng ký|chuyển tiền|xác nhận|đồng ý|trả lời|chặn|" + // Vietnamese
        "भेजें|भुगतान|भुगतान करें|पे करें|खरीदें|ख़रीदें|ऑर्डर करें|हटाएं|हटाएँ|मिटाएं|मिटाएँ|पुष्टि करें|स्वीकार करें|कॉल करें|जवाब दें|ब्लॉक करें|" + // Hindi
        "पाठवा|हटवा|खरेदी करा|পাঠান|কিনুন|মুছুন|মুছে ফেলুন|নিশ্চিত করুন|মোকলো|" + // Marathi, Bengali
        "મોકલો|ચૂકવો|ખરીદો|કાઢી નાખો|அனுப்பு|செலுத்து|வாங்கு|நீக்கு|పంపు|పంపండి|చెల్లించండి|కొనండి|తొలగించు|తొలగించండి|" + // Gujarati, Tamil, Telugu
        "ಕಳುಹಿಸಿ|ಪಾವತಿಸಿ|ಖರೀದಿಸಿ|ಅಳಿಸಿ|അയയ്ക്കുക|പണമടയ്ക്കുക|വാങ്ങുക|ഇല്ലാതാക്കുക|" + // Kannada, Malayalam
        "إرسال|ارسال|دفع|ادفع|شراء|اشتر|حذف|تأكيد|نشر|قبول|اتصال|رد|حظر|بھیجیں|ادائیگی|خریدیں|حذف کریں|پرداخت|خرید|تأیید" // Arabic, Urdu, Persian

    private const val SECURITY_ELSEWHERE = "permitir|autorizar|instalar|desinstalar|autoriser|désinstaller|zulassen|erlauben|installieren|" +
        "deinstallieren|consenti|installa|disinstalla|toestaan|installeren|verwijder app|zezwól|zezwalaj|zainstaluj|odinstaluj|" +
        "разрешить|установить|дозволити|встановити|izin ver|yükle|izinkan|instal|pasang|cho phép|" +
        "अनुमति दें|इंस्टॉल करें|इंस्टॉल|অনুমতি দিন|ইনস্টল করুন|அனுமதி|நிறுவு|అనుమతించు|السماح|سماح|تثبيت|اجازه دادن|نصب"

    /** These languages write without spaces, so their words can only be looked for inside others. */
    private const val RISKY_UNSPACED = "发送|發送|传送|傳送|支付|付款|购买|購買|下单|下單|删除|刪除|转账|轉帳|转帐|确认|確認|发布|發佈|提交|订阅|訂閱|拨打|撥打|回复|回覆|同意|" +
        "送信|支払|購入|注文|削除|振込|投稿|返信|申し込|ブロック|보내기|전송|결제|구매|주문|삭제|송금|게시|동의|답장|차단|구독|" +
        "ส่ง|ชำระเงิน|จ่าย|ซื้อ|ลบ|โอน|ยืนยัน|โพสต์|ยอมรับ|บล็อก"
    private const val SECURITY_UNSPACED = "允许|允許|安装|安裝|授权|授權|卸载|解除安裝|許可|インストール|허용|설치|อนุญาต|ติดตั้ง"

    private fun wholeWords(words: String) = Regex("(?<![\\p{L}\\p{M}])($words)(?![\\p{L}\\p{M}])", RegexOption.IGNORE_CASE)

    private class Words(private val english: Regex, elsewhere: String, unspaced: String) {
        private val elsewhere = wholeWords(elsewhere)
        private val unspaced = Regex(unspaced)

        fun isIn(text: String) = english.containsMatchIn(latin(text)) || elsewhere.containsMatchIn(text) || unspaced.containsMatchIn(text)
        fun isAtStartOf(text: String) = english.matchesAt(latin(text), 0) || elsewhere.matchesAt(text, 0) || unspaced.matchesAt(text, 0)
    }

    /** Letters of other alphabets that look like Latin ones. With them "Pay" can be written so that no search finds it. */
    private val LOOKALIKES = (
        "\u0430a\u0435e\u043Eo\u0440p\u0441c\u0443y\u0445x\u0456i\u0455s\u0458j\u0501d\u04CFl\u04BBh\u051Bq\u051Dw" + // Cyrillic
            "\u0410A\u0412B\u0415E\u041AK\u041CM\u041DH\u041EO\u0420P\u0421C\u0422T\u0423Y\u0425X\u0406I\u0405S\u0408J" +
            "\u03BFo\u03B1a\u03B5e\u03B9i\u03BAk\u03BDv\u03C1p\u03C4t\u03C5u" + // Greek
            "\u0391A\u0392B\u0395E\u0397H\u0399I\u039AK\u039CM\u039DN\u039FO\u03A1P\u03A4T\u03A5Y\u03A7X\u0261g\u0131i"
        ).chunked(2).associate { it[0] to it[1] }

    /** [text] as an English reader would take it, whichever letters it is really made of. */
    internal fun latin(text: String): String {
        if (text.all { it in ' '..'~' }) return text
        val letters = Normalizer.normalize(text, Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        return letters.map { LOOKALIKES[it] ?: it }.joinToString("")
    }

    private val RISKY_ANYWHERE = Words(RISKY_WORDS, RISKY_ELSEWHERE, RISKY_UNSPACED)
    private val SECURITY_ANYWHERE = Words(SECURITY_WORDS, SECURITY_ELSEWHERE, SECURITY_UNSPACED)

    /** "Don't send" is harmless, but in "Don't wait, buy now" there is more to it. */
    private val REFUSAL = Regex("^(don.?t|do not|never|no|não|non|ne pas|nicht|niet|nie|не)\\s+\\p{L}+", RegexOption.IGNORE_CASE)
    private val COOKIES = Regex("^(accept|allow|reject)( all| necessary| optional)*( cookies)$|^accept all$", RegexOption.IGNORE_CASE)

    /** Spending money, where the amount matters as much as the button. */
    private val SPENDING = Regex(
        "\\b(pay|payment|buy|purchase|order|bid|check ?out|subscribe|renew|upgrade|top ?up|recharge|donate|transfer|send|confirm|book)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Longer names are list rows and message previews, where these words are just content, unless it is a real button. */
    private const val LONGEST_NAME = 40
    private const val LONGEST_UNSPACED_NAME = 12

    /** From Japanese kana to Chinese, and Korean. */
    private val WITHOUT_SPACES = 0x3040..0xD7AF

    fun looksRisky(label: String, isButton: Boolean = false): Boolean =
        mentions(RISKY_ANYWHERE, label, isButton) || changesSecurity(label, isButton) || (isButton && namesPrice(label))

    fun changesSecurity(label: String, isButton: Boolean = false): Boolean =
        mentions(SECURITY_ANYWHERE, label, isButton) || label.equals("installer", ignoreCase = true) // French for "install".

    /** Anything but the start of a long row is taken to be content. Its start still counts: "Confirm payment of ... to ...". */
    private fun mentions(words: Words, label: String, isButton: Boolean): Boolean {
        if (label.isEmpty() || COOKIES.matches(label)) return false
        val name = plain(label)
        if (isButton) return words.isIn(name)
        val title = if (name.length <= LONGEST_NAME) name else name.substringBefore(" | ")
        val longest = if (title.any { it.code in WITHOUT_SPACES }) LONGEST_UNSPACED_NAME else LONGEST_NAME
        return if (title.length <= longest) words.isIn(title) else words.isAtStartOf(title)
    }

    /** In ordinary letters, without a refusal at the start. */
    private fun plain(label: String) = REFUSAL.replace(Normalizer.normalize(label, Normalizer.Form.NFKC), "")

    /**
     * App stores put just the price on the button that buys, and "Keep the plan for €89" doesn't say that it costs something
     * in any other way. Longer names are products and offers to look at.
     */
    private fun namesPrice(label: String) = label.length <= LONGEST_NAME && PRICE.containsMatchIn(label)

    private val PRICE = Regex("$CURRENCY\\.? ?\\d|\\d ?$CURRENCY", RegexOption.IGNORE_CASE)

    /** Buttons that say nothing about what they do, because they answer a question that is next to them. */
    private val PLAIN_YES = wholeWords(
        "ok|okay|yes|yeah|sure|continue|proceed|go ahead|i understand|sí|si|oui|continuer|ja|weiter|fortfahren|sim|continuar|sì|continua|" +
            "doorgaan|tak|да|продолжить|evet|tamam|ya|có|हाँ|हां|ठीक है|ठीक|जारी रखें|হ্যাঁ|ঠিক আছে|ஆம்|சரி|అవును|సరే|نعم|موافق|" +
            "是|是的|好|好的|确定|確定|继续|繼續|はい|続行|확인|예|네|계속|ใช่|ตกลง",
    )

    fun isPlainYes(label: String): Boolean = label.length <= LONGEST_NAME && PLAIN_YES.matchesAt(label, 0)

    /** Fewer than for buttons, because around a harmless "Continue" there may be a whole paragraph. */
    private const val GRAVE = "delet(e|es|ed|ing)|eras(e|es|ed|ing)|remov(e|es|ed|ing)|pay|payment|paid|purchase|buy|charged?|subscribe|" +
        "subscription|free trial|transfer|donate|donation|send|sent|publish|post (this|it|now)|place (an? |your |the |this )?order|" +
        "confirm (your |the |this )?(order|booking)|cancel (\\w+ )?(order|booking|subscription|plan|membership|appointment|reservation|ride|trip)|" +
        "discard|reset|wipe|clear (all|data|storage|history|cache)|deactivate|log ?out|sign ?out|unsubscribe|leave (the |this )?\\w+|block|" +
        "submit|overwrite|replace|can(.?t|not| not) be undone|permanently|lose (all|any|your|unsaved)|" +
        "(make|place|start) (a |an |this |the )?(\\w+ )?call|call \\W*\\d+|legally binding"

    private val GRAVE_ANYWHERE = Words(Regex("\\b($GRAVE)\\b", RegexOption.IGNORE_CASE), RISKY_ELSEWHERE, RISKY_UNSPACED)

    /** True when saying yes to [question] would do something risky. */
    fun asksRisky(question: String): Boolean = GRAVE_ANYWHERE.isIn(question) || asksSecurity(question)

    fun asksSecurity(question: String): Boolean = SECURITY_ANYWHERE.isIn(question)

    fun isSameQuestion(asked: String, now: String): Boolean = sameLabel(asked, now) && amounts(asked) == amounts(now)

    // --- What the app's code calls a button ---

    private val RISKY_CODE = setOf(
        "send", "pay", "buy", "checkout", "subscribe", "delete", "remove", "erase", "publish", "dial", "donate", "unsubscribe", "logout", "wipe",
    )
    private val SECURITY_CODE = setOf("allow", "grant", "permit", "install", "uninstall")

    /** Each of these can also be a thing, so they count only for what is called a button. */
    private val RISKY_THINGS = setOf("payment", "purchase", "order", "transfer", "post", "reply", "call")

    /** Harmless in many places, such as choosing a date. */
    private val CONFIRMING = setOf("submit", "confirm", "accept", "approve")

    private val BUTTON = setOf("btn", "button", "fab", "action", "cta", "icon", "ic")

    /** Words in such names that say nothing about what the thing does. */
    private val FILLER = BUTTON + setOf(
        "image", "img", "iv", "view", "container", "layout", "compose", "composer", "draft", "chat", "message", "msg", "sms", "mms", "mail",
        "email", "conversation", "comment", "now", "main", "primary", "bar", "footer", "bottom", "menu", "click", "wrapper", "the", "my",
        "permission", "voice", "video",
    )

    /** For the cross in a text field, which Chrome's own code calls "delete button". */
    fun emptiesField(label: String): Boolean = EMPTIES_FIELD.matches(label.trim())

    private val EMPTIES_FIELD = Regex("(clear|erase) (the )?(input|text|query|search|search (text|field|box|query)|text field|field)", RegexOption.IGNORE_CASE)

    /** @param hasLabel whether it says what it is on the screen as well. */
    fun isRiskyCodeName(name: String, hasLabel: Boolean): Boolean =
        isSecurityCodeName(name) || isAbout(name, if (hasLabel) RISKY_CODE else RISKY_CODE + CONFIRMING)

    fun isSecurityCodeName(name: String): Boolean = isAbout(name, SECURITY_CODE)

    /** Only if there is nothing else in it: a "payment history row" pays nothing. */
    private fun isAbout(name: String, verbs: Set<String>): Boolean {
        val words = name.split(' ').filter { it.isNotEmpty() }
        val things = if (words.any { it in BUTTON } && verbs !== SECURITY_CODE) RISKY_THINGS else emptySet()
        return words.any { it in verbs || it in things } && words.all { it in verbs || it in things || it in FILLER }
    }

    /** The words in a name such as "com.example:id/btnSendMessage". Empty if it is only a code, or was taken out of the app. */
    fun codeName(viewId: String?): String {
        val id = viewId?.substringAfter(":id/")?.take(LONGEST_CODE_NAME) ?: return ""
        if ("obfuscated" in id || "removed)" in id) return ""
        val words = id.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ").split(Regex("[^A-Za-z]+")).filter { it.isNotEmpty() }
        return words.joinToString(" ").lowercase().takeIf { words.any { word -> word.length >= 3 } }.orEmpty()
    }

    private const val LONGEST_CODE_NAME = 60

    /** Ignores digits and punctuation, which keep changing in things like timers and unread counts, unless there is nothing else. */
    fun sameLabel(a: String, b: String): Boolean {
        val letters = a.filter(Char::isLetter)
        return if (letters.isEmpty()) a == b else letters == b.filter(Char::isLetter)
    }

    /** True if the owner's yes to pressing [approved] also covers [now]. For payments the amount has to be the same too. */
    fun isStillApproved(approved: String, now: String): Boolean =
        if (SPENDING.containsMatchIn(approved) || mentionsMoney(approved)) approved == now else sameLabel(approved, now)

    fun isSpending(label: String): Boolean = SPENDING.containsMatchIn(label)

    private const val CURRENCY = "(\\p{Sc}|\\b(rs|inr|usd|eur|gbp|aud|cad|aed|sgd|chf|jpy)\\b)"
    private val MONEY = Regex(CURRENCY, RegexOption.IGNORE_CASE)

    fun mentionsMoney(text: String): Boolean = MONEY.containsMatchIn(text)

    /** Without a currency, times, countdowns and the like don't count, because they are always changing. */
    private val NUMBER = Regex(
        "$CURRENCY\\.? ?\\d[\\d.,]*|(?<![\\d:.,])\\d[\\d.,]*+(?!:\\d)" +
            "(?! ?(s|secs?|seconds?|m|mins?|minutes?|h|hrs?|hours?|days?|left|people|viewers?|viewing|views|others)\\b)( ?$CURRENCY)?",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The numbers in [text] that may be an amount of money. A currency isn't needed for that: some apps show it apart from
     * the number, or leave it out.
     */
    fun amounts(text: String): List<String> = NUMBER.findAll(text).map { it.value.trimEnd('.', ',') }.toList()

    private val OWNER_ONLY = Regex(
        "(^|\\.)(permissioncontroller|packageinstaller|securitypermission|permissionmanager|vpndialogs|credentialmanager|certinstaller|keychain)$|" +
            "^com\\.lbe\\.security\\.miui$",
    )

    /** Screens where Android asks the owner to grant trust. No app should answer those, so the agent never touches them. */
    fun isOwnerOnly(packageName: String): Boolean = OWNER_ONLY.containsMatchIn(packageName)

    // --- Web addresses ---

    private val SEARCH_ENGINES = setOf("google.com", "bing.com", "duckduckgo.com")

    /** Google then opens the first result, and DuckDuckGo what follows a "!" or "\\", instead of showing a list. */
    private val LUCKY = Regex("(^|&)btnI|(^|&)q=(.*([+ ]|%20))?(!|%21|\\\\|%5C)", RegexOption.IGNORE_CASE)

    private val ANOTHER_ADDRESS = Regex("(/|%(25){0,50}2F){2}|https?(:|%(25){0,50}3A)|%(25){50}|=www\\.", RegexOption.IGNORE_CASE)

    /** Not the parts of an email address, and not file names such as notes.zip, although those endings exist for sites too. */
    private val NAMED_SITE = Regex("(?<![@\\w.-])[a-z0-9-]+(\\.[a-z0-9-]+){0,9}\\.(?!(zip|mov|md|py|sh|pl|rs|ps)\\b)[a-z0-9-]+(?![\\w.-]*@)")

    /**
     * True for a site that isn't in what the owner said. Something on screen could trick the model into opening an address
     * that carries what it has seen to a stranger.
     */
    fun isUnexpectedSite(url: String, ownersWords: String): Boolean {
        val uri = parse(url) ?: return true
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return true
        val leadsOn = LUCKY.containsMatchIn(uri.rawQuery.orEmpty())
        if (host in SEARCH_ENGINES && uri.path.orEmpty() in setOf("", "/", "/search") && !leadsOn) return false
        // Many sites pass visitors on to an address that is part of their own, and with it whatever that carries.
        val carriesAnother = ANOTHER_ADDRESS.containsMatchIn(uri.rawPath.orEmpty() + "?" + uri.rawQuery.orEmpty())
        if (carriesAnother && !isOwnersAddress(url, ownersWords)) return true
        val said = ownersWords.lowercase()
        val named = NAMED_SITE.findAll(said).map { it.value.removePrefix("www.") } +
            WELL_KNOWN.asSequence().filter { (name, _) -> Regex("(?<![\\p{L}\\p{N}])$name(?![\\p{L}\\p{N}])").containsMatchIn(said) }.flatMap { it.value }
        return named.none { host == it || host.endsWith(".$it") }
    }

    /**
     * Sites that people call by their name alone. Only these: otherwise any word of a task would do, and a stranger can
     * register most words with some ending or other.
     */
    private val WELL_KNOWN: Map<String, List<String>> = listOf(
        "wikipedia" to "wikipedia.org", "wiktionary" to "wiktionary.org", "wikihow" to "wikihow.com",
        "youtube" to "youtube.com", "reddit" to "reddit.com", "github" to "github.com", "stack ?overflow" to "stackoverflow.com",
        "imdb" to "imdb.com", "netflix" to "netflix.com", "spotify" to "spotify.com", "goodreads" to "goodreads.com",
        "linkedin" to "linkedin.com", "instagram" to "instagram.com", "facebook" to "facebook.com", "pinterest" to "pinterest.com",
        "twitter" to "twitter.com x.com", "gmail" to "mail.google.com", "google maps" to "maps.google.com",
        "google news" to "news.google.com", "google translate" to "translate.google.com",
        "bbc" to "bbc.com bbc.co.uk", "cnn" to "cnn.com", "new york times" to "nytimes.com", "the guardian" to "theguardian.com",
        "tripadvisor" to "tripadvisor.com tripadvisor.in tripadvisor.co.uk", "airbnb" to "airbnb.com airbnb.co.in airbnb.co.uk",
        "flipkart" to "flipkart.com", "irctc" to "irctc.co.in", "makemytrip" to "makemytrip.com", "zomato" to "zomato.com",
        "swiggy" to "swiggy.com", "walmart" to "walmart.com", "etsy" to "etsy.com",
        "amazon" to "amazon.com amazon.in amazon.co.uk amazon.de amazon.fr amazon.it amazon.es amazon.nl amazon.ca amazon.com.au amazon.co.jp amazon.com.br amazon.com.mx",
        "ebay" to "ebay.com ebay.in ebay.co.uk ebay.de ebay.fr ebay.it ebay.es ebay.ca ebay.com.au",
    ).associate { (name, sites) -> name to sites.split(' ') }

    /** True for an address that the owner gave in full, so that nothing on screen can have added to it. */
    fun isOwnersAddress(url: String, ownersWords: String): Boolean {
        fun bare(address: String): String {
            val rest = address.replace(Regex("^https?://", RegexOption.IGNORE_CASE), "").trimEnd('/', '.', ',', ';', ':', '!', '?', ')')
            val site = rest.takeWhile { it != '/' }
            return site.lowercase() + rest.drop(site.length)
        }
        val address = bare(url.trim())
        return '.' in address && ownersWords.split(Regex("[\\s\"'“”‘’(<>]+")).any { bare(it) == address }
    }

    /** True if there is nothing in [text] that the owner didn't say first. */
    fun isOwnersOwn(text: String, ownersWords: String): Boolean {
        val said = ownersWords.lowercase()
        val known = WORD.findAll(said).map { it.value }.toSet()
        return text.lowercase().trim() in said || WORD.findAll(text.lowercase()).all { it.value in known }
    }

    private val WORD = Regex("[\\p{L}\\p{M}\\p{N}]+")

    /** The name of the site that [url] is on, or null if it can't be told. */
    fun siteOf(url: String): String? = parse(url)?.host?.lowercase()?.removePrefix("www.")

    /** Models write searches with spaces and other characters that a browser would put right by itself. */
    private val UNENCODED = Regex("[ \"<>^`{|}]|%(?![0-9A-Fa-f]{2})")

    private fun parse(url: String): URI? = try {
        URI(url.trim().replace(UNENCODED) { "%%%02X".format(it.value[0].code) })
    } catch (_: URISyntaxException) {
        null
    }

    /** Where an address leads. Of a long name only the end is kept, because that is the part that says whose site it is. */
    fun siteName(url: String): String {
        val name = parse(url)?.host ?: url.substringAfter("://").takeWhile { it !in "/\\?#" }
        val host = try {
            if (name.length > LONGEST_HOST) name else IDN.toASCII(name) // Foreign letters can look just like the ones in a well-known name.
        } catch (_: IllegalArgumentException) {
            name
        }
        if (host.length <= LONGEST_SITE) return host
        // Starts at a whole part of the name, unless the last two don't even fit.
        val parts = host.takeLast(LONGEST_SITE + 1).substringAfter('.')
        return "…" + if ('.' in parts) parts else host.takeLast(LONGEST_SITE)
    }

    private const val LONGEST_SITE = 26
    private const val LONGEST_HOST = 253 // No site has a longer name, and some versions of Java can't convert one.
    private val SCHEME = Regex("^(([a-z][a-z0-9+.-]*)://|(javascript|data|file|intent|content|about|view-source|blob):)", RegexOption.IGNORE_CASE)

    /** Browsers don't mind how many slashes follow, or none. */
    private val WEB_SCHEME = Regex("^(https?):[/\\\\]*", RegexOption.IGNORE_CASE)

    /** Characters that browsers read as a dot in a site's name. */
    private val DOTS = Regex("[\u3002\uFF0E\uFF61]")

    /** The address that a browser would open for [text] typed in its address bar, or null if it would search for it. */
    fun typedAddress(text: String): String? {
        val typed = text.filterNot { it in "\r\n\t" }.trim().replace(DOTS, ".").replace(WEB_SCHEME) { it.groupValues[1] + "://" }
        val scheme = SCHEME.find(typed)?.value.orEmpty()
        val rest = typed.removePrefix(scheme)
        val host = rest.takeWhile { it !in "/?#" }.trim()
        if (scheme.isEmpty() && (host.isEmpty() || host.any(Char::isWhitespace))) return null
        val isAddress = scheme.isNotEmpty() || host.any { it in ".:%@\\" } || rest.startsWith("$host/")
        return if (!isAddress) null else if (scheme.isEmpty()) "https://$rest" else typed
    }

    /** Something around a page in a browser. [codeName] is what the browser's own code calls it. */
    class Control(val label: String, val codeName: String, val isField: Boolean)

    /**
     * The address of the page that a browser shows, or null if that isn't clear. The title of a page, which can stand right
     * next to it, may be made to look like the address of another site, and so may a shortcut or the name of a tab.
     */
    fun shownAddress(controls: List<Control>): String? {
        fun addressIn(it: Control) = typedAddress(it.label.removePrefix("hint: "))?.takeIf { '.' in it || "localhost" in it }
        val bars = controls.filter { isAddressBar(it.codeName) }.ifEmpty { controls.filter { it.isField } }
        return if (bars.isNotEmpty()) bars.firstNotNullOfOrNull(::addressIn) else controls.mapNotNull(::addressIn).distinct().singleOrNull()
    }

    private fun isAddressBar(codeName: String): Boolean {
        val words = codeName.split(' ')
        return "url" in words || "omnibar" in words || words.any { it.startsWith("address") } || ("location" in words && "bar" in words)
    }

    // --- Typing ---

    /** Payment card numbers have 13 to 19 digits, perhaps in groups of three or more, and pass the Luhn checksum. */
    fun hasCardNumber(text: String): Boolean {
        val groups = Regex("\\d{3,}").findAll(text).toList()
        for (first in groups.indices) {
            var digits = ""
            for (i in first until groups.size) {
                if (i > first && !isGap(text.substring(groups[i - 1].range.last + 1, groups[i].range.first))) break
                digits += groups[i].value
                if (digits.length > 19) break
                if (digits.length >= 13 && passesLuhn(digits)) return true
            }
        }
        return false
    }

    private fun isGap(between: String) = between.length <= 3 && between.all { it.isWhitespace() || it in ".-\u2013\u00B7" }

    private fun passesLuhn(digits: String): Boolean {
        if (digits.all { it == '0' }) return false
        val sum = digits.reversed().mapIndexed { i, c ->
            val digit = c.digitToInt()
            if (i % 2 == 0) digit else (digit * 2).let { if (it > 9) it - 9 else it }
        }.sum()
        return sum % 10 == 0
    }

    private const val SECRETS = "password|passcode|passphrase|otp|one[- ]time (code|password|pin)|(verification|security|2fa|recovery|backup) codes?|" +
        "cvv|cvc|card number|(upi |atm |card )?m?pin(?! ?code)|seed phrase|recovery phrase|private key"
    private val SECRET = Regex("\\b($SECRETS)\\b", RegexOption.IGNORE_CASE)

    /** True for a question, or the name of a field, that is about something only the owner should ever type. */
    fun isAboutSecret(text: String): Boolean = SECRET.containsMatchIn(text)

    private val SIGN_IN = Regex("\\b(sign(ing)?|log(ging)?)[ -]?in\\b|\\b(login|credentials?)\\b", RegexOption.IGNORE_CASE)

    fun isAboutSigningIn(text: String): Boolean = isAboutSecret(text) || SIGN_IN.containsMatchIn(text)

    private val CODE = wholeWords(
        "code|otp|passcode|tan|pin|código|codigo|codice|kod|код|कोड|ओटीपी|কোড|رمز|mã",
    )
    private val CODE_UNSPACED = Regex("验证码|驗證碼|認証コード|確認コード|인증번호|รหัส")

    /** Codes that aren't secret. */
    private val OTHER_CODE = Regex("\\b(zip|postal|post|pin|area|country|promo|promotion|discount|coupon|voucher|bar|qr|dress|source)[- ]?code\\b", RegexOption.IGNORE_CASE)
    private val DIGITS = Regex("(?<![\\d.,:/])(\\d{3}[- ]\\d{3}|\\d{4,8})(?![\\d/:]|[.,]\\d)")

    /** Which are on almost every page. */
    private val YEAR = Regex("19[5-9]\\d|20[0-4]\\d")

    fun isAboutCode(text: String): Boolean = text.replace(OTHER_CODE, "").let { CODE.containsMatchIn(it) || CODE_UNSPACED.containsMatchIn(it) }

    /**
     * What may be one-time codes among the [labels] on a screen, without spaces. Someone who asks for one is most likely
     * trying to get into an account.
     */
    fun oneTimeCodes(labels: List<String>): Set<String> {
        val about = labels.filter(::isAboutCode)
        if (about.isEmpty()) return emptySet()
        // Some apps show the code by itself, in large digits.
        return (about.flatMap { DIGITS.findAll(it).map(MatchResult::value) } + labels.filter(DIGITS::matches))
            .filterNot(YEAR::matches).map(::withoutGaps).toSet()
    }

    /** Which of [codes] are in [text], if they aren't part of the owner's [task]. */
    fun codesIn(text: String, codes: Set<String>, task: String): List<String> {
        val typed = withoutGaps(text)
        val said = withoutGaps(task)
        // Four digits turn up by chance in any longer number, such as a phone number.
        fun isIn(text: String, code: String) = code in text && (code.length >= 6 || Regex("(?<!\\d)$code(?!\\d)").containsMatchIn(text))
        return codes.filter { isIn(typed, it) && it !in said }
    }

    private fun withoutGaps(text: String) = text.replace(Regex("(?<=\\d)[- ](?=\\d)"), "")

    private val SEARCH = Regex("\\b(search|find)\\b", RegexOption.IGNORE_CASE)

    fun isSearchField(name: String): Boolean = SEARCH.containsMatchIn(name)

    /**
     * False only when the keyboard's enter key seems to do something harmless: search, go to the next field or start a
     * new line. Many web pages send on enter without saying so.
     *
     * @param options the field's imeOptions, or null when Android doesn't tell.
     */
    fun enterMaySend(options: Int?, onWebPage: Boolean, fieldName: String): Boolean = when {
        options == null -> !isSearchField(fieldName)
        options and EditorInfo.IME_MASK_ACTION in HARMLESS_ENTER -> false
        options and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_SEND -> true
        else -> (onWebPage || options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0) && !isSearchField(fieldName)
    }

    private val HARMLESS_ENTER = setOf(
        EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_PREVIOUS, EditorInfo.IME_ACTION_DONE,
    )
}
