package app.goloom.client.tunnel

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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

    Dialog(
        onDismissRequest = { finishOnce() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Column(
            modifier = Modifier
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
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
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
                                override fun onPageStarted(
                                    view: WebView?,
                                    url: String?,
                                    favicon: android.graphics.Bitmap?,
                                ) {
                                    super.onPageStarted(view, url, favicon)
                                    // Логин-страница гонит те же bot-проверки,
                                    // что и captcha (navigator.webdriver и т.п.).
                                    view?.evaluateJavascript(ANTI_BOT_JS) { _ -> }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    log.info(LogSource.APP, "vk-login: loaded ${url?.take(100)}")
                                }
                            }

                            loadUrl("https://vk.ru/")
                        }.also { webViewRef = it }
                    },
                    modifier = Modifier.fillMaxWidth(),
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
}

/**
 * Достаёт значение cookie по имени из набора `name=value; name2=value2`
 * (формат CookieManager.getCookie). Пустая строка — cookie нет.
 */
private fun cookieValue(jar: String, name: String): String {
    for (pair in jar.split(';')) {
        val kv = pair.trim().split('=', limit = 2)
        if (kv.size == 2 && kv[0] == name && kv[1].isNotEmpty()) {
            return kv[1]
        }
    }
    return ""
}
