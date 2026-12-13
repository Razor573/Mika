package com.wangzan101.mika.skills.ui

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import com.wangzan101.mika.core.learn.skills.SkillFetch
import com.wangzan101.mika.core.learn.skills.SkillOrigin
import com.wangzan101.mika.memory.ui.MemoryViewModel
import com.wangzan101.mika.ui.components.*
import com.wangzan101.mika.ui.components.MikaTextField
import com.wangzan101.mika.settings.ui.models.edit

/**
 * 技能市场:一个用户自己填的来源(GitHub 仓库 `owner/repo[@tag]`、仓库里的目录链接,或任意 zip 链接),
 * 读取、挑选、预览、加入都走「导入技能」同一条流程;仓库默认分支按 GitHub 给的来,不写死 main。
 */
@Composable
internal fun SkillMarketScreen(vm: MemoryViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("skill_market", Context.MODE_PRIVATE) }
    var repo by remember { mutableStateOf(prefs.getString("repo", null).orEmpty()) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }

    val sourceRow: @Composable () -> Unit = {
        GroupLabel(stringResource(R.string.market_source))
        GroupCard {
            ListRow(null, repo.ifEmpty { "owner/repository" }, first = true, onClick = { editing = true }) { RowChevron() }
        }
    }
    if (repo.isBlank()) {
        SubPage(stringResource(R.string.market_title), onBack) { sourceRow() }
    } else key(repo, refresh) {
        SkillImportScreen(vm, onBack, stringResource(R.string.market_title), autoSource = repo, autoKind = SkillOrigin.KIND_MARKET, header = sourceRow)
    }
    if (editing) {
        var value by rememberSaveable { mutableStateOf(repo) }
        MikaDialog(onDismissRequest = { editing = false }, title = { Text(stringResource(R.string.market_source)) },
            text = { MikaTextField(value, { value = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("GitHub") }, placeholder = { Text("owner/repository") }) },
            confirmButton = { TextButton({
                repo = value.trim()
                prefs.edit().putString("repo", repo).apply()
                editing = false
                refresh++
            }, enabled = validSource(value.trim())) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton({ editing = false }) { Text(stringResource(R.string.cancel)) } })
    }
}

private fun validSource(v: String) = SkillFetch.github(v) != null || v.startsWith("https://")
