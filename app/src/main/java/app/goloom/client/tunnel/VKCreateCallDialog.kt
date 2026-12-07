package app.goloom.client.tunnel

import android.annotation.SuppressLint
import android.webkit.CookieManager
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

/**
 * Оверлей создания звонка VK — порт anton48/vk-turn-proxy-ios
 * VKOAuthWebView: получает user access_token со scope=calls через VK
 * OAuth implicit flow от сохранённого входа (cookies remixsid + p), а
 * вызывающий код затем дёргает calls.start с этим токеном.
 *
 * Флоу: oauth.vk.ru/authorize → id.vk.ru/auth → тап «Continue as
 * <user>» → oauth.vk.ru/blank.html#access_token=… Токен ловим из
 * фрагмента редиректа и отдаём в [onToken]. Cookies сажаем ДО загрузки:
 * remixsid — на .vk.ru, p — на .login.vk.ru (gate POST
 * login.vk.ru/?act=connect_internal видит cookie только если домен
 * покрывает хост — нюанс, выясненный anton48).
 *
 * Если cookies устарели, VK покажет форму входа вместо «Continue as» —
 * форма в этом флоу сломана (у VK), поэтому статусная строка явно
 * говорит: зайди в Настройки → Аккаунт VK и войди заново.
 *
 * Рендерится оверлеем в окне активити (не Dialog-окном) с теми же
 * фиксами WebView, что и VKLoginDialog (LayoutParams, отложенная
 * загрузка, force-dark off).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun VKCreateCallDialog(
    cookieHeader: String,
    onToken: (accessToken: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var finished by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Открываем VK ID…") }
    val appContext = LocalContext.current
    val log = remember(appContext) { LogStore.get(appContext) }

    fun finishOnce() {
        if (!finished) {
            finished = true
            webViewRef?.stopLoading()
            onDismiss()
        }
    }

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
                .fillMaxHeight(0.85f)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF1A1A1F))
                .padding(12.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Создание звонка VK",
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
                text = "Звонок создаётся от имени сохранённого входа в VK.",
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
                            // Те же фиксы, что в VKLoginDialog: явные
                            // LayoutParams (иначе vh=0 → чёрный экран),
                            // wide viewport, force-dark off.
                            layoutParams = android.widget.FrameLayout.LayoutParams(
                                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                            )
                            settings.useWideViewPort = true
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            if (android.os.Build.VERSION.SDK_INT >= 29) {
                                settings.forceDark = android.webkit.WebSettings.FORCE_DARK_OFF
                            }
                            settings.userAgentString = MOBILE_UA
                            clearCache(true)
                            clearHistory()
                            val cm = CookieManager.getInstance()
                            cm.removeAllCookies(null)
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            // Сажаем cookies сохранённого входа ДО загрузки:
                            // gate connect_internal видит только «свои» домены.
                            val remixsid = cookieValue(cookieHeader, "remixsid")
                            val p = cookieValue(cookieHeader, "p")
                            if (remixsid.isNotEmpty()) {
                                cm.setCookie(
                                    "https://vk.ru",
                                    "remixsid=$remixsid; Domain=.vk.ru; Path=/; Secure",
                                )
                            }
                            if (p.isNotEmpty()) {
                                cm.setCookie(
                                    "https://login.vk.ru",
                                    "p=$p; Domain=.login.vk.ru; Path=/; Secure",
                                )
                            }
                            cm.flush()
                            android.util.Log.i(
                                TAG_CREATE,
                                "planted cookies: remixsid=${remixsid.isNotEmpty()} p=${p.isNotEmpty()}",
                            )

                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: android.webkit.WebResourceRequest?,
                                ): Boolean {
                                    val url = request?.url?.toString() ?: return false
                                    // Токен приезжает фрагментом редиректа:
                                    // oauth.vk.ru/blank.html#access_token=…
                                    if (url.startsWith("https://oauth.vk.ru/blank.html")) {
                                        val token = fragmentValue(url, "access_token")
                                        if (!finished && token != null) {
                                            finished = true
                                            statusText = "Токен получен, создаём звонок…"
                                            android.util.Log.i(TAG_CREATE, "access_token captured")
                                            log.info(LogSource.APP, "vk-create-call: access token captured")
                                            onToken(token)
                                            onDismiss()
                                        }
                                        return true // blank.html — не страница для показа
                                    }
                                    if (url.startsWith("http://") || url.startsWith("https://")) {
                                        return false
                                    }
                                    return tryLaunchExternal(url, view)
                                }

                                @Suppress("DEPRECATION")
                                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                                    if (url != null && url.startsWith("https://oauth.vk.ru/blank.html")) {
                                        val token = fragmentValue(url, "access_token")
                                        if (!finished && token != null) {
                                            finished = true
                                            android.util.Log.i(TAG_CREATE, "access_token captured (deprecated path)")
                                            onToken(token)
                                            onDismiss()
                                        }
                                        return true
                                    }
                                    return url != null && tryLaunchExternal(url, view)
                                }

                                override fun onPageStarted(
                                    view: WebView?,
                                    url: String?,
                                    favicon: android.graphics.Bitmap?,
                                ) {
                                    super.onPageStarted(view, url, favicon)
                                    android.util.Log.i(TAG_CREATE, "page started: ${url?.take(120)}")
                                    // Токен приезжает фрагментом редиректа на
                                    // oauth.vk.ru/blank.html. Редирект СЕРВЕРНЫЙ
                                    // (302 от id.vk.ru), а shouldOverrideUrlLoading
                                    // на серверные редиректы не вызывается —
                                    // поэтому ловим здесь, до загрузки страницы.
                                    if (url != null && url.startsWith("https://oauth.vk.ru/blank.html")) {
                                        val token = fragmentValue(url, "access_token")
                                        if (!finished && token != null) {
                                            finished = true
                                            view?.stopLoading()
                                            statusText = "Токен получен, создаём звонок…"
                                            android.util.Log.i(TAG_CREATE, "access_token captured (redirect)")
                                            log.info(LogSource.APP, "vk-create-call: access token captured")
                                            onToken(token)
                                            onDismiss()
                                            return
                                        }
                                    }
                                    view?.evaluateJavascript(ANTI_BOT_JS) { _ -> }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    val u = url ?: ""
                                    android.util.Log.i(TAG_CREATE, "finished ${u.take(120)}")
                                    when {
                                        u.contains("id.vk.ru") ->
                                            statusText = "Подтвердите аккаунт, от имени которого создаётся звонок."
                                        u.contains("login.vk.ru") || u.contains("auth?") ->
                                            statusText = "Если открылась форма входа — cookies устарели. Выйдите и войдите заново: Настройки → Аккаунт VK."
                                    }
                                }
                            }

                            var started = false
                            addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
                                if (!started && (r - l) > 0 && (b - t) > 0) {
                                    started = true
                                    this.loadUrl(
                                        "https://oauth.vk.ru/authorize?client_id=6287487&scope=calls&response_type=token",
                                    )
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

private const val TAG_CREATE = "VKCreateCallWV"

/**
 * Достаёт значение из фрагмента URL (#a=b&c=d). null — параметра нет.
 */
private fun fragmentValue(url: String, name: String): String? {
    val i = url.indexOf('#')
    if (i < 0) return null
    for (part in url.substring(i + 1).split('&')) {
        val kv = part.split('=', limit = 2)
        if (kv.size == 2 && kv[0] == name && kv[1].isNotEmpty()) return kv[1]
    }
    return null
}
