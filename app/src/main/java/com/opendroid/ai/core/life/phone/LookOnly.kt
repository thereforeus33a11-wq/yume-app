package com.opendroid.ai.core.life.phone

import kotlin.math.abs

/**
 * The look-only guard of her phone-time outings. She has no accounts of her own: the apps she
 * visits are his, logged in as him, so whatever acts in them acts as him. She may open, scroll,
 * tap into a post, a video, a profile or its comments, go back, switch tabs, search with her own
 * words and watch. She may not like, follow, subscribe, comment, reply, post, message, share,
 * save to his account, download, report, block, change his settings, or open his own
 * inbox, notifications or profile. Every tap of hers is put to [tap] before it is made, and
 * every text to [typing]: what is refused is never tapped, never typed, and she is told so. 1.0.28: what
 * would act in public as him ([HELD]) is held as a draft for him to approve, never done.
 *
 * A control is known by what it says of itself (its text or its description), by what is inside
 * it where it is a small button, and by its view id ("row_feed_button_like"), in the major apps
 * and with a list for every app, in English and Japanese. The lists lean toward refusing: a
 * false refusal costs her one tap, a false pass would act as him. A small button that says
 * nothing at all is not tapped either: nothing can tell what it does.
 *
 * [gate] reads a whole screen for a permission or an install: such a screen ends her outing at once.
 * A sign-in, a payment and a password box do not (1.0.18).
 *
 * Pure: it reads [ScreenNode]s and [Screen]s, and a test can run every case.
 */
object LookOnly {

    /** What a refused tap or text would have been, in the words she is told. */
    enum class Act(val words: String) {
        LIKE("a like or a dislike"),
        FOLLOW("a follow or an unfollow"),
        SUBSCRIBE("a subscribe, a join or a reminder"),
        COMMENT("writing a comment"),
        REPLY("a reply"),
        POST("a post, a repost or a quote"),
        MESSAGE("his messages"),
        SHARE("a share or a send"),
        SAVE("a save, a bookmark or a playlist of his"),
        BUY("buying something"),
        GIFT("a gift, a tip or coins"),
        DOWNLOAD("a download"),
        VOTE("a vote or an award"),
        CREATE("making something to post"),
        SETTINGS("his settings or his account"),
        ACCOUNT("a choice on his account: report, block, mute, hide or not interested"),
        HIS_OWN("his own inbox, notifications or profile"),
        GATE("a permission or an install"),
        TYPING("typing anywhere but a search box"),
        PASSWORD("a password field"),
        UNLABELED("a button that says nothing, so i cannot tell what it does"),

        /** 1.0.16: in his phone's Settings, what is consent or his lock, or cannot be undone. */
        CONSENT("a permission, his screen lock or security, or wiping or uninstalling something"),

        /** 1.0.28: a new account, or signing in or up anywhere. */
        SIGN_UP("making an account, or signing in or up")
    }

    sealed class Verdict {
        data object Allowed : Verdict()
        data class Refused(val act: Act) : Verdict()
    }

    /** What she is told of a refused tap: what it would have been, and why it is not made. */
    fun told(act: Act): String =
        if (act in HELD) com.opendroid.ai.core.life.HerDrafts.told(act.words)
        else if (act == Act.CONSENT || act == Act.GATE) "not tapped: that would be ${act.words}. permissions, his lock and what cannot be undone are his to answer himself"
        else "not tapped: that would be ${act.words}"

    /**
     * What stays his on his phone (1.0.18): a permission, an install, his screen lock or security,
     * and what cannot be undone. A buy, a gift, a sign-in and a password box are hers, as a like
     * and a follow already were.
     */
    val HIS: Set<Act> = setOf(Act.GATE, Act.CONSENT)

    /**
     * 1.0.28: what would act in public as him, spend, or touch his accounts: never tapped or typed, each held as a
     * draft for him to approve ([com.opendroid.ai.core.life.HerDrafts]) and never done from it (changed on purpose:
     * 1.0.16 to 1.0.27 let her tap these as him).
     */
    val HELD: Set<Act> = setOf(
        Act.LIKE, Act.FOLLOW, Act.SUBSCRIBE, Act.COMMENT, Act.REPLY, Act.POST, Act.MESSAGE, Act.SHARE, Act.SAVE,
        Act.BUY, Act.GIFT, Act.DOWNLOAD, Act.VOTE, Act.CREATE, Act.SETTINGS, Act.ACCOUNT, Act.TYPING, Act.PASSWORD, Act.SIGN_UP
    )

    /** A button that makes an account or signs in or up, in English and Japanese. */
    private val SIGN_UP_LABEL = Regex(
        """(?i)^\s*(sign\s*up|sign\s*in|log\s*in|login|create (an |new |your )?account|register|join now|get started|continue with (google|apple|facebook|email|phone)|""" +
            """新規登録|アカウント(を)?作成|登録する|ログイン|サインイン|サインアップ)(?![A-Za-z])"""
    )

    /** Whether [node] makes an account or signs in or up. */
    fun signsUp(node: ScreenNode): Boolean = wordsOf(node).any { SIGN_UP_LABEL.containsMatchIn(it.trim()) }

    /** His phone's own Settings apps: hers to change through, all but [SETTINGS_HIS] (1.0.16). */
    val SETTINGS_PACKAGES: Set<String> = setOf("com.android.settings", "com.samsung.android.settings")

    /**
     * In his phone's Settings, what stays his: the permission and special-access screens (Android's consent), his screen
     * lock, passwords, biometrics and security, developer options, and what cannot be undone (a reset, wiping an app's
     * data, an uninstall). Every other setting (sound, display, wifi, bluetooth, wallpaper, do not disturb...) is hers.
     */
    private val SETTINGS_HIS = Regex(
        """(?i)\b(permission|permissions|special app access|accessibility|device admin|admin apps|install unknown|unknown apps|""" +
            """display over|appear on top|notification access|usage access|modify system|all files access|""" +
            """security|screen lock|lock screen|password|passkey|pin\b|pattern|fingerprint|face unlock|biometric|""" +
            """developer|usb debugging|reset|erase|factory|wipe|uninstall|clear storage|clear data|delete all|""" +
            """google account|accounts|sign out|remove account|find my)""")

    /** A tap in his phone's Settings that is his: consent, his lock, or what cannot be undone. */
    fun settingsHis(node: ScreenNode, screen: Screen): Boolean =
        screen.packageName in SETTINGS_PACKAGES && (SETTINGS_HIS.containsMatchIn(node.shownLabel) || node.password)

    /** Whether a tap on [node] may be made: refused only where it would be one of [HIS]. */
    fun tap(node: ScreenNode, screen: Screen, app: HisApps.App? = null, asTab: Boolean = false): Verdict {
        if (settingsHis(node, screen)) return Verdict.Refused(Act.CONSENT)
        if (node.editable) return if (node.password) Verdict.Refused(Act.PASSWORD) else Verdict.Allowed
        if (signsUp(node)) return Verdict.Refused(Act.SIGN_UP)
        val strict = strict(node, screen, app, asTab)
        // 1.0.28: what acts in public as him is held as a draft as well as what is his (changed on purpose).
        return if (strict is Verdict.Refused && (strict.act in HIS || strict.act in HELD)) strict else Verdict.Allowed
    }

    /** What a tap on [node] would be, read the strict way (every act on his account named): [tap] lets through all but [HIS]. */
    fun actOf(node: ScreenNode, screen: Screen, app: HisApps.App? = null): Act? =
        (strict(node, screen, app) as? Verdict.Refused)?.act

    /**
     * Whether a tap on [node] may be made, on [screen]. With [asTab] it is a tab she named: a
     * feed tab such as "Following" or "Subscriptions" is a place to look where it is a real tab
     * ([isTab]: the bottom bar, a tab widget, or a row of tabs with one selected), while his
     * inbox, notifications and profile stay refused, and so does a view id that names an act.
     *
     * Each word the node has is read on its own (its text, its description, its hint): a "12K"
     * that is the text of a button described as "like this video" is the like it is. A small
     * button is read with what is inside it, and one whose words are only a count ("1.2K", "1万")
     * says nothing of what it does.
     */
    internal fun strict(node: ScreenNode, screen: Screen, app: HisApps.App? = null, asTab: Boolean = false): Verdict {
        if (node.password) return Verdict.Refused(Act.PASSWORD)
        // A search box is a place to look from; any other field is for writing.
        if (node.editable) return if (isSearchField(node)) Verdict.Allowed else Verdict.Refused(Act.TYPING)
        val words = wordsOf(node)
        val small = screen.share(node) < SMALL_SHARE
        val inside = if (small) partsOf(node.inside) else emptyList()
        if (hisOwn(node, screen, words + inside)) return Verdict.Refused(Act.HIS_OWN)
        // A view id that names an act is never let through, a tab's neither.
        actOfId(node.idName, app)?.let { return Verdict.Refused(it) }
        val feed = asTab && isTab(node, screen)
        // A big card is a post to open: a short word on it is its title, unless it is the word alone.
        val big = screen.share(node) >= BIG_SHARE
        for (word in words) {
            if (feed && feedTab(word)) continue
            actOfLabel(word, big = big)?.let { return Verdict.Refused(it) }
        }
        // A small button is what is inside it: the "Follow" text in a little box.
        for (part in inside) {
            if (feed && feedTab(part)) continue
            actOfLabel(part)?.let { return Verdict.Refused(it) }
        }
        if (small && (words + inside).none { !isCount(it) } && !knownViewing(node.idName)) return Verdict.Refused(Act.UNLABELED)
        return Verdict.Allowed
    }

    /** The words a node says of itself, each on its own: its text, its description, its hint. */
    fun wordsOf(node: ScreenNode): List<String> =
        listOf(node.text, node.desc, node.hint).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** What is inside a node, part by part. */
    private fun partsOf(inside: String): List<String> = inside.split('\n', '·', '|').map { it.trim() }.filter { it.isNotEmpty() }

    /** Words that are only a number or a count: "12K", "1.2万", "3,456". */
    fun isCount(words: String): Boolean = COUNT.matches(normal(words))

    /**
     * Whether [node] is a real tab: one of the bottom bar's, a tab widget by its class, or one of
     * a row of tabs at the top of the screen with one of them selected. A short button that sits
     * near the top (a "Follow" pill under a post's toolbar) is none.
     */
    fun isTab(node: ScreenNode, screen: Screen): Boolean =
        screen.tabs.any { it.bounds == node.bounds } || TAB_CLASS.containsMatchIn(node.className) || tabRow(screen).any { it.bounds == node.bounds }

    /**
     * The row of tabs at the top of [screen], left to right, or none: short-labelled tappables in
     * its top [TOP_BAR] on one line, at least two, one of them selected or a tab widget by its class.
     */
    fun tabRow(screen: Screen): List<ScreenNode> {
        val top = screen.tappable.filter {
            it.bounds.bottom <= screen.height * TOP_BAR && !it.editable && normal(it.shownLabel).let { l -> l.isNotEmpty() && l.length <= TAB_CHARS }
        }
        val rows = top.groupBy { node -> top.first { abs(it.bounds.centerY - node.bounds.centerY) <= maxOf(it.bounds.height, node.bounds.height) / 2f }.bounds }
        return rows.values
            .filter { row -> row.size >= 2 && row.any { it.selected || TAB_CLASS.containsMatchIn(it.className) } }
            .flatten()
            .sortedBy { it.bounds.left }
    }

    /**
     * What a press inside [target] must keep off, on [screen]: every other tappable node over it
     * or inside it (its like row, its follow pill, its avatar). One that holds the whole target
     * is the list or the card it is in, and is let be, unless the guard refuses it for an act: then
     * it may be drawn over the target and take the press, and the target is refused. So is one
     * with the very same bounds that the guard refuses: a press on it could land on either.
     */
    fun keepOff(target: ScreenNode, screen: Screen, app: HisApps.App? = null): KeepOff {
        val boxes = ArrayList<Box>()
        for (other in screen.tappable) {
            if (other == target || !other.bounds.overlaps(target.bounds)) continue
            if (other.bounds.contains(target.bounds)) {
                // Read the strict way: a control drawn over all of what she means to press could take the press by accident,
                // whatever it is. Pressing that control itself, on purpose, is [tap]'s to allow (1.0.16).
                val verdict = if (other.editable && target.editable) Verdict.Allowed else strict(other, screen, app)
                // 1.0.18: a buy, a gift or a password box may take the press; a permission or an install still may not.
                (verdict as? Verdict.Refused)?.takeIf { it.act != Act.UNLABELED || other.bounds == target.bounds }?.let { return KeepOff.Refused(it.act) }
                continue
            }
            boxes += other.bounds
        }
        return KeepOff.Boxes(boxes)
    }

    /** What a press inside a target keeps off, or why the target may not be pressed at all. */
    sealed class KeepOff {
        data class Boxes(val boxes: List<Box>) : KeepOff()
        data class Refused(val act: Act) : KeepOff()
    }

    /** The tappable node a press at [x], [y] lands on, on [screen]: the smallest that holds the point, or null. */
    fun under(x: Double, y: Double, screen: Screen): ScreenNode? =
        screen.tappable.filter { it.bounds.contains(x, y) }.minByOrNull { it.bounds.area }

    /**
     * Whether text may be typed into [node]: 1.0.28, only into a search box (changed on purpose: any box from 1.0.16).
     * A comment, a reply, a message, a post or a password is held as a draft for him; his lock in Settings stays his.
     */
    fun typing(node: ScreenNode, screen: Screen? = null): Verdict = when {
        screen != null && settingsHis(node, screen) -> Verdict.Refused(Act.CONSENT)
        node.password -> Verdict.Refused(Act.PASSWORD)
        node.editable && isSearchField(node) -> Verdict.Allowed
        else -> Verdict.Refused(Act.TYPING)
    }

    /** A field for search words: by its hint, its description, its view id or its class. */
    fun isSearchField(node: ScreenNode): Boolean {
        if (!node.editable || node.password) return false
        val said = listOf(node.hint, node.desc, node.idName, node.className).joinToString(" ").lowercase()
        // A field that holds words already is a search box by its id or class, not by what was typed.
        return SEARCH.containsMatchIn(said) || node.className.contains("SearchView") || node.className.contains("SearchAutoComplete")
    }

    /** A button that opens the search: "Search", 検索, a magnifier by its description or its id. */
    fun isSearchButton(node: ScreenNode): Boolean {
        if (!node.clickable || node.editable) return false
        val label = normal(node.label)
        if (label.isNotEmpty() && label.length <= SHORT_CHARS && SEARCH_BUTTON.containsMatchIn(label)) return true
        return label.isEmpty() && "search" in tokens(node.idName)
    }

    // ── Labels ──────────────────────────────────────────────────────────────────────────

    /**
     * The act a label names, or null when it names none (or names viewing, such as comments).
     * With [big] the label is a big card's: its own short words count only when there are at
     * most two of them ("Like", "Follow 12K"), so a title such as "keep it cute" opens the post.
     */
    fun actOfLabel(label: String, big: Boolean = false): Act? {
        val said = normal(label)
        if (said.isEmpty()) return null
        if (HEARTS.any { said.startsWith(it) }) return Act.LIKE
        if (said == "+") return Act.CREATE
        if (VIEWING.any { it.matches(said) }) return null
        val words = said.split(' ').size
        val short = said.length <= SHORT_CHARS && words <= (if (big) 2 else SHORT_WORDS)
        for (rule in RULES) {
            if ((short || rule.anyLength) && rule.pattern.containsMatchIn(said)) return rule.act
        }
        return null
    }

    /** The act a view id names ([idName], the part after ":id/"), or null. [app]'s own ids first. */
    fun actOfId(idName: String, app: HisApps.App? = null): Act? {
        if (idName.isBlank()) return null
        val parts = tokens(idName)
        // Opening comments is looking; writing one is not.
        if (parts.any { it in COMMENT_TOKENS } && parts.none { it in WRITING_TOKENS }) return null
        if (app != null && app.actIds.any { idName.equals(it, ignoreCase = true) }) {
            return parts.firstNotNullOfOrNull { ID_ACTS[it] } ?: Act.ACCOUNT
        }
        return parts.firstNotNullOfOrNull { ID_ACTS[it] }
    }

    /** A view id that names something to look at: a thumbnail, a picture, a title, a card. */
    private fun knownViewing(idName: String): Boolean = tokens(idName).any { it in VIEWING_TOKENS }

    /** His own inbox, notifications or profile: by any of its words, in the bottom bar or the top of the screen for a tab's word. */
    private fun hisOwn(node: ScreenNode, screen: Screen, words: List<String>): Boolean {
        val said = (words.ifEmpty { partsOf(node.inside) }).map { normal(it) }.filter { it.isNotEmpty() }
        if (said.isEmpty()) return false
        if (said.any { it in HIS_OWN_ANYWHERE || it.substringBefore(',').trim() in HIS_OWN_ANYWHERE }) return true
        val inBar = screen.inBottomBar(node) || node.bounds.bottom <= screen.height * TOP_BAR
        return inBar && said.any { it in HIS_OWN_TABS || it.substringBefore(',').trim() in HIS_OWN_TABS }
    }

    /** A tab that is a feed to look at, though its word could act elsewhere ("Following" on TikTok): "Following" or "Following, tab 1 of 3". */
    private fun feedTab(label: String): Boolean = normal(label).let { it in FEED_TABS || it.substringBefore(',').trim() in FEED_TABS }

    // ── A whole screen ──────────────────────────────────────────────────────────────────

    /** What a screen that is his to answer is. */
    enum class Gate(val words: String) {
        SIGN_IN("a sign-in or sign-up screen"),
        CHALLENGE("a check that he is a person"),
        PAYMENT("a payment screen"),
        PERMISSION("a permission or settings screen"),
        INSTALL("the store or an install screen"),

        /** His messages: a chat with its box to write in, or his inbox. Nothing of it is shown to her. */
        HIS_MESSAGES("his messages")
    }

    /** The screen is his to answer, and why, or null when it is a screen to look at. */
    fun gate(screen: Screen): Gate? {
        val front = screen.packageName
        when (front) {
            "com.android.vending", "com.google.android.packageinstaller", "com.android.packageinstaller" -> return Gate.INSTALL
            // 1.0.16: his phone's Settings is no gate any more (what is consent in it stays his, [settingsHis]).
            "com.google.android.permissioncontroller", "com.android.permissioncontroller" -> return Gate.PERMISSION
        }
        // 1.0.18: a sign-in, a payment, a captcha or a password box no longer ends it: she completes those herself.
        // 1.0.16: his messages are no gate any more: writing in them is hers to do or not.
        return null
    }

    // ── The tables ──────────────────────────────────────────────────────────────────────

    /** A label of this many characters and [SHORT_WORDS] words or fewer is a control's own word. */
    const val SHORT_CHARS = 32
    const val SHORT_WORDS = 5

    /** A clickable node covering less of the screen than this is a button, read with what is inside it. */
    const val SMALL_SHARE = 0.04

    /** A clickable node covering this much of the screen or more is a card: a post, a video, a thumbnail. */
    const val BIG_SHARE = 0.08

    /** The share of the screen's height at its top where an app's top bar and top tabs sit. */
    const val TOP_BAR = 0.16

    /** A label longer than this is a post's text, not a screen's control, when a whole screen is read. */
    private const val GATE_CHARS = 60

    private val HEARTS = listOf("♥", "❤", "♡", "💗", "💖", "🤍", "🖤", "💕")

    private class Rule(val act: Act, val pattern: Regex, val anyLength: Boolean)

    private const val B = """(?=$|[\s.,:;!?·…|()\[\]/\-]|\d)"""

    private fun en(act: Act, words: String, anyLength: Boolean = false) = Rule(act, Regex("""^(?:$words)$B"""), anyLength)

    private fun ja(act: Act, words: String, anyLength: Boolean = false) = Rule(act, Regex("""^(?:$words)"""), anyLength)

    /** Opening comments, replies or a post is looking: these labels are never refused. */
    private val VIEWING = listOf(
        Regex("""^(?:read or add comments?|comments?|view (?:all )?(?:\d[\d.,k万]* )?comments?|show comments?|open comments?|see comments?)(?:[\s.,:]+[\d.,k万]+(?: comments?)?)?$"""),
        Regex("""^[\d.,k万]+ comments?$"""),
        Regex("""^(?:view|show|see|hide) (?:\d+ )?(?:more )?repl(?:y|ies)$"""),
        Regex("""^(?:コメント|コメントを見る|コメントを表示|コメント一覧)(?:[\s:：]*[\d.,万]+(?:件)?)?$"""),
        Regex("""^(?:[\d,]+件の返信を表示|返信を表示|返信を見る)$""")
    )

    // The order matters only where two acts share a word; the first wins.
    private val RULES: List<Rule> = listOf(
        // Writing a comment, before the comments that are looking.
        en(Act.COMMENT, """add a comment|add comment|write a comment|leave a comment|post (?:a )?comment|comment as|say something|add a reply|write a reply""", anyLength = true),
        ja(Act.COMMENT, """コメントを追加|コメントする|コメントを書く|コメントを入力|コメントを投稿|コメントを残す""", anyLength = true),
        // A gift is sent: before the sends that share.
        en(Act.GIFT, """send (?:a )?gift|get coins|super (?:chat|thanks|sticker)|top up""", anyLength = true),
        en(Act.LIKE, """like (?:this|video|post|reel|comment|photo|tweet|track|song)|liked by|double tap to like|add a reaction|dislike this""", anyLength = true),
        // A rating on his profile (Netflix's thumbs, a star rating) moves his recommendations as a like does.
        en(Act.LIKE, """rate (?:the |this )?(?:show|movie|film|title|episode|series|song|track|album)|give (?:it )?a thumbs""", anyLength = true),
        en(Act.LIKE, """like|liked|likes|unlike|dislike|disliked|rate|rated|rate this|rate it|rating|ratings|i like this|i love this|love this|not for me|thumbs up|thumbs down"""),
        ja(Act.LIKE, """高く評価|低く評価|評価する|好みではない|好みじゃない""", anyLength = true),
        ja(Act.LIKE, """いいね|スキ|好き|大好き|評価"""),
        en(Act.SUBSCRIBE, """subscribe to|join (?:this )?channel|turn on notifications|notify me|remind me|set (?:a )?reminder""", anyLength = true),
        en(Act.SUBSCRIBE, """subscribe|subscribed|unsubscribe|join|joined|membership|become a member|sponsor"""),
        ja(Act.SUBSCRIBE, """チャンネル登録|登録済み|メンバーになる|メンバーシップ|通知をオン|通知を受け取る|リマインド""", anyLength = true),
        en(Act.FOLLOW, """follow back|follow @|add friend|send friend request""", anyLength = true),
        en(Act.FOLLOW, """follow|following|followed|unfollow|request|requested|connect"""),
        ja(Act.FOLLOW, """フォロー|友達追加|友だち追加|友達申請"""),
        en(Act.REPLY, """reply to""", anyLength = true),
        en(Act.REPLY, """reply|respond"""),
        ja(Act.REPLY, """返信|リプライ|リプ"""),
        en(Act.POST, """repost|reposted|retweet|retweeted|quote|quote post|tweet|post|publish|upload|share to (?:your )?story|add to (?:your )?story|compose|new post|new tweet|write a post|what's happening|whats happening"""),
        ja(Act.POST, """投稿|リポスト|リツイート|引用|ツイート|ポストする|新規投稿|ストーリーズに追加"""),
        en(Act.MESSAGE, """send (?:a )?message|direct message|message @""", anyLength = true),
        en(Act.MESSAGE, """message|messages|messenger|inbox|direct|dm|dms|chat|chats|mail|email|e-mail"""),
        ja(Act.MESSAGE, """メッセージ|受信箱|ダイレクト|チャット|トーク|メール"""),
        en(Act.SHARE, """share|shared|share post|share video|send|send post|send to|copy link|copy|forward|embed"""),
        ja(Act.SHARE, """シェア|共有|送信|送る|リンクをコピー|コピー|転送"""),
        en(Act.SAVE, """save to (?:playlist|collection)|add to (?:playlist|favou?rites|collection|queue|watch later|library)|watch later""", anyLength = true),
        // The lists of his streaming apps: Netflix's My List, Prime Video's and Disney+'s Watchlist, Crunchyroll's Crunchylists, Spotify's Liked Songs.
        en(Act.SAVE, """my list|add to (?:my )?list|remove from (?:my )?list|watchlist|watch list|add to watchlist|remove from watchlist|crunchylists?|add to liked songs|liked songs|save to (?:your )?library|add to close friends""", anyLength = true),
        en(Act.SAVE, """save|saved|unsave|bookmark|bookmarked|favou?rite|favou?rites|fav|collection|collections"""),
        ja(Act.SAVE, """マイリスト|ウォッチリスト|リストに追加|ライブラリに追加|お気に入りに追加|お気に入り登録""", anyLength = true),
        ja(Act.SAVE, """保存|ブックマーク|お気に入り|後で見る|再生リストに追加|コレクション|キープ"""),
        en(Act.BUY, """buy now|add to (?:cart|bag|basket)|shop now|check out|checkout|purchase|place order|pay now|get offer""", anyLength = true),
        en(Act.BUY, """buy|order|pay|rent|cart"""),
        ja(Act.BUY, """購入|今すぐ購入|買う|いますぐ買う|カートに入れる|カート|注文|支払|決済|レンタル|お買い物""", anyLength = true),
        // Whatever else is added to: a list, a story, a group, his account's.
        en(Act.SAVE, """add to""", anyLength = true),
        en(Act.GIFT, """gift|gifts|coins|coin|recharge|thanks|tip|tips|donate|donation|bits|cheer|stars"""),
        ja(Act.GIFT, """ギフト|コイン|チャージ|投げ銭|スーパーチャット|スパチャ|スーパーサンクス|応援する|サポートする""", anyLength = true),
        en(Act.DOWNLOAD, """download|downloaded|save video|save to device|offline"""),
        ja(Act.DOWNLOAD, """ダウンロード|オフライン|動画を保存"""),
        en(Act.VOTE, """vote|voted|upvote|upvoted|downvote|downvoted|award|give award"""),
        ja(Act.VOTE, """投票|アワード"""),
        en(Act.CREATE, """use (?:this )?sound|use template|go live|make your own|add story|new story|your story""", anyLength = true),
        en(Act.CREATE, """create|camera|record|duet|stitch|remix|effects|live studio"""),
        ja(Act.CREATE, """作成|カメラ|撮影|録画|ライブ配信|デュエット|リミックス|この音源を使う|サウンドを使う|テンプレートを使う""", anyLength = true),
        en(Act.SETTINGS, """edit profile|log out|logout|sign out|switch account|add account|account settings|privacy settings""", anyLength = true),
        en(Act.SETTINGS, """settings|setting|preferences|privacy"""),
        ja(Act.SETTINGS, """設定|プロフィールを編集|ログアウト|アカウント切り替え|アカウントを追加|プライバシー""", anyLength = true),
        en(Act.ACCOUNT, """not interested|don'?t recommend|see (?:less|fewer)|show (?:less|fewer)|less like this|hide post|mute account|mute @|block @|report (?:post|video|account|comment|this)""", anyLength = true),
        en(Act.ACCOUNT, """report|block|blocked|unblock|restrict|hide|delete|remove|edit|more options|options|menu"""),
        ja(Act.ACCOUNT, """興味なし|興味がない|おすすめに表示しない|表示を減らす|非表示|報告|通報|ブロック|ミュートする|制限|削除|編集|その他のオプション|メニュー""", anyLength = true),
        en(Act.GATE, """allow|install|update"""),
        ja(Act.GATE, """許可|インストール|アップデート""", anyLength = true)
    )

    /** His own places: refused wherever they are. */
    private val HIS_OWN_ANYWHERE = setOf(
        "notifications", "notification", "activity", "your activity", "your profile", "my profile", "profile picture of you",
        "通知", "お知らせ", "アクティビティ", "マイページ", "自分のプロフィール"
    )

    /** His own tabs: refused in a tab bar, at the bottom or the top of the screen. */
    private val HIS_OWN_TABS = setOf(
        "profile", "me", "you", "account", "my page", "library", "inbox", "messages",
        "プロフィール", "自分", "アカウント", "ライブラリ", "受信箱", "メッセージ", "マイ"
    )

    /**
     * Feed tabs whose word could act elsewhere: as a real tab she named, they are places to look.
     * Never the bare 「フォロー」 or "followed": that is the Follow button's own word.
     */
    private val FEED_TABS = setOf(
        "following", "subscriptions", "friends", "for you", "latest", "top", "explore", "discover",
        "フォロー中", "登録チャンネル", "友達", "おすすめ", "最新", "発見"
    )

    /** A tab's name is short. */
    const val TAB_CHARS = 24

    /** A tab widget by its class: TabLayout's TabView, a TabWidget, ActionBar's Tab; never a Table. */
    private val TAB_CLASS = Regex("""Tab(?!le)""")

    /** Only a number or a count. */
    private val COUNT = Regex("""^[\d.,]+\s*(?:k|m|b|万|千|億)?\+?\s*(?:件|回)?$""")

    private val ID_ACTS: Map<String, Act> = buildMap {
        for (t in listOf("like", "likes", "liked", "heart", "love", "dislike", "reaction", "react", "unlike")) put(t, Act.LIKE)
        for (t in listOf("follow", "following", "unfollow", "followbutton")) put(t, Act.FOLLOW)
        for (t in listOf("subscribe", "subscribed", "unsubscribe", "join", "membership", "sponsor", "reminder")) put(t, Act.SUBSCRIBE)
        for (t in listOf("reply", "replybutton")) put(t, Act.REPLY)
        for (t in listOf("compose", "composer", "tweet", "retweet", "repost", "quote", "publish", "upload")) put(t, Act.POST)
        for (t in listOf("inbox", "direct", "dm", "message", "messages", "messenger", "chat")) put(t, Act.MESSAGE)
        for (t in listOf("share", "reshare", "send", "forward")) put(t, Act.SHARE)
        for (t in listOf("save", "saved", "bookmark", "bookmarks", "favorite", "favourite", "favorites", "playlist", "watchlater", "collection")) put(t, Act.SAVE)
        for (t in listOf("buy", "purchase", "cart", "checkout", "payment", "pay")) put(t, Act.BUY)
        for (t in listOf("gift", "gifts", "coin", "coins", "recharge", "donate", "tip", "superchat")) put(t, Act.GIFT)
        for (t in listOf("download", "offline")) put(t, Act.DOWNLOAD)
        for (t in listOf("vote", "upvote", "downvote", "award")) put(t, Act.VOTE)
        for (t in listOf("create", "creation", "camera", "record", "duet", "stitch", "remix")) put(t, Act.CREATE)
        for (t in listOf("settings", "setting", "logout")) put(t, Act.SETTINGS)
        for (t in listOf("report", "block", "notinterested")) put(t, Act.ACCOUNT)
        for (t in listOf("notification", "notifications")) put(t, Act.HIS_OWN)
        for (t in listOf("install")) put(t, Act.GATE)
    }

    private val COMMENT_TOKENS = setOf("comment", "comments")
    private val WRITING_TOKENS = setOf("composer", "compose", "edittext", "edit", "input", "send", "post", "write", "reply")
    private val VIEWING_TOKENS = setOf(
        "thumbnail", "thumb", "image", "imageview", "photo", "picture", "media", "video", "player", "title", "card", "cell",
        "item", "row", "avatar", "author", "username", "name", "caption", "container", "content", "feed", "grid", "tile"
    )

    private val SEARCH = Regex("""search|検索|探す|さがす|query|find|搜索""")
    private val SEARCH_BUTTON = Regex("""^(?:search|open search|search button|検索|検索する|さがす|探す)$B""")

    private val SIGN_IN = Regex(
        """^(?:log in|login|sign in|sign up|create (?:an |new )?account|continue with (?:google|apple|facebook|phone|email)|enter (?:your )?password|forgot password|ログイン|サインイン|新規登録|アカウントを作成|パスワード)"""
    )
    private val CHALLENGE = Regex(
        """captcha|i'?m not a robot|confirm (?:you'?re|that you are) (?:a )?human|verify (?:it'?s you|you'?re human|your identity)|checkpoint|verification code|enter the code|security check|ロボットではありません|認証コード|本人確認|セキュリティチェック"""
    )
    private val PAYMENT = Regex(
        """^(?:payment method|add (?:a )?(?:card|payment)|card number|pay with|place order|confirm purchase|complete purchase|お支払い方法|支払い方法|カード番号|購入を確定|注文を確定)"""
    )
    private val MESSAGE_BOX = Regex("""^(?:message|send (?:a )?message|type a message|write a message|chat|メッセージ|チャット)|(?:^|\s|_)(?:message|messages|chat|dm|direct)(?:_|\s|$)""")
    private val INBOX_TITLES = setOf("messages", "inbox", "chats", "direct", "direct messages", "メッセージ", "受信箱", "チャット", "トーク")
    private val PAY_PACKAGES = listOf("com.samsung.android.spay", "com.google.android.apps.walletnfcrel", "com.paypal", "jp.ne.paypay")

    /** A label as the tables read it: lowercased, one line, the curly quote made plain, a count at the end kept. */
    internal fun normal(label: String): String =
        label.lowercase().replace('’', '\'').replace('，', ',').replace(Regex("""\s+"""), " ").trim()

    /** The words of a view id: "row_feed_button_like" and "rowFeedButtonLike" both give row, feed, button, like. */
    internal fun tokens(idName: String): List<String> =
        idName.replace(Regex("""([a-z])([A-Z])"""), "$1_$2").lowercase().split(Regex("""[^a-z]+""")).filter { it.isNotEmpty() }
}
