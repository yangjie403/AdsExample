package com.example.ads.ads

import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd as GmaNativeAd
import com.example.ads.R
import com.google.android.libraries.ads.mobile.sdk.nativead.MediaView
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdView

internal class AdMobNativeAdRenderer : NativeAdRenderer {
    @Composable
    override fun Render(
        ad: NativeAdHandle,
        modifier: Modifier
    ) {
        val admobAd = ad as? AdMobNativeAd ?: return

        AndroidView(
            modifier = modifier,
            factory = { context ->
                val nativeAdView =
                    LayoutInflater.from(context)
                        .inflate(R.layout.view_native_ad, null, false) as NativeAdView
                bindNativeAd(nativeAdView, admobAd.sdkAd)
                nativeAdView
            },
            onRelease = { nativeAdView ->
                nativeAdView.removeAllViews()
            }
        )
    }

    private fun bindNativeAd(
        nativeAdView: NativeAdView,
        ad: GmaNativeAd,
    ) {
        val iconView = nativeAdView.findViewById<ImageView>(
            R.id.native_ad_icon,
        )
        val headlineView = nativeAdView.findViewById<TextView>(
            R.id.native_ad_headline,
        )
        val advertiserView = nativeAdView.findViewById<TextView>(
            R.id.native_ad_advertiser,
        )
        val mediaView = nativeAdView.findViewById<MediaView>(
            R.id.native_ad_media,
        )
        val bodyView = nativeAdView.findViewById<TextView>(
            R.id.native_ad_body,
        )
        val callToActionView = nativeAdView.findViewById<Button>(
            R.id.native_ad_call_to_action,
        )

        headlineView.text = ad.headline.orEmpty()
        advertiserView.text = ad.advertiser.orEmpty()
        bodyView.text = ad.body.orEmpty()
        callToActionView.text = ad.callToAction.orEmpty()

        ad.icon?.drawable?.let { icon ->
            iconView.setImageDrawable(icon)
        } ?: run {
            iconView.visibility = View.GONE
        }

        nativeAdView.headlineView = headlineView
        nativeAdView.advertiserView = advertiserView
        nativeAdView.bodyView = advertiserView
        nativeAdView.iconView = iconView
        nativeAdView.callToActionView = callToActionView

        nativeAdView.registerNativeAd(
            ad,
            mediaView,
        )
    }
}