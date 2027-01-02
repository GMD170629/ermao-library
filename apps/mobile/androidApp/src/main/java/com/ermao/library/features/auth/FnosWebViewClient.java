package com.ermao.library.features.auth;

import android.graphics.Bitmap;
import android.net.Uri;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.util.function.Consumer;

final class FnosWebViewClient extends WebViewClient {
    private final Consumer<WebView> onGone;
    private final Runnable onFailure;
    private final Consumer<String> onOrigin;

    FnosWebViewClient(Consumer<WebView> onGone, Runnable onFailure, Consumer<String> onOrigin) {
        this.onGone = onGone;
        this.onFailure = onFailure;
        this.onOrigin = onOrigin;
    }

    @Override
    public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
        onGone.accept(view);
        return true;
    }

    @Override
    public void onPageStarted(WebView view, String url, Bitmap favicon) {
        Uri uri = Uri.parse(url);
        if ("https".equals(uri.getScheme()) && uri.getHost() != null) {
            String port = uri.getPort() > 0 ? ":" + uri.getPort() : "";
            onOrigin.accept("https://" + uri.getHost() + port);
        }
    }

    @Override
    public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
        if (request.isForMainFrame()) onFailure.run();
    }

    @Override
    public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
        if (request.isForMainFrame()) onFailure.run();
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        return !"https".equals(request.getUrl().getScheme());
    }
}
