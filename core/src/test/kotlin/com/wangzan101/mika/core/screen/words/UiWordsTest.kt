package com.wangzan101.mika.core.screen.words

import com.wangzan101.mika.core.cap.phone.SplashAd
import com.wangzan101.mika.core.cap.phonedata.VerificationCode
import com.wangzan101.mika.core.cap.web.WebBarrier
import com.wangzan101.mika.core.cap.web.WebFacts
import com.wangzan101.mika.core.safety.gate.GateTarget
import com.wangzan101.mika.core.safety.gate.IrrevAction
import com.wangzan101.mika.core.safety.gate.IrreversibleDetector
import com.wangzan101.mika.core.screen.uistate.BackAffordance
import com.wangzan101.mika.core.screen.uistate.LimitNotice
import com.wangzan101.mika.core.screen.uistate.ScreenDiagnosis
import com.wangzan101.mika.core.screen.uistate.ScreenFacts
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 词库和规整函数的通用规则,以及认按钮、认页面状态的各处都走它:
 * 每处拿几种文字不同的语言(日、韩、西、俄、土、越、阿)各验一条,不逐词钉。
 */
class UiWordsTest {
    private fun el(name: String, ref: String = "@e1", bounds: List<Int> = listOf(100, 200, 900, 300), editable: Boolean = false, hint: Boolean = false) =
        UiElement(ref, if (editable) "edit" else "button", name, 0, 0, bounds, null, !editable, editable, false, hint = hint, focused = editable)
    private fun snap(vararg e: UiElement) = ScreenSnapshot("s1", "com.example", e.toList(), 1080, 2400)
    private fun facts(vararg texts: String) = ScreenFacts("com.example", true, texts.size, false, emptyList(), texts.toList(), false)

    // ── 规整 ──

    @Test fun foldMakesVariantSpellingsEqual() {
        assertEquals("ok", UiText.fold(" ＯＫ "))
        assertEquals("后退", UiText.fold("後退"))
        assertEquals("已达上限", UiText.compact("已 達 上限"))
        assertEquals("code 482910", UiText.fold("Code  ٤٨٢٩١٠"))
        // 土耳其语大写、越南语拆开写的声调、阿拉伯文带元音符号的写法
        assertEquals(UiText.fold("kaldır"), UiText.fold("KALDIR"))
        assertEquals(UiText.fold("iptal"), UiText.fold("İPTAL"))
        assertEquals(UiText.fold("gửi"), UiText.fold("Gu\u031B\u0309i"))
        assertEquals(UiText.fold("حسنا"), UiText.fold("حسنًا"))
        assertEquals(UiText.fold("تخطی"), UiText.fold("تخطي"))
    }

    @Test fun everyRegisteredWordIsStoredFolded() {
        for (w in UiWord.entries) {
            val words = UiWords.of(w)
            assertTrue("$w 没有词", words.isNotEmpty())
            for (x in words) assertEquals("$w: $x", UiText.fold(x), x)
        }
        // 系统语言代码新旧两种写法都取得到;原样写法不规整
        assertEquals(UiWords.of(UiWord.SKIP, "id"), UiWords.of(UiWord.SKIP, "in"))
        assertEquals(listOf("تخطي"), UiWords.written(UiWord.SKIP, "ar"))
    }

    @Test fun leadingAndMentionedRespectWordBoundaries() {
        val send = UiWords.beyond(UiWord.SEND)
        assertNotNull(UiWords.leading(UiText.fold("Enviar mensaje"), send))
        assertNull(UiWords.leading(UiText.fold("Enviados"), send))
        assertNull(UiWords.leading(UiText.fold("送信済み"), send))
        val search = UiWords.beyond(UiWord.SEARCH)
        assertNotNull(UiWords.mentioned(UiText.fold("Müzik ara"), search))
        assertNull(UiWords.mentioned(UiText.fold("Karaoke"), search))
        assertNotNull(UiWords.mentioned(UiText.fold("キーワードで検索"), search))
    }

    // ── 付款闸 ──

    @Test fun gateRecognisesActionButtonsInOtherLanguages() {
        for ((name, action) in listOf(
            "送信" to IrrevAction.send, "Enviar mensaje" to IrrevAction.send, "Отправить" to IrrevAction.send, "إرسال" to IrrevAction.send,
            "支払う" to IrrevAction.pay, "결제하기" to IrrevAction.pay, "Pagar" to IrrevAction.pay, "ÖDE" to IrrevAction.pay,
            "Thanh toán" to IrrevAction.pay, "Оплатить 1 299 ₽" to IrrevAction.pay,
            "削除" to IrrevAction.delete, "Удалить чат" to IrrevAction.delete, "Xóa" to IrrevAction.delete, "Sil" to IrrevAction.delete,
            "¿Eliminar esta conversación?" to IrrevAction.delete,
            "Comprar ahora" to IrrevAction.order, "注文を確定する" to IrrevAction.order, "주문하기" to IrrevAction.order,
            "제출" to IrrevAction.submit,
        )) assertEquals(name, action, IrreversibleDetector.matchName(name))
        // 只是开头几个字母相同、或是入口和状态的,不算
        for (name in listOf("Enviados", "Đăng nhập", "お支払い方法", "Ödeme yöntemi", "Silindi", "Pagos", "Ajustes", "설정", "Настройки")) {
            assertNull(name, IrreversibleDetector.matchName(name))
        }
    }

    @Test fun genericConfirmReadsContextInOtherLanguages() {
        val confirm = el("Confirmar", "@e2", listOf(100, 800, 900, 900))
        assertNull(IrreversibleDetector.matchName("Confirmar", snap(el("Nombre"), confirm)))
        assertEquals(IrrevAction.order, IrreversibleDetector.matchName("Confirmar", snap(el("Total 39 €"), confirm)))
        assertEquals(IrrevAction.pay, IrreversibleDetector.matchName("Confirmar", snap(el("Método de pago"), el("39 €", "@e3", listOf(100, 400, 900, 450)), confirm)))
        assertEquals(IrrevAction.delete, IrreversibleDetector.matchName("확인", snap(el("삭제"), el("확인", "@e2", listOf(100, 800, 900, 900)))))
        assertNotNull(IrreversibleDetector.paymentPage(snap(el("Подтвердить оплату"))))
    }

    @Test fun enterInASearchFieldIsNotASendInOtherLanguages() {
        val enter = Json.parseToJsonElement("""{"text":"x","pressEnter":true}""").jsonObject
        for (hint in listOf("Buscar productos", "検索", "Поиск", "Tìm kiếm", "البحث")) {
            val s = snap(el(hint, editable = true, hint = true))
            assertNull(hint, IrreversibleDetector.classify(GateTarget.Enter, enter, s, s))
        }
        val plain = snap(el("Mensaje", editable = true, hint = true))
        assertEquals(IrrevAction.send, IrreversibleDetector.classify(GateTarget.Enter, enter, plain, plain)?.action)
    }

    // ── 屏上状态 ──

    @Test fun screenStatesAreRecognisedInOtherLanguages() {
        for ((text, reason) in listOf(
            "No soy un robot" to "captcha", "私はロボットではありません" to "captcha",
            "Confirmar pago" to "payment", "지금 결제" to "payment", "Оплатить сейчас" to "payment",
            "Código de verificación" to "login", "認証コード" to "login", "Doğrulama kodu" to "login",
        )) assertEquals(text, reason, ScreenDiagnosis.classify(facts(text)).takeoverReason)
        assertFalse(ScreenDiagnosis.classify(facts("Ajustes", "Mi perfil")).needsHuman)
    }

    @Test fun limitNoticeFoldsAndReadsOtherLanguages() {
        for (t in listOf("今日次數已用完", "已達上限", "Demasiadas solicitudes", "Слишком много запросов", "내일 다시 시도해 주세요")) {
            assertEquals(t, t, LimitNotice.find(snap(el("OK")), snap(el("OK"), el(t, "@e2"))))
        }
        assertNull(LimitNotice.find(null, snap(el("Solicitudes recientes"))))
    }

    @Test fun backControlIsFoundByNameInOtherLanguages() {
        for (name in listOf("後退", "戻る", "뒤로", "Назад", "Atrás", "GERİ", "رجوع", "Navegar hacia arriba")) {
            val back = el(name, "@e2", listOf(0, 0, 100, 100))
            assertEquals(name, back, BackAffordance.find(listOf(el("Inicio"), back), 1080, 2400))
        }
        assertNull(BackAffordance.find(listOf(el("Atrasados")), 1080, 2400))
    }

    @Test fun splashSkipIsRecognisedInOtherLanguages() {
        listOf("スキップ", "広告をスキップ", "건너뛰기 5", "Omitir anuncio", "Пропустить 5", "ATLA", "Bỏ qua", "تخطي", "Cerrar anuncio")
            .forEach { assertTrue(it, SplashAd.isSkipText(it)) }
        listOf("Omitir este paso y continuar leyendo", "Cerrar", "Anuncio", "スキップせずに見る")
            .forEach { assertFalse(it, SplashAd.isSkipText(it)) }
    }

    // ── 网页、短信 ──

    @Test fun webBarriersAreRecognisedInOtherLanguages() {
        fun web(text: String, status: Int = 200) = WebBarrier.classify(WebFacts(facts(text), status, emptyList(), "example.com"))
        assertEquals("access_blocked", web("Hemos detectado tráfico inusual desde tu red").takeoverReason)
        assertEquals("access_blocked", web("Слишком много запросов", 429).takeoverReason)
        assertEquals("access_blocked", web("訪問過於頻繁").takeoverReason)
        assertEquals(ScreenDiagnosis.UNSUPPORTED_BROWSER, web("Este navegador no es compatible").takeoverReason)
        assertEquals(ScreenDiagnosis.UNSUPPORTED_BROWSER, web("お使いのブラウザはサポートされていません").takeoverReason)
        assertNull(web("Novedades de la semana").takeoverReason)
        assertNotNull(WebBarrier.apiRisk("""{"message":"Demasiadas solicitudes"}"""))
    }

    @Test fun smsCodeIsFoundByPhraseInOtherLanguages() {
        assertEquals("482913", VerificationCode.find("Tu código de verificación es 482913"))
        assertEquals("7731", VerificationCode.find("認証コード: 7731"))
        assertEquals("590214", VerificationCode.find("590214 — ваш код подтверждения"))
        assertEquals("246810", VerificationCode.find("인증번호 [246810]를 입력해 주세요"))
        assertEquals("1357", VerificationCode.find("رمز التحقق الخاص بك هو ١٣٥٧"))
        assertEquals("482913", VerificationCode.find("驗證碼482913"))
        // 只收整个短语:别的「码」不当验证码
        assertNull(VerificationCode.find("Código postal 28001"))
        assertNull(VerificationCode.find("Mã đơn hàng 20241122"))
    }
}
