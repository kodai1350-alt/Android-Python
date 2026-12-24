package com.pythonrunner.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pythonrunner.app.BuildConfig
import com.pythonrunner.app.update.AppUpdateState
import com.pythonrunner.app.update.AppUpdater
import com.pythonrunner.app.update.Release

/** On the home screen, only while there is a new version of the app: what it is and the one button to get it. */
@Composable
fun AppUpdateBanner() {
    val state by AppUpdater.state.collectAsStateWithLifecycle()
    val release = releaseOf(state) ?: return
    Column(
        Modifier.fillMaxWidth().background(Color(0xFFEBFBEE), RoundedCornerShape(12.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("アプリの新しい版があります：${release.tag}", fontWeight = FontWeight.Bold, fontSize = 15.sp)
        UpdateSteps(state, release)
    }
}

/** In the app settings: the installed version, and a button to look for a newer one. */
@Composable
fun AppUpdateSection() {
    val context = LocalContext.current
    val state by AppUpdater.state.collectAsStateWithLifecycle()
    Section("アプリの更新") {
        Text("今の版：v${BuildConfig.VERSION_NAME}", fontSize = 13.sp)
        val release = releaseOf(state)
        if (release != null) {
            Text("新しい版があります：${release.tag}", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            UpdateSteps(state, release)
            return@Section
        }
        when (val s = state) {
            AppUpdateState.UpToDate -> Text("✓ 最新の版です", color = Green, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            is AppUpdateState.Failed -> Text(s.message, color = Red, fontSize = 13.sp)
            else -> Unit
        }
        val checking = state is AppUpdateState.Checking
        OutlinedButton(enabled = !checking, onClick = { AppUpdater.check(context, quietly = false) }) {
            Text(if (checking) "確かめています…" else "新しい版があるか確かめる")
        }
    }
}

private fun releaseOf(state: AppUpdateState): Release? = when (state) {
    is AppUpdateState.Available -> state.release
    is AppUpdateState.Downloading -> state.release
    is AppUpdateState.Ready -> state.release
    is AppUpdateState.Failed -> state.release
    else -> null
}

@Composable
private fun UpdateSteps(state: AppUpdateState, release: Release) {
    val context = LocalContext.current
    var allowFirst by rememberSaveable { mutableStateOf(false) }
    Text("Bot・ファイル・ライブラリ・設定は、そのまま残ります。今のアプリは消さないでください。", fontSize = 12.sp, color = Color.DarkGray)
    when (state) {
        is AppUpdateState.Downloading -> {
            Text("ダウンロード中 ${state.percent}%", fontSize = 13.sp)
            LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth())
        }
        is AppUpdateState.Ready -> {
            if (allowFirst) {
                Text("「この提供元のアプリを許可」をオンにして戻り、もう一度「インストールする」を押してください（最初の1回だけ）。", fontSize = 13.sp, color = Orange)
            }
            Text("動いているBotは一度止まり、更新が終わると自動で動き出します。", fontSize = 12.sp, color = Color.DarkGray)
            Button(onClick = { allowFirst = !AppUpdater.install(context, release) }) { Text("インストールする") }
        }
        else -> {
            if (state is AppUpdateState.Failed) Text(state.message, color = Red, fontSize = 13.sp)
            Button(onClick = { AppUpdater.download(context, release) }) {
                Text("更新する（${release.size / (1024 * 1024)}MB）")
            }
        }
    }
}
