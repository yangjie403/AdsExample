package com.example.ads

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ads.ads.AdMobBanner
import com.example.ads.ads.AppAdManager
import com.example.ads.ads.NativeAdHandle
import com.example.ads.ads.NativeAdPlacement
import com.example.ads.ads.NativeAdRenderer
import com.example.ads.ads.NativeAdSlot
import com.example.ads.ui.theme.AdsExampleTheme

class MainActivity : ComponentActivity() {

    private val adManager by lazy { (application as App).ads }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                super.onResume(owner)
                adManager.onHostResumed(this@MainActivity)
            }

            override fun onPause(owner: LifecycleOwner) {
                super.onPause(owner)
                adManager.onHostPaused(this@MainActivity)
            }
        })

        setContent {
            AdsExampleTheme {
                val adsReady by adManager.adsReady.collectAsStateWithLifecycle()
                val nativeAds by adManager.nativeAds.collectAsStateWithLifecycle()
                val nativeAd = nativeAds[NativeAdSlot.HOME_FEED]
                HomeScreen(
                    adManager = adManager,
                    showBanner = adsReady,
                    showInter = { adManager.showInterstitialIfReady(this@MainActivity) },
                    showRewarded = { adManager.showRewardedIfReady(this@MainActivity) },
                    nativeAd = nativeAd,
                    nativeAdRenderer = adManager.nativeAdRenderer
                )
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        adManager.onHostWindowFocusChanged(this, hasFocus)
    }
}

@Composable
private fun HomeScreen(
    modifier: Modifier = Modifier,
    showInter: (() -> Unit) = {},
    showRewarded: (() -> Unit) = {},
    showBanner: Boolean = false,
    nativeAd: NativeAdHandle? = null,
    nativeAdRenderer: NativeAdRenderer? = null,
    adManager: AppAdManager? = null,
) {
    var feedRefreshKey by rememberSaveable {
        mutableIntStateOf(0)
    }
    Scaffold(modifier = modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(24.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(
                space = 20.dp,
                alignment = Alignment.CenterVertically
            )
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                modifier = Modifier.clickable {
                    showInter()
                },
                text = "展示插屏广告",
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                modifier = Modifier.clickable {
                    showRewarded.invoke()
                },
                text = "展示激励广告",
                style = MaterialTheme.typography.headlineMedium,
            )
            if (showBanner) {
                AdMobBanner()
            }
            if (adManager != null) {
                NativeAdPlacement(
                    manager = adManager,
                    slot = NativeAdSlot.HOME_FEED,
                    modifier = Modifier.fillMaxWidth(),
                    refreshKey = feedRefreshKey,
                )
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun HomeScreenPreview() {
    AdsExampleTheme(dynamicColor = false) {
        HomeScreen()
    }
}
