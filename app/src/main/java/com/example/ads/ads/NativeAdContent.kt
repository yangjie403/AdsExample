package com.example.ads.ads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier

@Composable
fun NativeAdContent(
    renderer: NativeAdRenderer,
    ad: NativeAdHandle,
    modifier: Modifier = Modifier
) {
    key(ad) {
        renderer.Render(ad = ad, modifier = modifier)
    }
}