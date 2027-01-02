package com.wangzan101.mika.domi

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.IntentCompat
import com.wangzan101.mika.R
import com.wangzan101.mika.core.model.ModelListResult
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.settings.*
import com.wangzan101.mika.settings.ui.models.ModelSetupViewModel
import com.wangzan101.mika.settings.ui.models.use
import com.wangzan101.mika.settings.ui.models.verifyMain
import com.wangzan101.mika.ui.components.*
import com.wangzan101.mika.ui.theme.*
import kotlinx.coroutines.*

private enum class Panel { Start, Wait, Install, Loading, Pick, All, Detail, Remove, Error }

@Composable
internal fun DomiHost(store: ProviderStore, done: () -> Unit) {
    // Android may reclaim Mika while the user is signing in. Persist only the public route.
    var route by rememberSaveable { mutableStateOf<String?>(null) }
    val incoming = DomiRequest.pending
    LaunchedEffect(incoming) {
        if (incoming != null) {
            route = if (incoming.detail) "detail" else incoming.product ?: "connect"
            DomiRequest.pending = null
        }
    }
    val active = route ?: return
    key(active) {
        val request = DomiRequest.Request(sources.find { it.id == active }?.id, active == "detail")
        Connection(store, request, done, close = { route = null })
    }
}

@Composable
private fun Connection(store: ProviderStore, request: DomiRequest.Request, done: () -> Unit, close: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val providers by store.providers.collectAsState()
    val provider = providers.firstOrNull { it.isDomi }
    var panel by rememberSaveable { mutableStateOf(if (request.detail && provider != null) Panel.Detail else Panel.Start) }
    var origin by rememberSaveable { mutableStateOf(panel) }
    var issue by rememberSaveable { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var readyFile by rememberSaveable { mutableStateOf(false) }
    var selection by rememberSaveable { mutableStateOf("") }
    var operation by rememberSaveable { mutableStateOf("connect") }
    val target = sources.find { it.id == request.product }
    val vm = remember { ModelSetupViewModel(store, scope) }
    fun fail(text: Int = R.string.domi_failed) { issue = text; panel = Panel.Error }
    fun back() {
        if (busy) return
        issue = 0
        when (panel) {
            Panel.All -> panel = Panel.Pick
            Panel.Remove -> panel = Panel.Detail
            Panel.Pick, Panel.Error, Panel.Install -> if (request.detail && provider != null) panel = Panel.Detail else close()
            else -> close()
        }
    }
    val link = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (operation == "models" && result.resultCode == Activity.RESULT_OK) {
            panel = Panel.Start
        } else if (operation != "connect" || result.resultCode != Activity.RESULT_OK) {
            if (origin == Panel.Detail || origin == Panel.Pick) panel = origin else close()
        } else {
            val payload = result.data
            val url = payload?.getStringExtra("base_url").orEmpty()
            val key = payload?.getStringExtra("api_key").orEmpty()
            payload?.removeExtra("api_key")
            if (ctx.domiStatus() != Installation.Ready || !validLocalLink(url, key)) {
                fail(R.string.domi_untrusted)
                return@rememberLauncherForActivityResult
            }
            fun receipt(name: String) = payload?.let { IntentCompat.getParcelableExtra(it, name, PendingIntent::class.java) }
                ?.takeIf { it.creatorPackage == DOMI }
            panel = Panel.Loading
            scope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) {
                        val resultList = store.listModels(ProviderConfig.Kind.OpenAiCompat, url, key)
                        check(resultList is ModelListResult.Ok && !resultList.fromCatalog)
                        ensureActive()
                        store.connectDomi(url, key, resultList.models)
                    }
                    DomiRequest.disconnect = receipt("disconnected")
                    runCatching { receipt("connected")?.send() }
                    val ids = saved.models.orEmpty().map { it.id }
                    val filtered = ids.filter { it.substringBefore('/').startsWith(request.product.orEmpty(), true) }
                    val choices = filtered.ifEmpty { ids }
                    selection = choices.firstOrNull { store.isMainModel(saved.id, it) }
                        ?: choices.firstOrNull { it.endsWith("/fast-model") } ?: choices.firstOrNull().orEmpty()
                    panel = if (origin == Panel.Detail && request.detail) Panel.Detail else Panel.Pick
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { fail() }
            }
        }
    }
    fun connect(op: String = "connect") {
        issue = 0
        val status = ctx.domiStatus()
        if (status != Installation.Ready) {
            if (status == Installation.Untrusted) fail(R.string.domi_untrusted) else panel = Panel.Install
            return
        }
        if (panel == Panel.Detail || panel == Panel.Pick) origin = panel
        operation = op
        panel = Panel.Wait
        runCatching { link.launch(linkIntent(request.product.takeIf { op == "connect" && origin == Panel.Start }, op)) }
            .onFailure { fail() }
    }
    val installer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (ctx.domiStatus() == Installation.Ready) connect()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (ctx.packageManager.canRequestPackageInstalls()) {
            runCatching { installer.launch(ctx.installDomi()) }.onFailure { fail() }
        }
    }
    fun install() {
        busy = true
        issue = 0
        scope.launch {
            try {
                if (!readyFile) readyFile = ctx.downloadDomi()
                if (!readyFile) issue = R.string.domi_unreleased
                else {
                    val intent = withContext(Dispatchers.IO) { ctx.installDomi() }
                    if (intent.action == Intent.ACTION_VIEW) installer.launch(intent) else permission.launch(intent)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { issue = R.string.domi_download_failed; readyFile = false }
            finally { busy = false }
        }
    }
    // A network call cannot survive process death. Reacquire the connection from the signed peer.
    var interrupted by remember { mutableStateOf(panel == Panel.Loading) }
    LaunchedEffect(panel) {
        if (panel == Panel.Start || (panel == Panel.Loading && interrupted)) {
            interrupted = false
            connect()
        }
    }
    if (panel == Panel.Wait || panel == Panel.Start) return
    val roles by store.roles.collectAsState()
    val options = remember(provider) {
        provider?.let { p ->
            val byId = ModelOptions.ofProvider(p, store.list()).associateBy { it.id }
            p.models.orEmpty().mapNotNull { byId[it.id] }.filter { it.chat != false }
        }.orEmpty()
    }
    val main = provider?.let { p -> options.find { store.isMainModel(p.id, it.id) } }
    fun choose() {
        val p = provider ?: return
        val id = selection
        if (busy || options.none { it.id == id }) return
        busy = true
        issue = 0
        scope.launch {
            try {
                if (vm.verifyMain(p, id) == null && withContext(Dispatchers.IO) { vm.use(ModelRole.Main, p, id, options) }) {
                    close()
                    done()
                } else issue = R.string.domi_probe_failed
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { issue = R.string.domi_probe_failed }
            finally { busy = false }
        }
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, dismissOnClickOutside = false)) {
        val c = MikaTheme.colors
        Surface(color = c.bg, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
                TopBar(stringResource(if (panel == Panel.All) R.string.domi_all else R.string.domi_connect),
                    MikaIcons.Back, ::back, stringResource(R.string.back))
                if (panel == Panel.All) {
                    AllModels(options, selection) { selection = it; issue = 0; panel = Panel.Pick }
                    return@Column
                }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                    Row(Modifier.fillMaxWidth().padding(top = 26.dp, bottom = 16.dp), horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically) {
                        Logo(size = 60)
                        Icon(MikaIcons.Link, null, Modifier.padding(horizontal = 14.dp).size(20.dp), tint = c.ink3)
                        Logo(R.drawable.domi_mika, 60)
                    }
                    val title = when (panel) {
                        Panel.Detail, Panel.Pick -> R.string.domi_connected
                        Panel.Install -> R.string.domi_hero
                        Panel.Remove -> R.string.domi_disconnect
                        Panel.Error -> R.string.domi_failed
                        else -> R.string.domi_sync
                    }
                    Text(stringResource(title), Modifier.fillMaxWidth(), style = MikaType.LargeTitle, textAlign = TextAlign.Center, color = c.ink)
                    val sub = when (panel) {
                        Panel.Detail -> stringResource(R.string.domi_local)
                        Panel.Pick -> stringResource(R.string.domi_count, options.size)
                        Panel.Install -> stringResource(R.string.domi_intro)
                        Panel.Remove -> stringResource(R.string.domi_remove_note)
                        else -> ""
                    }
                    if (sub.isNotBlank()) Text(sub, Modifier.fillMaxWidth().padding(top = 8.dp),
                        style = MikaType.Body, color = c.ink2, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(24.dp))
                    when (panel) {
                        Panel.Install -> {
                            GroupCard {
                                if (target != null) ListRow(null, target.label(), first = true)
                                ListRow(MikaIcons.Lock, stringResource(R.string.domi_local), first = target == null)
                                ListRow(MikaIcons.External, stringResource(R.string.domi_repo), "wangzan101/Domi",
                                    onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPO))) } }) { RowChevron() }
                            }
                        }
                        Panel.Pick -> {
                            GroupLabel(stringResource(R.string.domi_main))
                            GroupCard {
                                val selected = options.find { it.id == selection }
                                val shown = (listOfNotNull(selected) + options).distinctBy { it.id }.take(3).toSet()
                                options.filter { it in shown }.forEachIndexed { index, option ->
                                    ModelRow(option.id, selection == option.id, index == 0) { if (!busy) { selection = option.id; issue = 0 } }
                                }
                                if (options.size > 3) ListRow(null, stringResource(R.string.domi_all),
                                    onClick = { if (!busy) panel = Panel.All }) { RowValue(options.size.toString()); RowChevron() }
                                ListRow(MikaIcons.External, stringResource(R.string.domi_manage), first = options.isEmpty(),
                                    onClick = { if (!busy) connect("models") }) { RowChevron() }
                            }
                            if (main?.id != selection)
                                FooterNote(stringResource(if (options.isEmpty()) R.string.domi_empty else R.string.domi_cost))
                        }
                        Panel.Detail -> {
                            GroupCard {
                                ListRow(MikaIcons.Key, stringResource(R.string.domi_main), main?.id ?: "—", first = true,
                                    onClick = { selection = main?.id ?: options.firstOrNull()?.id.orEmpty(); panel = Panel.Pick }) { RowChevron() }
                                ListRow(MikaIcons.Refresh, stringResource(R.string.domi_refresh), onClick = { connect() }) { RowValue(options.size.toString()) }
                            }
                            GroupLabel("Domi")
                            GroupCard {
                                ListRow(MikaIcons.Person, stringResource(R.string.domi_subs), first = true, onClick = { connect("subscriptions") }) { RowChevron() }
                                ListRow(MikaIcons.External, stringResource(R.string.domi_manage), onClick = { connect("models") }) { RowChevron() }
                                ListRow(MikaIcons.Chart, stringResource(R.string.domi_usage), onClick = { connect("usage") }) { RowChevron() }
                            }
                            MikaButton(stringResource(R.string.domi_disconnect), { panel = Panel.Remove }, Modifier.fillMaxWidth(), ButtonKind.Text)
                        }
                        Panel.Loading -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally), color = c.ink)
                        else -> Unit
                    }
                }
                Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    if (issue != 0) FooterNote(stringResource(issue), color = c.bad)
                    val label = when (panel) {
                        Panel.Install -> if (readyFile) R.string.domi_install else R.string.domi_download
                        Panel.Pick -> when {
                            main?.id == selection -> R.string.domi_chat
                            roles.hasMain -> R.string.domi_switch
                            else -> R.string.domi_use
                        }
                        Panel.Detail -> if (main != null) R.string.domi_chat else R.string.domi_main
                        Panel.Remove -> R.string.domi_disconnect
                        Panel.Error -> R.string.domi_retry
                        else -> null
                    }
                    if (label != null) MikaButton(stringResource(if (busy) R.string.domi_busy else label), {
                        when (panel) {
                            Panel.Install -> install()
                            Panel.Pick -> if (main?.id == selection) { close(); done() } else choose()
                            Panel.Detail -> if (main != null) { close(); done() } else { selection = options.firstOrNull()?.id.orEmpty(); panel = Panel.Pick }
                            Panel.Remove -> {
                                provider?.let { store.removeProvider(it.id) }
                                runCatching {
                                    val receipt = DomiRequest.disconnect
                                    if (receipt != null) receipt.send()
                                    else if (ctx.domiStatus() == Installation.Ready) link.launch(linkIntent(null, "disconnect"))
                                }
                                DomiRequest.disconnect = null
                                close()
                            }
                            Panel.Error -> connect()
                            else -> Unit
                        }
                    }, Modifier.fillMaxWidth(), enabled = !busy && (panel != Panel.Pick || options.any { it.id == selection }))
                    if ((panel == Panel.Pick && main?.id != selection) || panel == Panel.Install || panel == Panel.Remove) {
                        MikaButton(stringResource(if (panel == Panel.Pick && roles.hasMain) R.string.domi_keep else R.string.cancel),
                            ::back, Modifier.fillMaxWidth(), ButtonKind.Text, enabled = !busy)
                    }
                }
            }
        }
    }
}
