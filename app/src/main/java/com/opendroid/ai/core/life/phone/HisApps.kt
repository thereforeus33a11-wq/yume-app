package com.opendroid.ai.core.life.phone

/**
 * The apps of his she may visit on a phone-time outing (his screen, lent): the major social
 * and entertainment apps, by their package names, the words she may name them by (English,
 * Japanese and romaji), and how a screen of each moves. She has no accounts of her own: these
 * are his apps, logged in as him, and she only looks ([LookOnly]).
 *
 * Only an app in [ALL] that is installed on his phone can be opened. Messaging apps, his mail,
 * his photos, his camera, his browser, his bank and payment apps, the store and Settings are
 * not in it, and never are: they are his and nothing she is there to look at. A screen of
 * one of [GATE_PACKAGES] (the store, an installer, a permission dialog, a sign-in, a payment)
 * ends her outing at once: it is his to answer.
 */
object HisApps {

    /** How the screens of an app move under a finger. */
    enum class Shape {
        /** One video a screen, a swipe pages to the next: TikTok, Shorts, Reels. */
        PAGER,

        /** A list that scrolls and flings: Instagram's feed, X, Reddit. */
        FEED,

        /** A video app whose home is a list and whose videos play in place: YouTube, Twitch. */
        VIDEO,

        /** Shows and films; most of them hide their screen from pictures (FLAG_SECURE). */
        STREAMING
    }

    data class App(
        /** Her word for it in the log and her prompts: "tiktok". */
        val id: String,
        /** Its name as it is written: "TikTok". */
        val name: String,
        /** Its Android packages; the first installed one is opened. */
        val packages: List<String>,
        /** The words she may name it by, besides [id] and [name], lowercased. */
        val names: List<String>,
        val shape: Shape,
        /** It plays videos: a `watch` with words searches in it. */
        val videos: Boolean = shape != Shape.FEED,
        /**
         * The ends of view ids ("row_feed_button_like") of controls that act on his account in
         * this app, beyond what [LookOnly] reads off every app's labels.
         */
        val actIds: List<String> = emptyList()
    ) {
        /** Every word she may name it by, lowercased. */
        val words: List<String> get() = (listOf(id, name.lowercase()) + names).distinct()
    }

    val TIKTOK = App(
        "tiktok", "TikTok", listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go"),
        listOf("tik tok", "tt", "ティックトック", "ティクトク", "tikutoku", "tikkutokku"), Shape.PAGER
    )
    val YOUTUBE = App(
        "youtube", "YouTube", listOf("com.google.android.youtube"),
        listOf("yt", "you tube", "youtube shorts", "shorts", "ユーチューブ", "ようつべ", "yuutuubu", "youtuubu"), Shape.VIDEO,
        actIds = listOf("like_button", "dislike_button", "subscribe_button", "save_to_playlist_button", "offline_button", "share_button")
    )
    val INSTAGRAM = App(
        "instagram", "Instagram", listOf("com.instagram.android"),
        listOf("insta", "ig", "reels", "インスタ", "インスタグラム", "insuta", "insutaguramu"), Shape.FEED,
        videos = true,
        actIds = listOf(
            "row_feed_button_like", "row_feed_button_share", "row_feed_button_save", "like_button", "direct_share_button",
            "profile_header_follow_button", "inline_follow_button", "action_bar_inbox_button", "creation_tab", "clips_like_button"
        )
    )
    val X = App(
        "x", "X", listOf("com.twitter.android"),
        listOf("twitter", "ツイッター", "エックス", "tsuittaa", "tsuitta"), Shape.FEED,
        actIds = listOf("inline_like", "inline_retweet", "inline_reply", "inline_bookmark", "composer_write", "follow_button")
    )
    val THREADS = App("threads", "Threads", listOf("com.instagram.barcelona"), listOf("スレッズ", "surezzu"), Shape.FEED)
    val REDDIT = App("reddit", "Reddit", listOf("com.reddit.frontpage"), listOf("レディット", "redditto"), Shape.FEED)
    val PINTEREST = App("pinterest", "Pinterest", listOf("com.pinterest"), listOf("ピンタレスト", "pintaresuto"), Shape.FEED)
    val BLUESKY = App("bluesky", "Bluesky", listOf("xyz.blueskyweb.app"), listOf("bsky", "ブルースカイ", "burusukai"), Shape.FEED)
    val FACEBOOK = App("facebook", "Facebook", listOf("com.facebook.katana"), listOf("fb", "フェイスブック", "feisubukku"), Shape.FEED)
    val TUMBLR = App("tumblr", "Tumblr", listOf("com.tumblr"), listOf("タンブラー", "tanburaa"), Shape.FEED)
    val LEMON8 = App("lemon8", "Lemon8", listOf("com.bd.nproject"), listOf("lemon 8", "レモンエイト", "remoneito"), Shape.FEED)
    val PIXIV = App("pixiv", "pixiv", listOf("jp.pxv.android"), listOf("ピクシブ", "pikushibu"), Shape.FEED)
    val MERCARI = App("mercari", "Mercari", listOf("com.kouzoh.mercari"), listOf("メルカリ", "merukari"), Shape.FEED)
    val YAHOO_JAPAN = App("yahoo", "Yahoo! JAPAN", listOf("jp.co.yahoo.android.yjtop"), listOf("yahoo japan", "yahoo! japan", "ヤフー", "yafuu"), Shape.FEED)
    val SMARTNEWS = App("smartnews", "SmartNews", listOf("jp.gocro.smartnews.android"), listOf("smart news", "スマートニュース", "sumaatonyuusu"), Shape.FEED)
    val TWITCH = App("twitch", "Twitch", listOf("tv.twitch.android.app"), listOf("ツイッチ", "tsuicchi"), Shape.VIDEO)
    val NICONICO = App("niconico", "niconico", listOf("jp.nicovideo.android"), listOf("nico nico", "nicovideo", "ニコニコ", "ニコ動", "nikoniko", "nikodou"), Shape.VIDEO)
    val ABEMA = App("abema", "ABEMA", listOf("tv.abema"), listOf("abema tv", "abematv", "アベマ", "abema"), Shape.STREAMING)
    val TVER = App("tver", "TVer", listOf("jp.hamitv.hamiand1"), listOf("ティーバー", "tiibaa"), Shape.STREAMING)
    val NETFLIX = App("netflix", "Netflix", listOf("com.netflix.mediaclient"), listOf("ネットフリックス", "ネトフリ", "netofuri"), Shape.STREAMING)
    val PRIME_VIDEO = App("prime video", "Prime Video", listOf("com.amazon.avod.thirdpartyclient"), listOf("amazon prime", "prime", "プライムビデオ", "アマプラ", "amapura"), Shape.STREAMING)
    val DISNEY_PLUS = App("disney+", "Disney+", listOf("com.disney.disneyplus"), listOf("disney plus", "disney", "ディズニープラス", "dizuniipurasu"), Shape.STREAMING)
    val CRUNCHYROLL = App("crunchyroll", "Crunchyroll", listOf("com.crunchyroll.crunchyroid"), listOf("クランチロール"), Shape.STREAMING)
    val SPOTIFY = App("spotify", "Spotify", listOf("com.spotify.music"), listOf("スポティファイ", "supotifai"), Shape.FEED, videos = false)

    /** Every app she may visit, the most likely first: an app named by several of them goes to the first. */
    val ALL: List<App> = listOf(
        TIKTOK, YOUTUBE, INSTAGRAM, X, THREADS, REDDIT, PINTEREST, BLUESKY, FACEBOOK, TUMBLR, LEMON8, PIXIV, MERCARI,
        YAHOO_JAPAN, SMARTNEWS, TWITCH, NICONICO, ABEMA, TVER, NETFLIX, PRIME_VIDEO, DISNEY_PLUS, CRUNCHYROLL, SPOTIFY
    )

    /**
     * The apps whose screen still ends her outing the moment it shows (1.0.18): the store, installers
     * and the permission dialog. Sign-in, wallets and payments no longer do.
     */
    val GATE_PACKAGES: Set<String> = setOf(
        "com.android.vending",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller"
    )

    /**
     * Sign-in, account and payment apps: she may use them on an outing (1.0.18). When she is only
     * watching his screen, they are still skipped, so his sign-in or payment is not read to her.
     */
    val SIGN_IN_OR_PAY_PACKAGES: Set<String> = setOf(
        "com.google.android.gms",
        "com.google.android.gsf.login",
        "com.osp.app.signin",
        "com.samsung.android.spay",
        "com.samsung.android.samsungpass",
        "com.google.android.apps.walletnfcrel",
        "com.android.credentialmanager",
        "com.google.android.apps.subscriptions.red",
        "com.paypal.android.p2pmobile",
        "jp.ne.paypay.android.app"
    )

    /** The phone's call screens: a window of one of them is a call taking the foreground. */
    val CALL_PACKAGES: Set<String> = setOf(
        "com.android.incallui",
        "com.samsung.android.incallui",
        "com.google.android.dialer",
        "com.android.dialer",
        "com.samsung.android.dialer",
        "com.android.server.telecom"
    )

    /**
     * Every other launchable app on his phone (1.0.16, at his word: she may open any app he has),
     * by its label as his launcher shows it, read with [PhoneTime.installed]. The known apps above
     * keep their names and how their screens move; these move as a list.
     */
    @Volatile
    var others: List<App> = emptyList()

    /** The known apps first, then every other launchable app on his phone. */
    val now: List<App> get() = ALL + others

    /** An app known only by its label and package: any launchable app on his phone. */
    fun ofLabel(label: String, packageName: String): App =
        App(id = label.trim().lowercase(), name = label.trim(), packages = listOf(packageName), names = emptyList(), shape = Shape.FEED, videos = false)

    /** The app [packageName] belongs to, or null when it is none on his phone she can open. */
    fun byPackage(packageName: String): App? = now.firstOrNull { packageName in it.packages }

    /**
     * The app [words] name, or null: her word for it, its name, or one of the other names
     * ("insta", "ツイッター", "the tiktok app", "youtube shorts"). The words must be the app
     * alone, give or take "the", "his", "app" and "on".
     */
    fun byWords(words: String): App? {
        val plain = plain(words)
        if (plain.isEmpty()) return null
        return now.firstOrNull { app -> app.words.any { plain(it) == plain } }
    }

    /**
     * The app named first in [words], with the words that are left ("youtube cat videos" is
     * YouTube and "cat videos"; "cat videos on youtube" is YouTube and "cat videos"), or null
     * when no app is named at the start or after "on" / "in" at the end.
     */
    fun named(words: String): Pair<App, String>? {
        val tokens = words.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        // An app named at the start: the longest run of words that names one.
        for (take in minOf(tokens.size, 4) downTo 1) {
            val app = byWords(tokens.take(take).joinToString(" ")) ?: continue
            return app to tokens.drop(take).joinToString(" ").trim()
        }
        // "<what> on <app>", "<what> in <app>", "<what> の <app>": the last such word, so "cats in kabukicho on youtube" is YouTube.
        val tail = Regex("""^(.*)\s+(?:on|in|at|from|で|の)\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(words.trim()) ?: return null
        val app = byWords(tail.groupValues[2]) ?: return null
        return app to tail.groupValues[1].trim()
    }

    private val FILLER = setOf("the", "his", "my", "your", "app", "application", "on", "in", "a", "アプリ")

    private fun plain(words: String): String =
        words.lowercase().replace(Regex("""[「」"'`.,!?。、！？]"""), " ").split(Regex("""\s+"""))
            .filter { it.isNotEmpty() && it !in FILLER }
            .joinToString(" ")
}
