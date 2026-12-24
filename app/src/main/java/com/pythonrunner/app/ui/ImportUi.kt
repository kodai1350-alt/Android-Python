package com.pythonrunner.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import com.pythonrunner.app.files.UpdateItem
import com.pythonrunner.app.files.UpdatePlan
import com.pythonrunner.app.files.Resolution
import com.pythonrunner.app.service.ImportState

/** The one way in: 📥 取り込む, then a file (.py, ZIP, anything) or a whole folder. */
@Composable
fun ImportButton(enabled: Boolean, onPickFile: () -> Unit, onPickFolder: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = enabled, onClick = { open = true }) { Text("📥 取り込む") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("ファイルを選ぶ（.py・ZIP など）") },
                onClick = { open = false; onPickFile() },
            )
            DropdownMenuItem(text = { Text("フォルダを選ぶ") }, onClick = { open = false; onPickFolder() })
        }
    }
}

/** Progress, the overwrite question and failures of an import. Done is handled by the screen. */
@Composable
fun ImportStateView(
    state: ImportState,
    onConfirm: (Resolution) -> Unit,
    onAnswerUpdate: (isUpdate: Boolean) -> Unit,
    onUpdate: (keep: Set<String>) -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit,
    onName: (String) -> Unit = {},
) {
    when (state) {
        is ImportState.Working -> Column(Modifier.fillMaxWidth()) {
            Text("取り込み中 ${state.percent}%", fontSize = 13.sp)
            LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth())
        }
        is ImportState.Confirm -> ReplaceOrSkipDialog(state.clashes, state.folderLabel, onDone = onConfirm, onCancel = onCancel)
        is ImportState.AskUpdate -> AskUpdateDialog(state.name, onAnswerUpdate, onCancel)
        is ImportState.ConfirmUpdate -> UpdateDialog(state.plan, onUpdate, onCancel)
        is ImportState.Failed -> Column {
            Text(state.message, color = Color(0xFFE03131), fontSize = 13.sp)
            TextButton(onClick = onClose) { Text("閉じる") }
        }
        is ImportState.ChooseName -> ChooseNameDialog(state, onConfirm = onName, onCancel = onCancel)
        ImportState.Idle, is ImportState.Done -> Unit
    }
}

/** The picked folder or ZIP has a start file on top: most likely the bot's new version, not a folder to put in it. */
@Composable
private fun AskUpdateDialog(name: String, onAnswer: (isUpdate: Boolean) -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("『$name』の新しい版ですか？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("選んだものは、Bot全体のように見えます。", fontSize = 13.sp)
                Button(onClick = { onAnswer(true) }, modifier = Modifier.fillMaxWidth()) { Text("はい、新しい版に更新する") }
                Text("Botの記憶は残ります。前の版はごみ箱に入ります。", fontSize = 12.sp, color = Color.DarkGray)
                OutlinedButton(onClick = { onAnswer(false) }, modifier = Modifier.fillMaxWidth()) { Text("いいえ、中に追加するだけ") }
                Text("今のファイルはそのままで、選んだものを中に入れます。", fontSize = 12.sp, color = Color.DarkGray)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onCancel) { Text("やめる") } },
    )
}

/**
 * Before an update: the bot's memory that stays and the old files that go to the bin, each with a tick to
 * change that. Without a record of earlier imports the lists are a guess, and the dialog says so.
 */
@Composable
private fun UpdateDialog(plan: UpdatePlan, onUpdate: (keep: Set<String>) -> Unit, onCancel: () -> Unit) {
    var keep by remember(plan) { mutableStateOf(plan.memory.map { it.path }.toSet()) }
    fun toggle(path: String) {
        keep = if (path in keep) keep - path else keep + path
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("新しい版に更新します") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (plan.mainFile == null) {
                    Text(
                        "⚠ 選んだものの中に、最初に実行するファイル（main.py など）が見つかりません。選んだフォルダが合っているか確かめてください。",
                        fontSize = 13.sp, color = Color(0xFFC92A2A), fontWeight = FontWeight.Bold,
                    )
                }
                Text("新しい版：${plan.files.size} 個のファイル", fontSize = 13.sp)
                if (plan.isGuess && (plan.memory.isNotEmpty() || plan.old.isNotEmpty())) {
                    Text(
                        "このBotを更新するのは初めてなので、記憶かどうかは予想です。残したいものに ✓ が付いているか確かめてください（次からは自動で分かります）。",
                        fontSize = 12.sp, color = Color(0xFFD9480F),
                    )
                }
                FileChoices("✓ が付いたものは残ります（Botの記憶）", plan.memory, keep, ::toggle) { null }
                if (plan.memory.isEmpty()) Text("Botの記憶（Botが書いたファイル）は見つかりませんでした", fontSize = 13.sp)
                if (plan.lockedCount > 0) Text("ほかに、鍵やデータベース ${plan.lockedCount} 個も必ず残ります。", fontSize = 12.sp, color = Color.DarkGray)
                FileChoices("前の版のファイル（ごみ箱に入ります）", plan.old, keep, ::toggle) {
                    if (plan.replaced(it)) "新しい版のものに替わります" else null
                }
                Text("動いているBotは、更新の間だけ止めます。前の版は、ファイル画面の「ごみ箱」から戻せます。", fontSize = 12.sp, color = Color.DarkGray)
            }
        },
        confirmButton = { TextButton(onClick = { onUpdate(keep) }) { Text("更新する") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("やめる") } },
    )
}

@Composable
private fun FileChoices(title: String, items: List<UpdateItem>, keep: Set<String>, onToggle: (String) -> Unit, note: (UpdateItem) -> String?) {
    if (items.isEmpty()) return
    var all by remember(items) { mutableStateOf(false) }
    Text(title, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    (if (all) items else items.take(5)).forEach { item ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().toggleable(value = item.path in keep, onValueChange = { onToggle(item.path) }),
        ) {
            Checkbox(checked = item.path in keep, onCheckedChange = null, modifier = Modifier.padding(6.dp))
            Column {
                Text(item.path, fontSize = 13.sp)
                note(item)?.let { Text(it, fontSize = 11.sp, color = Color.DarkGray) }
            }
        }
    }
    if (!all && items.size > 5) TextButton(onClick = { all = true }) { Text("…ほか ${items.size - 5} 個を見る", fontSize = 13.sp) }
}

/** The new bot's name, prefilled from the picked file or folder; the folder in PythonRunner gets it too. */
@Composable
fun ChooseNameDialog(state: ImportState.ChooseName, onConfirm: (String) -> Unit, onCancel: () -> Unit) {
    var name by remember(state) { mutableStateOf(state.suggested) }
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Botの名前") },
        text = {
            Column {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("名前") })
                Text("ドキュメント › PythonRunner › ${name.trim()} に置かれます", fontSize = 12.sp, color = Color.DarkGray)
                state.error?.let { Text(it, color = Color(0xFFE03131), fontSize = 13.sp) }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(name) }) { Text("追加する") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("やめる") } },
    )
}

/** Files changed under a running bot: it keeps the old code until it starts again. */
@Composable
fun RestartDialog(onRestart: () -> Unit, onLater: () -> Unit) {
    AlertDialog(
        onDismissRequest = onLater,
        text = { Text("今すぐBotを再起動しますか？（再起動するまで新しい中身は使われません）") },
        confirmButton = { TextButton(onClick = onRestart) { Text("再起動する") } },
        dismissButton = { TextButton(onClick = onLater) { Text("あとで") } },
    )
}
