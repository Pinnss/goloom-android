package app.goloom.client.tunnel

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.goloom.client.data.LogSource
import app.goloom.client.data.LogStore
import kotlinx.coroutines.delay

/**
 * Compose-диалог входа в аккаунт VK — неанонимная альтернатива
 * anonymous-лестнице для vk-turn-srtp.
 *
 * VK закрыл анонимный join звонков, поэтому клиент должен уметь
 * минтить TURN-креды от имени вошедшего пользователя. Пользователь
 * логинится здесь в настоящий vk.ru (burner-аккаунт; любой 2FA проходит
 * штатно, это обычный браузерный вход), а мы собираем пару cookies
 * `remixsid` (.vk.ru/.vk.com сессия) + `p` (.login.vk.ru/.login.vk.com
 * auth-токен) через CookieManager — они HttpOnly, поэтому видны только
 * так, не через document.cookie.
 *
 * Порт механики anton48/vk-turn-proxy-ios VKAuthWebView: ждём ОБЕ
 * cookies, склеиваем в `Cookie:`-заголовок `"remixsid=…; p=…"` и
 * возвращаем в [onHarvested]. Expiry Android из CookieManager не отдаёт
 * (getCookie возвращает только name=value), поэтому храним savedAt, а
 * факт протухания сессии ловим по ответу VK (web_token с пустым
 * access_token → Go отдаёт typed-ошибку vk_login_required → просим
 * войти заново).
 *
 * Cookie-стор очищается на входе (свежий логин каждый раз, без чужих
 * сессий от прошлых попыток) и на выходе (сессия живёт в заголовке,
 * а не в WebView-хранилище приложения).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun VKLoginDialog(
    onHarvested: (cookieHeader: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var finished by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    val appContext = LocalContext.current
    val log = remember(appContext) { LogStore.get(appContext) }

    fun finishOnce() {
        if (!finished) {
            finished = true
            // Сессия уже в заголовке; cookie-стор приложению больше не нужен.
            webViewRef?.stopLoading()
            runCatching {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
            }
            onDismiss()
        }
    }

    // Polling: раз в ~1.2 с читаем cookie-стор обоих доменных семейств
    // (VK мигрирует vk.com → vk.ru, куки могут сесть на любое) и ищем
    // пару remixsid + p. Нашли обе — собираем заголовок и выходим.
    LaunchedEffect(Unit) {
        while (!finished) {
            delay(1200)
            val cm = CookieManager.getInstance()
            val jar = listOf(
                cm.getCookie("https://vk.ru"),
                cm.getCookie("https://vk.com"),
                cm.getCookie("https://login.vk.ru"),
                cm.getCookie("https://login.vk.com"),
            ).filterNotNull().joinToString("; ")
            val remixsid = cookieValue(jar, "remixsid")
            val p = cookieValue(jar, "p")
            if (remixsid.isNotEmpty() && p.isNotEmpty()) {
                statusText = "Вход выполнен ✓"
                val header = "remixsid=$remixsid; p=$p"
                log.info(LogSource.APP, "vk-login: harvested session cookies (${header.length} chars)")
                if (!finished) {
                    finished = true
                    onHarvested(header)
                    onDismiss()
                }
                return@LaunchedEffect
            }
            if (remixsid.isNotEmpty() || p.isNotEmpty()) {
                statusText = "Ожидаю завершения входа (сессия есть, auth-токен нет)…"
            } else {
                statusText = "Ожидаю завершения входа…"
            }
        }
    }

    // НЕ Dialog: отдельное окно Dialog на этом устройстве ломает vh/dvh
    // юниты в WebView (100vh резолвится в 0, html/body схлопываются в
    // ноль по высоте, страница id.vk.ru/auth рендерится чёрной). Оверлей в
    // окне активити таких проблем не имеет.
    BackHandler { finishOnce() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF101014)),
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.9f)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF1A1A1F))
                .padding(12.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Вход в VK",
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Start,
                )
                OutlinedButton(onClick = { finishOnce() }) {
                    Text("Отмена", fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Войдите в аккаунт VK (можно burner). 2FA поддерживается.",
                color = Color(0xFFB0B0B8),
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White),
            ) {
                AndroidView(
                    factory = { context ->
                        WebView.setWebContentsDebuggingEnabled(true)
                        WebView(context).apply {
                            // ЯВНЫЕ LayoutParams до attach: без них Chromium
                            // считает вьюпорт нулевой высоты на initial layout
                            // и 100vh/100dvh навсегда резолвятся в 0
                            // (html/body схлопываются → чёрный экран
                            // id.vk.ru/auth). Известный баг, фикс как в
                            // didi/dimina PR#150. useWideViewPort — страховка
                            // того же расчёта по ширине.
                            layoutParams = android.widget.FrameLayout.LayoutParams(
                                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                            )
                            settings.useWideViewPort = true
                            // ВАЖНО: не задаём LAYER_TYPE_SOFTWARE — на этом
                            // устройстве софт-рендер ломает vh/dvh-юниты
                            // (100vh резолвится в 0 → страница id.vk.ru/auth
                            // схлопывается в чёрный экран). GPU-путь + обычный
                            // Dialog-окно рендерят страницу как есть.
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            if (android.os.Build.VERSION.SDK_INT >= 29) {
                                // Не даём WebView накладывать force-dark
                                // поверх и без того тёмной страницы.
                                settings.forceDark = android.webkit.WebSettings.FORCE_DARK_OFF
                            }
                            // Мобильный Chrome UA (тот же, что в диалоге
                            // captcha): VK отдаёт мобильный web-флоу,
                            // свёрстанный под телефон — без «desktop-страницы
                            // в маленьком окне». Раньше здесь был desktop-UA,
                            // но его держали только из-за чёрного экрана,
                            // настоящей причиной которого был vh-баг выше.
                            settings.userAgentString = MOBILE_UA
                            // Свежая сессия на каждый логин — чужой/протухший
                            // аккаунт из cookie-стора прошлой попытки не должен
                            // подмениться под нового пользователя.
                            clearCache(true)
                            clearHistory()
                            clearFormData()
                            val cm = CookieManager.getInstance()
                            cm.removeAllCookies(null)
                            cm.flush()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)

                            webViewClient = object : WebViewClient() {
                                // «Войти через приложение» и любые другие
                                // не-web переходы: Android-аналог того, как
                                // iOS отдаёт vk:// системе. Приложение VK
                                // (если установлено) откроется, а страница в
                                // WebView дождётся подтверждения своим
                                // poll'ом. Нет приложения → browser-fallback.
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val url = request?.url?.toString() ?: return false
                                    return tryLaunchExternal(url, view)
                                }

                                @Suppress("DEPRECATION")
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    url: String?,
                                ): Boolean {
                                    return url != null && tryLaunchExternal(url, view)
                                }

                                override fun onPageStarted(
                                    view: WebView?,
                                    url: String?,
                                    favicon: android.graphics.Bitmap?,
                                ) {
                                    super.onPageStarted(view, url, favicon)
                                    android.util.Log.i(TAG_LOGIN, "page started: ${url?.take(120)}")
                                    // Логин-страница гонит те же bot-проверки,
                                    // что и captcha (navigator.webdriver и т.п.).
                                    view?.evaluateJavascript(ANTI_BOT_JS) { _ -> }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    val msg = "finished ${url?.take(120)}"
                                    android.util.Log.i(TAG_LOGIN, msg)
                                    log.info(LogSource.APP, "vk-login: $msg")
                                    // Белый экран == VK отдал blank-страницу
                                    // (bot-вердикт). Размер DOM покажет, живая
                                    // ли страница, прямо в logcat.
                                    view?.evaluateJavascript(
                                        "JSON.stringify({len:document.documentElement.outerHTML.length," +
                                            "txt:((document.body&&document.body.innerText)||'').slice(0,80)})",
                                    ) { res ->
                                        val dom = "[VKLogin] dom=${res?.take(200)}"
                                        android.util.Log.i(TAG_LOGIN, dom)
                                    }
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?,
                                ) {
                                    super.onReceivedError(view, request, error)
                                    val msg = "[VKLogin] error mainFrame=${request?.isForMainFrame == true} " +
                                        "code=${error?.errorCode} desc=${error?.description} url=${request?.url}"
                                    android.util.Log.w(TAG_LOGIN, msg)
                                    log.warn(LogSource.APP, msg)
                                }
                            }

                            webChromeClient = object : WebChromeClient() {
                                override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
                                    val line = "[VKLogin JS] [${msg?.messageLevel()}] ${msg?.message()} " +
                                        "(${msg?.sourceId()}:${msg?.lineNumber()})"
                                    android.util.Log.i(TAG_LOGIN, line)
                                    return true
                                }
                            }

                            // Загружаемся ТОЛЬКО после первой ненулевой
                            // раскладки. При loadUrl прямо из factory первая
                            // раскладка страницы идёт на 0×0, Chromium кеширует
                            // initial containing block нулевой высоты, и
                            // 100vh/100dvh навсегда резолвятся в 0 → html/body
                            // высотой 0 → страница id.vk.ru/auth схлопывается
                            // в чёрный экран (проверено замерами 2026-12-03:
                            // innerHeight=606, а vh=0). Релоад не помогает —
                            // кеш живёт на инстанс WebView.
                            var started = false
                            addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
                                if (!started && (r - l) > 0 && (b - t) > 0) {
                                    started = true
                                    this.loadUrl("https://vk.ru/")
                                }
                            }
                        }.also { webViewRef = it }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = statusText,
                color = Color(0xFFB0B0B8),
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose { webViewRef?.destroy() }
    }
}

private const val TAG_LOGIN = "VKLoginWV"

/**
 * Пробует отдать не-web переход системе — «Войти через приложение» VK и
 * ему подобные (intent://, vk://, vkauth://). Аналог того, как iOS
 * нативно открывает приложение VK из WKWebView. При неудаче (приложения
 * нет) уходит на S.browser_fallback_url из intent://, чтобы страница
 * продолжила свой web-фолбэк.
 */
internal fun tryLaunchExternal(url: String, view: WebView?): Boolean {
    if (url.startsWith("http://") || url.startsWith("https://")) return false
    return try {
        if (url.startsWith("intent://")) {
            val intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            intent.addCategory(Intent.CATEGORY_BROWSABLE)
            intent.setComponent(null)
            intent.setSelector(null)
            view?.context?.startActivity(intent)
            android.util.Log.i(TAG_LOGIN, "launched external intent (VK app)")
        } else {
            view?.context?.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            android.util.Log.i(TAG_LOGIN, "launched external scheme")
        }
        true
    } catch (e: Exception) {
        if (url.startsWith("intent://")) {
            val fallback = intentFallbackUrl(url)
            if (fallback != null) {
                android.util.Log.i(TAG_LOGIN, "no app for intent — opening fallback")
                view?.loadUrl(fallback)
                return true
            }
        }
        android.util.Log.w(TAG_LOGIN, "external launch failed: ${e.message}")
        false
    }
}

/**
 * Достаёт S.browser_fallback_url из intent://-строки (он там
 * URL-encoded). null — параметра нет.
 */
private fun intentFallbackUrl(intentUrl: String): String? {
    val i = intentUrl.indexOf("S.browser_fallback_url=")
    if (i < 0) return null
    var v = intentUrl.substring(i + "S.browser_fallback_url=".length)
    v = v.substringBefore(';').substringBefore("#Intent")
    if (v.isEmpty()) return null
    return try {
        java.net.URLDecoder.decode(v, "UTF-8")
    } catch (_: Exception) {
        v
    }
}

/**
 * Достаёт значение cookie по имени из набора `name=value; name2=value2`
 * (формат CookieManager.getCookie). Пустая строка — cookie нет.
 */
internal fun cookieValue(jar: String, name: String): String {
    for (pair in jar.split(';')) {
        val kv = pair.trim().split('=', limit = 2)
        if (kv.size == 2 && kv[0] == name && kv[1].isNotEmpty()) {
            return kv[1]
        }
    }
    return ""
}
