package animiru.feature.ncoverlay

import android.view.ViewGroup
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.tachiyomi.ui.player.Dialogs
import eu.kanade.tachiyomi.ui.player.PlayerViewModel
import kotlinx.coroutines.flow.first
import mihon.app.di.appGraph
import tachiyomi.presentation.core.util.collectAsState

/**
 * 映像の上に重ねるコメント層と、その設定ダイアログ。
 * タッチを奪わないよう、PlayerScreenではGestureHandlerより下に置く。
 */
@Composable
fun NcOverlayLayer(viewModel: PlayerViewModel) {
    val context = LocalContext.current
    val appGraph = remember { context.appGraph }
    val prefs = remember { appGraph.playerPreferences }
    val enabled by prefs.ncOverlayEnabled.collectAsState()
    val opacity by prefs.ncOverlayOpacity.collectAsState()

    val controller = remember {
        NcOverlayController(context.applicationContext, appGraph.networkHelper.client, prefs, appGraph.getTracks)
    }
    DisposableEffect(controller) { onDispose { controller.destroy() } }

    val stateData by viewModel.stateData.collectAsStateWithLifecycle()
    val uiData by viewModel.uiData.collectAsStateWithLifecycle()
    val duration by viewModel.propFlow<Int>("duration").collectAsStateWithLifecycle()
    val timePos by viewModel.propFlow<Int>("time-pos").collectAsStateWithLifecycle()
    // 一時停止・読み込み待ち・シーク中など、再生が進んでいない間はtrue
    val coreIdle by viewModel.propFlow<Boolean>("core-idle").collectAsStateWithLifecycle()
    val speed by viewModel.propFlow<Float>("speed").collectAsStateWithLifecycle()

    val anime = stateData.currentAnime
    val episode = stateData.currentEpisode

    val currentEnabled by rememberUpdatedState(enabled)
    // 話が変わった直後のdurationは前の話のものなので、新しい話を読み込み終えるまで使わない
    val currentDuration by rememberUpdatedState(duration.takeUnless { uiData.isLoadingEpisode })

    // 話が変わったときだけ。表示の切り替えや、シークで開き直したときの長さの変化では検索し直さない
    LaunchedEffect(episode?.id) {
        if (anime == null || episode == null) return@LaunchedEffect
        val sec = snapshotFlow { currentDuration }.first { (it ?: 0) > 0 }!!
        val number = episode.episodeNumber.let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() }
        controller.onEpisode(anime.id, anime.title, number, sec, autoSearch = currentEnabled)
    }
    LaunchedEffect(enabled) {
        if (enabled) controller.onEnabled()
    }

    // 秒が変わるたび・再生状態が変わるたびに基準時刻を渡し、間はJS側で補間する
    LaunchedEffect(enabled, timePos, coreIdle, speed) {
        controller.sync(
            timeSec = viewModel.mpv.getPropertyDouble("time-pos") ?: 0.0,
            playing = enabled && coreIdle == false,
            speed = speed?.toDouble() ?: 1.0,
        )
    }

    if (enabled) {
        AndroidView(
            // 表示を切り替えるたび同じWebViewを付け直すので、前の親から外しておく
            factory = { controller.webView.also { (it.parent as? ViewGroup)?.removeView(it) } },
            update = { it.alpha = opacity },
            modifier = Modifier.fillMaxSize(),
        )
    }

    val dialogShown = uiData.dialogShown == Dialogs.NcOverlay
    LaunchedEffect(dialogShown) {
        if (dialogShown) controller.onDialogShown()
    }

    if (dialogShown) {
        NcOverlayDialog(
            controller = controller,
            enabled = enabled,
            onEnabledChange = prefs.ncOverlayEnabled::set,
            opacity = opacity,
            onOpacityChange = prefs.ncOverlayOpacity::set,
            onDismissRequest = { viewModel.setDialog(Dialogs.None) },
        )
    }
}
