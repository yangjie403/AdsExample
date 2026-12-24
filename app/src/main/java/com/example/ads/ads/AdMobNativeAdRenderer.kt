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
import com.google.android.libraries.ads.mobile.sdk.common.AdChoicesView
import com.google.android.libraries.ads.mobile.sdk.nativead.MediaView
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdView

internal class AdMobNativeAdRenderer : NativeAdRenderer {
    @Composable
    override fun Render(
        ad: NativeAdHandle,
        modifier: Modifier,
    ) {
        val admobAd = ad as? AdMobNativeAd ?: return

        AndroidView(
            modifier = modifier,
            factory = { context ->
                val nativeAdView = LayoutInflater.from(context)
                    .inflate(
                        R.layout.view_native_ad,
                        null,
                        false,
                    ) as NativeAdView

                bindNativeAd(
                    nativeAdView = nativeAdView,
                    ad = admobAd.sdkAd,
                )

                nativeAdView
            },
            onRelease = { nativeAdView ->
                nativeAdView.removeAllViews()
            },
        )
    }

    private fun bindNativeAd(
        nativeAdView: NativeAdView,
        ad: GmaNativeAd,
    ) {
        val attributionView =
            nativeAdView.findViewById<TextView>(R.id.native_ad_attribution)

        val adChoicesView =
            nativeAdView.findViewById<AdChoicesView>(R.id.native_ad_choices)

        val headlineView =
            nativeAdView.findViewById<TextView>(R.id.native_ad_headline)

        val advertiserView =
            nativeAdView.findViewById<TextView>(R.id.native_ad_advertiser)

        val mediaView =
            nativeAdView.findViewById<MediaView>(R.id.native_ad_media)

        val bodyView =
            nativeAdView.findViewById<TextView>(R.id.native_ad_body)

        val iconView =
            nativeAdView.findViewById<ImageView>(R.id.native_ad_icon)

        val callToActionView =
            nativeAdView.findViewById<Button>(R.id.native_ad_call_to_action)

        attributionView.visibility = View.VISIBLE

        headlineView.text = ad.headline.orEmpty()

        advertiserView.text = ad.advertiser.orEmpty()
        advertiserView.visibility =
            if (ad.advertiser.isNullOrBlank()) View.GONE else View.VISIBLE

        bodyView.text = ad.body.orEmpty()
        bodyView.visibility =
            if (ad.body.isNullOrBlank()) View.GONE else View.VISIBLE

        callToActionView.text = ad.callToAction.orEmpty()
        callToActionView.visibility =
            if (ad.callToAction.isNullOrBlank()) View.GONE else View.VISIBLE

        val icon = ad.icon?.drawable
        iconView.setImageDrawable(icon)
        iconView.visibility =
            if (icon == null) View.GONE else View.VISIBLE

        nativeAdView.headlineView =headlineView
        nativeAdView.advertiserView = advertiserView
        nativeAdView.bodyView = bodyView
        nativeAdView.iconView = iconView
        nativeAdView.callToActionView = callToActionView
        nativeAdView.adChoicesView = adChoicesView

        nativeAdView.registerNativeAd(
            ad,
            mediaView,
        )
    }
}