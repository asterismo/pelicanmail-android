/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import io.github.asterismo.pelicanmail.data.MailMessage
import io.github.asterismo.pelicanmail.mail.Html
import java.io.ByteArrayInputStream

/** El HTML del mensaje: sin JavaScript, sin red y sin archivos del teléfono. */
@Composable
fun HtmlView(message: MailMessage, modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                lockDown(settings)
                setBackgroundColor(Color.WHITE)
                webViewClient = MessageClient(message)
                loadDataWithBaseURL(null, Html.forView(message.html.orEmpty()), "text/html", "utf-8", null)
            }
        },
        onRelease = { it.destroy() },
    )
}

@SuppressLint("SetJavaScriptEnabled")
private fun lockDown(s: WebSettings) {
    s.javaScriptEnabled = false
    s.blockNetworkLoads = true
    s.allowFileAccess = false
    s.allowContentAccess = false
    s.domStorageEnabled = false
    s.cacheMode = WebSettings.LOAD_NO_CACHE
    s.setGeolocationEnabled(false)
    s.useWideViewPort = true
    s.loadWithOverviewMode = true
    s.builtInZoomControls = true
    s.displayZoomControls = false
}

private class MessageClient(private val message: MailMessage) : WebViewClient() {

    /** Nada se pide afuera: una imagen incrustada sale del mensaje y el resto, vacío. */
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url.toString()
        if (url.startsWith("data:", ignoreCase = true) || url.startsWith("about:")) return null
        if (url.startsWith("cid:", ignoreCase = true)) {
            val part = message.part.inline(Html.percent(url.substring(4)))
            if (part != null && part.type.startsWith("image/")) {
                return WebResourceResponse(part.type, null, ByteArrayInputStream(part.bytes()))
            }
        }
        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
    }

    /** Los enlaces van al navegador, pero solo si los tocó una persona. */
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (request.hasGesture()) Outside.link(view.context, request.url.toString())
        return true
    }
}
