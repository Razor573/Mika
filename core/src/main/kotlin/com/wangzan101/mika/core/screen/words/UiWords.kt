package com.wangzan101.mika.core.screen.words

/** 界面上一类说法的语义键;各处按键取词,不自己列各语言的词。 */
enum class UiWord {
    /** 把内容发给别人:发送、回复、发布。 */
    SEND,
    /** 付钱的按钮。 */
    PAY,
    DELETE,
    /** 下单、立即购买、去结账。 */
    ORDER,
    SUBMIT,
    /** 弹窗上的通用确认(确认、确定、OK)。 */
    CONFIRM,
    DONE,
    /** 同意、允许、是。 */
    AGREE,
    /** 再点一次会点回去或重复发起的开关:关注、点赞、收藏、静音、接听、挂断。 */
    TOGGLE,
    /** 输入框旁的清空键。 */
    CLEAR_FIELD,
    SEARCH,
    /** 只当「像搜索入口」用的另外几种说法。 */
    SEARCH_MORE,
    BACK,
    /** 系统给工具栏返回箭头的描述(Navigate up)。 */
    NAVIGATE_UP,
    /** 开屏广告的跳过。 */
    SKIP,
    AD,
    CLOSE,
    /** 「付款」这件事的叫法(付款方式、收银台上都会出现),用来认付款面板。 */
    PAYMENT,
    /** 只在真要付钱的那一步出现的说法:确认支付、立即支付、支付密码。 */
    PAY_NOW,
    /** 人机验证页上的话。 */
    CAPTCHA,
    VERIFICATION_CODE,
    /** 次数用完、太频繁、明天再来。 */
    LIMIT,
    /** 网站风控拦截页的说法。 */
    ACCESS_BLOCKED,
    UNSUPPORTED_BROWSER,
    SIGN_IN,
    SIGN_OUT,
    PASSWORD,
    MY_ACCOUNT,
}

/**
 * 界面用语的词库:语义键 → 各语言的说法。App 的界面语言有十几种,别的 App 和网站更多,
 * 认按钮、认页面状态的各处都从这里取词;要多认一种语言、一种说法改这里,不在各处再列一份。
 *
 * 中文、英文的词只登记各处判法相同的那些;付款闸里中英文按钮名各有自己的判法(前后缀、状态词、长度),
 * 那几张表留在 IrreversibleDetector,这里登记其余语言([beyond])。
 * 词取自 Mika 自己的各语言翻译和各系统通用的界面用语;拿不准的不收,宁可少认。
 * 取出来的词已经过 [UiText.fold],拿去比的字也要先过 [UiText.fold] 或 [UiText.compact]。
 */
object UiWords {
    /** 语言代码同安卓的资源目录:zh en ja ko es pt ru tr vi id ar fa ug(维吾尔文的两种文字写在一起)。 */
    private const val ZH = "zh"
    private const val EN = "en"

    private fun entry(vararg langs: Pair<String, String>): Map<String, List<String>> =
        langs.associate { (lang, words) -> lang to words.split('|') }

    /** 登记时的原样写法。 */
    private val WRITTEN: Map<UiWord, Map<String, List<String>>> = mapOf(
        UiWord.SEND to entry(
            "ja" to "送信|送信する|送る|返信|返信する|投稿する|コメントする",
            "ko" to "보내기|전송|답장|답장하기|게시|게시하기",
            "es" to "enviar|publicar|responder",
            "pt" to "enviar|publicar|responder",
            "ru" to "отправить|опубликовать|ответить",
            "tr" to "gönder|yanıtla|yayınla",
            "vi" to "gửi|trả lời|đăng bài",
            "id" to "kirim|balas",
            "ar" to "إرسال|نشر",
            "fa" to "ارسال|انتشار",
            "ug" to "ئەۋەتىش|ewetish|جاۋاب قايتۇرۇش|jawab qayturush",
        ),
        UiWord.PAY to entry(
            "ja" to "支払う|支払い|お支払い|今すぐ支払う|送金|送金する|寄付する",
            "ko" to "결제|결제하기|송금|송금하기|기부하기",
            "es" to "pagar|donar",
            "pt" to "pagar|doar",
            "ru" to "оплатить|заплатить|пожертвовать",
            "tr" to "öde|ödeme yap|bağış yap",
            "vi" to "thanh toán|quyên góp",
            "id" to "bayar",
            "ar" to "الدفع|ادفع",
            "fa" to "پرداخت",
            "ug" to "پۇل تۆلەش|pul tölesh",
        ),
        UiWord.DELETE to entry(
            "ja" to "削除|削除する|すべて削除|全て削除|すべて消去",
            "ko" to "삭제|삭제하기|제거|모두 지우기|모두 삭제",
            "es" to "eliminar|borrar|quitar",
            "pt" to "excluir|eliminar|apagar|remover|limpar tudo",
            "ru" to "удалить|убрать|очистить всё",
            "tr" to "sil|kaldır|tümünü temizle",
            "vi" to "xóa|xoá|gỡ bỏ",
            "id" to "hapus",
            "ar" to "حذف|إزالة|مسح الكل",
            "fa" to "حذف|پاک کردن همه",
            "ug" to "ئۆچۈرۈش|öchürüsh|چىقىرىۋېتىش|chiqiriwëtish",
        ),
        UiWord.ORDER to entry(
            "ja" to "注文する|注文を確定|注文を確定する|購入する|今すぐ購入|今すぐ買う|レジに進む",
            "ko" to "주문하기|구매하기|바로구매|바로 구매",
            "es" to "comprar ahora|realizar pedido|finalizar compra|tramitar pedido",
            "pt" to "comprar agora|finalizar compra|finalizar pedido|fazer pedido",
            "ru" to "купить сейчас|оформить заказ",
            "tr" to "şimdi satın al|satın al|siparişi tamamla|siparişi onayla",
            "vi" to "mua ngay|đặt hàng|đặt mua",
            "id" to "beli sekarang|buat pesanan|beli langsung",
            "ar" to "اشتر الآن|اشتري الآن|إتمام الشراء|إتمام الطلب|تأكيد الطلب",
            "fa" to "ثبت سفارش|تکمیل خرید",
        ),
        UiWord.SUBMIT to entry(
            "ja" to "提出|提出する",
            "ko" to "제출|제출하기",
            "ug" to "تاپشۇرۇش|tapshurush",
        ),
        UiWord.CONFIRM to entry(
            ZH to "确认|确定",
            EN to "ok|confirm",
            "ja" to "確認する|確定する",
            "ko" to "확인",
            "es" to "confirmar|aceptar",
            "pt" to "confirmar",
            "ru" to "подтвердить|ок",
            "tr" to "onayla|tamam",
            "vi" to "xác nhận",
            "id" to "konfirmasi|oke",
            "ar" to "تأكيد|موافق|حسنًا",
            "fa" to "تأیید|تایید",
            "ug" to "ماقۇل|maqul|جەزملەش|jezmlesh",
        ),
        UiWord.DONE to entry(
            ZH to "完成",
            EN to "done",
            "ja" to "完了",
            "ko" to "완료",
            "es" to "listo|hecho",
            "pt" to "concluir|concluído",
            "ru" to "готово",
            "tr" to "bitti|tamamlandı",
            "vi" to "xong|hoàn tất",
            "id" to "selesai",
            "ar" to "تم",
            "fa" to "تمام شد|انجام شد",
        ),
        UiWord.AGREE to entry(
            ZH to "好|好的|允许|同意",
            EN to "okay|yes|allow|agree",
            "ja" to "はい|許可|許可する|同意する",
            "ko" to "예|허용|동의",
            "es" to "sí|permitir|acepto",
            "pt" to "sim|permitir|concordo",
            "ru" to "да|разрешить|согласен",
            "tr" to "evet|izin ver|kabul et",
            "vi" to "có|cho phép|đồng ý",
            "id" to "ya|izinkan|setuju",
            "ar" to "نعم|السماح|سماح|أوافق",
            "fa" to "بله|اجازه دادن|اجازه|موافقم",
            "ug" to "ئىجازەت بېرىش|ijazet bërish|يول قويۇش|yol qoyush",
        ),
        UiWord.TOGGLE to entry(
            ZH to "关注|订阅|收藏|点赞|喜欢|静音|接听|拨打|挂断",
            EN to "follow|following|unfollow|like|liked|favorite|favourite|subscribe|subscribed|mute|muted",
            "ja" to "フォロー|フォローする|フォロー中|いいね|お気に入り|ミュート|チャンネル登録|応答|通話を終了",
            "ko" to "팔로우|팔로잉|좋아요|즐겨찾기|구독|음소거|통화 종료",
            "es" to "seguir|siguiendo|me gusta|favorito|suscribirse|silenciar|colgar|atender",
            "pt" to "seguir|seguindo|curtir|gostei|favorito|inscrever-se|silenciar|desligar|atender",
            "ru" to "подписаться|вы подписаны|нравится|в избранное|завершить вызов|завершить звонок",
            "tr" to "takip et|takip ediliyor|beğen|favori|abone ol|sessize al|aramayı kapat",
            "vi" to "theo dõi|đang theo dõi|thích|yêu thích|tắt tiếng|cúp máy|gác máy",
            "id" to "ikuti|mengikuti|suka|favorit|bisukan|akhiri panggilan|tutup panggilan",
            "ar" to "إعجاب|أعجبني|كتم|إنهاء المكالمة",
            "fa" to "پسندیدن|بی‌صدا کردن|قطع تماس",
            "ug" to "ئاۋازنى ئۆچۈرۈش|awazni öchürüsh|تېلېفوننى قويۇش|tëlëfonni qoyush|تېلېفون ئېلىش|tëlëfon ëlish",
        ),
        UiWord.CLEAR_FIELD to entry(
            "ja" to "クリア|消去",
            "ko" to "지우기",
            "es" to "borrar|limpiar",
            "pt" to "limpar|apagar",
            "ru" to "очистить|стереть",
            "tr" to "temizle",
            "vi" to "xóa|xoá",
            "id" to "hapus|bersihkan",
            "ar" to "مسح",
            "fa" to "پاک کردن",
        ),
        UiWord.SEARCH to entry(
            ZH to "搜索|搜寻",
            EN to "search",
            "ja" to "検索",
            "ko" to "검색",
            "es" to "buscar|búsqueda",
            "pt" to "pesquisar|pesquisa|buscar|busca",
            "ru" to "поиск|найти|искать",
            "tr" to "ara|arama",
            "vi" to "tìm kiếm",
            "id" to "cari|pencarian|telusuri",
            "ar" to "بحث|البحث|ابحث",
            "fa" to "جستجو|جست‌وجو",
            "ug" to "ئىزدەش|izdesh",
        ),
        UiWord.SEARCH_MORE to entry(ZH to "搜一搜|查找"),
        UiWord.BACK to entry(
            ZH to "返回|后退|回退|返回键",
            EN to "back|previous",
            "ja" to "戻る",
            "ko" to "뒤로|뒤로가기|뒤로 가기",
            "es" to "atrás|volver|regresar",
            "pt" to "voltar",
            "ru" to "назад",
            "tr" to "geri|geri dön",
            "vi" to "quay lại|trở lại",
            "id" to "kembali",
            "ar" to "رجوع|عودة",
            "fa" to "بازگشت|برگشت",
            "ug" to "قايتىش|qaytish",
        ),
        UiWord.NAVIGATE_UP to entry(
            ZH to "向上导航",
            EN to "navigate up",
            "ja" to "上へ移動",
            "ko" to "위로 이동",
            "es" to "navegar hacia arriba",
            "pt" to "navegar para cima",
            "ru" to "перейти вверх",
            "tr" to "yukarı git",
            "vi" to "di chuyển lên",
        ),
        UiWord.SKIP to entry(
            ZH to "跳过",
            EN to "skip",
            "ja" to "スキップ|広告をスキップ",
            "ko" to "건너뛰기|광고 건너뛰기|스킵",
            "es" to "omitir|saltar",
            "pt" to "pular|ignorar",
            "ru" to "пропустить",
            "tr" to "atla|geç",
            "vi" to "bỏ qua",
            "id" to "lewati",
            "ar" to "تخطي",
            "fa" to "رد کردن|رد شدن",
            "ug" to "ئاتلاپ ئۆتۈش|atlap ötüsh",
        ),
        UiWord.AD to entry(
            ZH to "广告",
            EN to "ad|ads",
            "ja" to "広告",
            "ko" to "광고",
            "es" to "anuncio|anuncios",
            "pt" to "anúncio|anúncios",
            "ru" to "рекламу|реклама",
            "tr" to "reklamı|reklam",
            "vi" to "quảng cáo",
            "id" to "iklan",
            "ar" to "الإعلان|إعلان",
            "fa" to "آگهی|تبلیغ",
        ),
        UiWord.CLOSE to entry(
            ZH to "关闭",
            EN to "close",
            "ja" to "閉じる",
            "ko" to "닫기",
            "es" to "cerrar",
            "pt" to "fechar",
            "ru" to "закрыть",
            "tr" to "kapat",
            "vi" to "đóng",
            "id" to "tutup",
            "ar" to "إغلاق",
            "fa" to "بستن",
            "ug" to "تاقاش|taqash",
        ),
        UiWord.PAYMENT to entry(
            "ja" to "支払|決済",
            "ko" to "결제",
            "es" to "pago|pagar",
            "pt" to "pagamento|pagar",
            "ru" to "оплата|оплаты|оплатить",
            "tr" to "ödeme|öde",
            "vi" to "thanh toán",
            "id" to "pembayaran|bayar",
            "ar" to "الدفع",
            "fa" to "پرداخت",
            "ug" to "پۇل تۆلەش|pul tölesh",
        ),
        UiWord.PAY_NOW to entry(
            ZH to "支付密码|确认支付|确认付款|立即支付|输入密码支付",
            EN to "payment password|confirm payment|pay now",
            "ja" to "支払いを確定|お支払いを確定|今すぐ支払う|支払いパスワード",
            "ko" to "결제하기|결제 비밀번호|지금 결제",
            "es" to "confirmar pago|confirmar el pago|pagar ahora",
            "pt" to "confirmar pagamento|confirmar o pagamento|pagar agora",
            "ru" to "подтвердить оплату|подтвердить платёж|оплатить сейчас",
            "tr" to "ödemeyi onayla|şimdi öde",
            "vi" to "xác nhận thanh toán|thanh toán ngay",
            "id" to "konfirmasi pembayaran|bayar sekarang",
            "ar" to "تأكيد الدفع|ادفع الآن",
            "fa" to "تأیید پرداخت",
        ),
        UiWord.CAPTCHA to entry(
            ZH to "人机验证|安全验证|滑块验证|拖动滑块|向右滑动完成|请完成验证",
            EN to "captcha|verify you are human|not a robot",
            "ja" to "ロボットではありません",
            "ko" to "로봇이 아닙니다",
            "es" to "no soy un robot",
            "pt" to "não sou um robô",
            "ru" to "я не робот",
            "tr" to "ben robot değilim",
            "vi" to "tôi không phải là người máy",
            "id" to "saya bukan robot",
            "ar" to "أنا لست برنامج روبوت",
            "fa" to "من ربات نیستم",
        ),
        UiWord.VERIFICATION_CODE to entry(
            "ja" to "認証コード|確認コード|認証番号|ワンタイムパスワード",
            "ko" to "인증번호|인증 번호|인증코드|인증 코드",
            "es" to "código de verificación|código de seguridad",
            "pt" to "código de verificação|código de segurança",
            "ru" to "код подтверждения|проверочный код|код проверки",
            "tr" to "doğrulama kodu|güvenlik kodu",
            "vi" to "mã xác minh|mã xác thực",
            "id" to "kode verifikasi",
            "ar" to "رمز التحقق|كود التحقق",
            "fa" to "کد تأیید|کد تایید",
            "ug" to "دەلىللەش كودى|delillesh kodi",
        ),
        UiWord.LIMIT to entry(
            "ja" to "上限に達しました|回数制限|明日もう一度|リクエストが多すぎます",
            "ko" to "한도에 도달|한도를 초과|내일 다시 시도|요청이 너무 많습니다",
            "es" to "demasiadas solicitudes|demasiados intentos|inténtalo de nuevo mañana|vuelve mañana|límite diario",
            "pt" to "muitas solicitações|muitas tentativas|tente novamente amanhã|volte amanhã|limite diário",
            "ru" to "слишком много запросов|слишком много попыток|попробуйте завтра|лимит исчерпан|дневной лимит",
            "tr" to "çok fazla istek|çok fazla deneme|yarın tekrar deneyin|günlük limit",
            "vi" to "quá nhiều yêu cầu|thử lại vào ngày mai|giới hạn hàng ngày",
            "id" to "terlalu banyak permintaan|coba lagi besok|batas harian",
            "ar" to "الحد اليومي",
            "fa" to "محدودیت روزانه",
        ),
        UiWord.ACCESS_BLOCKED to entry(
            "ja" to "通常と異なるトラフィック",
            "ko" to "비정상적인 트래픽|비정상적인 접근",
            "es" to "tráfico inusual|demasiadas solicitudes|actividad sospechosa|actividad inusual",
            "pt" to "tráfego incomum|muitas solicitações|atividade suspeita",
            "ru" to "подозрительный трафик|слишком много запросов|подозрительная активность",
            "tr" to "olağan dışı trafik|çok fazla istek|şüpheli etkinlik",
            "vi" to "lưu lượng truy cập bất thường|quá nhiều yêu cầu|hoạt động đáng ngờ",
            "id" to "terlalu banyak permintaan|aktivitas mencurigakan",
        ),
        UiWord.UNSUPPORTED_BROWSER to entry(
            "ja" to "ブラウザはサポートされていません|対応していないブラウザ",
            "ko" to "지원하지 않는 브라우저|지원되지 않는 브라우저|브라우저를 지원하지 않습니다",
            "es" to "navegador no es compatible|navegador no compatible",
            "pt" to "navegador não é compatível|navegador não é suportado|navegador não suportado",
            "ru" to "браузер не поддерживается",
            "tr" to "tarayıcı desteklenmiyor|tarayıcınız desteklenmiyor",
            "vi" to "trình duyệt không được hỗ trợ",
            "id" to "browser tidak didukung",
            "ar" to "المتصفح غير مدعوم",
            "fa" to "مرورگر پشتیبانی نمی‌شود",
        ),
        UiWord.SIGN_IN to entry(
            "ja" to "ログイン|サインイン",
            "ko" to "로그인",
            "es" to "iniciar sesión|acceder|entrar",
            "pt" to "entrar|iniciar sessão|fazer login",
            "ru" to "войти|вход",
            "tr" to "giriş yap|oturum aç|giriş",
            "vi" to "đăng nhập",
            "id" to "masuk",
            "ar" to "تسجيل الدخول",
            "fa" to "ورود",
            "ug" to "كىرىش|kirish",
        ),
        UiWord.SIGN_OUT to entry(
            "ja" to "ログアウト|サインアウト",
            "ko" to "로그아웃",
            "es" to "cerrar sesión|salir",
            "pt" to "sair|terminar sessão",
            "ru" to "выйти",
            "tr" to "oturumu kapat|çıkış yap",
            "vi" to "đăng xuất",
            "id" to "keluar",
            "ar" to "تسجيل الخروج",
            "fa" to "خروج از حساب|خروج",
            "ug" to "چېكىنىش|chëkinish",
        ),
        UiWord.PASSWORD to entry(
            "ja" to "パスワード",
            "ko" to "비밀번호",
            "es" to "contraseña",
            "pt" to "senha|palavra-passe",
            "ru" to "пароль",
            "tr" to "parola|şifre",
            "vi" to "mật khẩu",
            "id" to "kata sandi|sandi",
            "ar" to "كلمة المرور",
            "fa" to "گذرواژه|رمز عبور",
            "ug" to "پارول|parol",
        ),
        UiWord.MY_ACCOUNT to entry(
            "ja" to "マイページ|マイアカウント",
            "ko" to "마이페이지|내 계정",
            "es" to "mi cuenta",
            "pt" to "minha conta",
            "ru" to "мой аккаунт|личный кабинет",
            "tr" to "hesabım",
            "vi" to "tài khoản của tôi",
            "id" to "akun saya",
            "ar" to "حسابي",
            "fa" to "حساب من|حساب کاربری",
        ),
    )

    /** 规整过的写法,比对用。 */
    private val TABLE: Map<UiWord, Map<String, List<String>>> =
        WRITTEN.mapValues { (_, entry) -> entry.mapValues { (_, words) -> words.map(UiText::fold).filter { it.isNotEmpty() } } }

    /** [word] 在 [lang] 里的原样写法(没规整):交给系统按字查找控件时用,系统不认规整后的字母。 */
    fun written(word: UiWord, lang: String): List<String> = WRITTEN[word].orEmpty()[tag(lang)].orEmpty()

    /** [word] 在 [langs] 这几种语言里的说法;不给语言就是全部。 */
    fun of(word: UiWord, vararg langs: String): List<String> {
        val entry = TABLE[word].orEmpty()
        val picked = if (langs.isEmpty()) entry.values else langs.map { entry[tag(it)].orEmpty() }
        return picked.flatten().distinct()
    }

    /** 中文、英文之外各语言的说法(中英文在调用处另有判法时用)。 */
    fun beyond(word: UiWord): List<String> = TABLE[word].orEmpty().filterKeys { it != ZH && it != EN }.values.flatten().distinct()

    /** 去掉空白的写法,和 [UiText.compact] 过的字比。 */
    fun compact(words: List<String>): List<String> = words.map { it.filterNot(Char::isWhitespace) }.distinct()

    /** 系统给的语言代码换成这里用的:印尼语新旧两种代码(id、in)算同一种。 */
    private fun tag(lang: String) = lang.lowercase().let { if (it == "in") "id" else it }

    /** [folded](已过 [UiText.fold])以 [words] 里的哪个词开头,且词后面不接着字母(「Send message」算,「Sender」不算);没有为 null。 */
    fun leading(folded: String, words: List<String>): String? =
        words.firstOrNull { folded.startsWith(it) && folded.getOrNull(it.length)?.isLetter() != true }

    /**
     * [folded](已过 [UiText.fold])里出现了 [words] 里的哪个词;没有为 null。
     * 用空格分词的文字按整词认(土耳其语的 ara 不在 karaoke 里),中日韩文字不分词,包含就算。
     */
    fun mentioned(folded: String, words: List<String>): String? = words.firstOrNull { w ->
        var i = folded.indexOf(w)
        var found = false
        while (i >= 0 && !found) {
            found = unspaced(w) || (folded.getOrNull(i - 1)?.isLetter() != true && folded.getOrNull(i + w.length)?.isLetter() != true)
            i = folded.indexOf(w, i + 1)
        }
        found
    }

    private val UNSPACED = setOf(
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL,
    )

    /** [word] 是不是不分词的文字(中日韩):这种文字里包含就算,别的前后不能接着字母。 */
    internal fun unspaced(word: String) = word.any { Character.UnicodeScript.of(it.code) in UNSPACED }
}
