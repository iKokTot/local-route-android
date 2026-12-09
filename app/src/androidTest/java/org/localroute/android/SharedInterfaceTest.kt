package org.localroute.android

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Проверка интерфейса на установленном APK без смены профилей и запуска сетевых движков. */
class SharedInterfaceTest {
    @Test fun updateCardIsCompactEscapedAndDoesNotDisableConnectionControls() {
        attach()
        js("navigate('control');window.savedUpdates=state.updates;state.updates={available:true,showCard:true,version:'0.24.17',notes:'<img src=x onerror=alert(1)>',checking:false};renderUpdates()")
        assertEquals(true,js("Boolean(document.querySelector('#update-card').offsetParent)"))
        assertEquals(false,js("document.querySelector('#update-card details').open"))
        assertEquals(false,js("Boolean(document.querySelector('#update-notes img'))"))
        assertEquals(false,js("document.querySelector('#start-dpi').disabled"))
        js("navigate('settings')")
        assertEquals(true,js("Boolean(document.querySelector('#check-updates').offsetParent)"))
        assertEquals(true,js("Boolean(document.querySelector('#settings-download-update').offsetParent)"))
        js("state.updates={available:false,showCard:false,message:'Не удалось проверить обновления. Попробуйте позже.'};renderUpdates()")
        assertEquals(false,js("Boolean(document.querySelector('#update-card').offsetParent)"))
        assertEquals(true,js("document.querySelector('#update-status').textContent.includes('Попробуйте позже')"))
        js("state.updates=window.savedUpdates;renderUpdates();navigate('control')")
    }
    @Test fun dpiPrimaryStartsWithoutPresetWizardAndStopsAgain() {
        attach()
        js("navigate('lab')")
        assertEquals(false,js("document.querySelector('#start-saved-dpi').disabled"))
        assertEquals(false,js("Boolean(document.querySelector('[data-auto-select]').offsetParent)"))
        js("document.querySelector('#start-saved-dpi').click()")
        try {
            await("!pending && state.active")
            assertEquals(false,js("state.dpiTrial.pendingConfirmation"))
            assertEquals(false,js("Boolean(document.querySelector('#android-dpi-feedback').offsetParent)"))
            assertEquals(false,js("Boolean(document.querySelector('#test-results').offsetParent)"))
            assertEquals("Остановить DPI",js("document.querySelector('#start-saved-dpi').textContent"))
            assertEquals(false,js("document.querySelector('#start-saved-dpi').disabled"))
            val completed=org.localroute.android.tunnel.CombinedRuntime.state.value.completed
            js("document.querySelector('[data-help-mode=dpi]').click();document.querySelector('#mode-help-dialog [data-help-action=restart]').click()")
            await("!pending && state.active")
            assertTrue(org.localroute.android.tunnel.CombinedRuntime.state.value.completed>completed)
        } finally {
            js("document.querySelector('#start-saved-dpi').click()")
            await("!pending && !state.active")
            js("navigate('control')")
        }
    }
    @Test fun recoveryActionsAreAvailableAndResetDoesNotEraseVpn() {
        attach()
        js("navigate('lab');document.querySelector('[data-help-mode=dpi]').click()")
        await("Boolean(document.querySelector('#mode-help-dialog')?.open)")
        assertEquals(true,js("document.querySelector('#mode-help-dialog').textContent.includes('Скопировать отчёт')"))
        instrumentation.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }
        await("!document.querySelector('#mode-help-dialog')")
        js("navigate('settings');document.querySelector('[data-mode-settings=lab]').open=true;document.querySelector('#android-dpi-profile').open=true;document.querySelector('#dpi-command').value='--tlsrec 1+s';document.querySelector('#save-dpi-command').click()")
        await("!pending && state.dpiCommand==='--tlsrec 1+s'")
        js("window.beforeReset=JSON.stringify([state.vlessServers,state.vless,state.bypassApps]);document.querySelector('#reset-dpi-command').click()")
        await("Boolean(document.querySelector('#confirmation-dialog')?.open)")
        js("document.querySelector('#confirmation-dialog .primary').click()")
        await("!pending && state.dpiCommand.includes('-Kt,h')")
        assertEquals(true,js("JSON.stringify([state.vlessServers,state.vless,state.bypassApps])===window.beforeReset"))
        js("navigate('control')")
    }
    @Test fun unsavedDpiCommandRequiresExplicitDiscard() {
        attach()
        js("navigate('lab');navigate('settings');document.querySelector('#android-dpi-profile').open=true;document.querySelector('#dpi-command').value='--tlsrec 1+s';document.querySelector('#dpi-command').dispatchEvent(new Event('input',{bubbles:true}));document.querySelector('#back-settings').click()")
        await("Boolean(document.querySelector('#confirmation-dialog')?.open)")
        instrumentation.runOnMainSync {activity.onBackPressedDispatcher.onBackPressed()}
        await("!document.querySelector('#confirmation-dialog')")
        assertEquals("settings",js("currentPage"))
        assertEquals("--tlsrec 1+s",js("document.querySelector('#dpi-command').value"))
        js("document.querySelector('#back-settings').click()")
        await("Boolean(document.querySelector('#confirmation-dialog')?.open)")
        js("document.querySelector('#confirmation-dialog .primary').click()")
        await("currentPage==='lab' && !dirty('dpi')")
        assertEquals(true,js("document.querySelector('#dpi-command').value===state.dpiCommand"))
        js("navigate('control')")
    }
    @Test fun obsoleteDpiChecksStayHiddenEvenWhenLegacyTrialIsPresent() {
        attach()
        js("navigate('lab');state.dpiTrial={pendingConfirmation:true,candidate:'old',hasNext:true};renderState()")
        assertEquals(false,js("Boolean(document.querySelector('#android-dpi-feedback').offsetParent)"))
        js("navigate('settings');document.querySelector('[data-mode-settings=lab]').open=true")
        assertEquals(false,js("Boolean(document.querySelector('#strategy-tests').offsetParent)"))
        js("refreshState();navigate('control')")
    }
    @Test fun overviewHasOnlySupportedModes() {
        attach()
        js("navigate('control')")
        assertEquals(3, (js("document.querySelectorAll('.component-grid .component-card').length") as Number).toInt())
        assertEquals(false, js("Boolean(document.querySelector('#openflux-card, #openflux-dialog'))"))
        assertEquals(false, js("'openFlux' in state"))
    }
    @Test fun telegramPortAndFailedUpstreamNeverShowReady() {
        attach()
        try {
            fun label(verified: String, error: String) = js("state.telegramActive=true;state.telegramBusy=false;state.telegramVerified=$verified;state.telegramUpstreamError=$error;renderState();document.querySelector('#telegram-state').textContent")
            assertEquals("Порт открыт", label("null", "null"))
            assertEquals("Ответ получен", label("true", "null"))
            assertEquals("Нет ответа", label("false", "null"))
            assertEquals("Сбой соединения", label("true", "'Ошибка маршрута'"))
        } finally { js("refreshState()") }
    }
    @Test fun connectionReportIsCompactAndDiagnosticsHaveInsets() {
        attach()
        js("navigate('routes');renderVlessReport({results:[{label:'example.com',success:true,detail:'HTTPS-ответ получен',durationMs:123},{label:'www.wikipedia.org',success:false,level:'warning',detail:'Сайт ответил HTTP 403; это не обрыв VPN',durationMs:456}]})")
        assertEquals(true,js("document.querySelector('#vless-test-results').textContent.includes('Соединение через сервер работает')"))
        assertEquals(false,js("document.querySelector('#vless-test-results details').open"))
        assertEquals(true,js("document.querySelector('#vless-test-results').textContent.includes('123 мс')"))
        assertEquals(false,js("document.querySelector('#vless-test-results').textContent.includes('0 мс')"))
        js("navigate('settings');document.querySelector('.diagnostics-settings').open=true")
        assertEquals(true,js("parseFloat(getComputedStyle(document.querySelector('.diagnostics-settings')).paddingLeft)>=16"))
        assertEquals(true,js("parseFloat(getComputedStyle(document.querySelector('#technical-log')).marginTop)>=16"))
        js("navigate('control')")
    }
    /** Explicit manual diagnostic only: uses the profile entered by the owner, never prints it. */
    @Test fun manualChatGptChromeCapture() {
        org.junit.Assume.assumeTrue("Explicit owner-profile diagnostic only",InstrumentationRegistry.getArguments().getString("manualProfile")=="1")
        attach()
        js("navigate('routes');if(!state.vlessActive)document.querySelector('#start-vless').click()")
        await("!pending && state.vlessActive")
        for(ip in listOf("172.64.155.209","104.18.32.47","2606:4700:4408::ac40:9bd1")) {
            val result=runCatching {
                java.net.Socket().use { tcp ->
                    tcp.connect(java.net.InetSocketAddress("127.0.0.1",1081),3000);tcp.soTimeout=10000
                    val input=java.io.DataInputStream(tcp.getInputStream());val output=tcp.getOutputStream()
                    output.write(byteArrayOf(5,1,2));output.flush()
                    require(input.readUnsignedByte()==5 && input.readUnsignedByte()==2)
                    val user="localroute".toByteArray();val pass=requireNotNull(org.localroute.android.tunnel.VlessGateway.password).toByteArray()
                    output.write(byteArrayOf(1,user.size.toByte())+user+byteArrayOf(pass.size.toByte())+pass);output.flush()
                    require(input.readUnsignedByte()==1 && input.readUnsignedByte()==0)
                    val addr=java.net.InetAddress.getByName(ip).address
                    output.write(byteArrayOf(5,1,0,if(addr.size==4)1 else 4)+addr+byteArrayOf(1,-69));output.flush()
                    require(input.readUnsignedByte()==5 && input.readUnsignedByte()==0)
                    input.readUnsignedByte();val count=when(input.readUnsignedByte()){1->4;4->16;3->input.readUnsignedByte();else->error("SOCKS")};input.readFully(ByteArray(count+2))
                    (javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory).createSocket(tcp,"chatgpt.com",443,true).use { socket ->
                        (socket as javax.net.ssl.SSLSocket).startHandshake()
                        socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: chatgpt.com\r\nConnection: close\r\n\r\n".toByteArray())
                        socket.getInputStream().bufferedReader().readLine()
                    }
                }
            }.fold({it ?: "EOF"},{"${it.javaClass.simpleName}: ${it.message}"})
            android.util.Log.i("RouteAddressProbe","$ip => $result")
        }
        org.localroute.android.core.DiagnosticJournal.clear()
        org.localroute.android.tunnel.VpnDiagnostics.startCapture()
        instrumentation.targetContext.startActivity(Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://chatgpt.com")).setPackage("com.android.chrome").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        SystemClock.sleep(20000)
        val shot=instrumentation.uiAutomation.takeScreenshot()
        if(shot!=null) {
            java.io.File(instrumentation.targetContext.getExternalFilesDir(null),"chatgpt-vpn.png").outputStream().use { shot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
            shot.recycle()
        }
        android.util.Log.i("RouteAddressProbe","Page screenshot captured with VPN state=${org.localroute.android.tunnel.VlessRuntime.state.value.state.javaClass.simpleName}")
        org.localroute.android.tunnel.VpnDiagnostics.stopCapture()
        org.localroute.android.core.DiagnosticJournal.lines.value.forEach { android.util.Log.i("RouteManualCapture",it) }
    }
    @Test fun saturatedDiagnosticReportReachesClipboardWithoutTruncation() {
        attach()
        val journal=org.localroute.android.core.DiagnosticJournal
        journal.clear()
        org.localroute.android.telegram.TelegramProxyRuntime.log("TG_SESSION_SENTINEL")
        org.localroute.android.tunnel.VpnDiagnostics.startCapture()
        // More than both ring limits: mimic a busy phone rather than a three-line fixture.
        repeat(1500) { index ->
            org.localroute.android.tunnel.VpnDiagnostics.acceptLine("DEBUG [${10000+index} 1ms] diagnostic-load-$index outbound/vless to capture.example:443 " + "x".repeat(250))
        }
        org.localroute.android.tunnel.VpnDiagnostics.acceptLine("INFO [99999 2ms] REPORT_END_SENTINEL token=MUST_BE_MASKED")
        js("navigate('settings');document.querySelector('.diagnostics-settings').open=true;document.querySelector('#export-diagnostics').click()")
        await("!pending")
        var report=""
        instrumentation.runOnMainSync {
            report=instrumentation.targetContext.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text.toString()
        }
        val expected=journal.lines.value.joinToString("\n") { org.localroute.android.core.DiagnosticRedactor.clean(it) }
        assertTrue("Clipboard lost journal tail: chars=${report.length}, expected=${expected.length}, tail=${report.takeLast(250)}",report.endsWith(expected+"\n"))
        assertTrue(report.contains("REPORT_END_SENTINEL"))
        assertTrue("TG context must survive a saturated VPN journal", report.contains("TG_SESSION_SENTINEL"))
        assertFalse(report.contains("MUST_BE_MASKED"))
        assertFalse(report.contains("diagnostic-load-0 "))
        assertTrue("Test must exercise long report",report.length>100_000)
        assertFalse(org.localroute.android.tunnel.VpnDiagnostics.capturing())
        println("DIAGNOSTIC_CLIPBOARD_VERIFIED chars=${report.length} lines=${journal.lines.value.size} tail=present")
    }
    @Test fun shortCaptureRecordsNonErrorConnectionsAndStopsOnCopy() {
        attach()
        js("navigate('settings');document.querySelector('.diagnostics-settings').open=true;document.querySelector('#capture-diagnostics').click()")
        await("!pending")
        assertTrue(org.localroute.android.tunnel.VpnDiagnostics.capturing())
        org.localroute.android.tunnel.VpnDiagnostics.acceptLine("INFO [314 0ms] outbound/vless[vless-out]: connection to capture.example:443")
        org.localroute.android.tunnel.VpnDiagnostics.acceptLine("DEBUG [314 30s] flow closed: idle timeout token=CAPTURE_SECRET")
        js("document.querySelector('#export-diagnostics').click()")
        await("!pending")
        assertFalse(org.localroute.android.tunnel.VpnDiagnostics.capturing())
        var report=""
        instrumentation.runOnMainSync {
            report=instrumentation.targetContext.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text.toString()
        }
        assertTrue(report.contains("capture.example:443"));assertTrue(report.contains("idle timeout"))
        assertFalse(report.contains("CAPTURE_SECRET"))
    }
    @Test fun errorReportCopiesContextAndMasksSecrets() {
        attach()
        val uuid="00000000-0000-4000-8000-000000000000"
        org.localroute.android.tunnel.VpnDiagnostics.acceptLine("INFO[0001] [123 0ms] inbound/tun: inbound connection to diagnostic.example:443")
        org.localroute.android.tunnel.VpnDiagnostics.acceptLine("INFO[0001] [123 0ms] outbound/vless[vless-out]: outbound connection to diagnostic.example:443")
        org.localroute.android.tunnel.VpnDiagnostics.acceptLine("ERROR[0001] [123 3ms] connection refused vless://$uuid@private.example:443 token=DO_NOT_EXPORT")
        js("navigate('settings');document.querySelector('.diagnostics-settings').open=true;document.querySelector('#export-diagnostics').click()")
        await("!pending")
        var report=""
        instrumentation.runOnMainSync {
            val clipboard=instrumentation.targetContext.getSystemService(android.content.ClipboardManager::class.java)
            report=clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        }
        assertTrue(report.contains("Local Route — отчёт диагностики"))
        assertTrue(report.contains(BuildConfig.VERSION_NAME))
        assertTrue(report.contains("diagnostic.example:443"));assertTrue(report.contains("vless-out"))
        assertFalse(report.contains(uuid));assertFalse(report.contains("DO_NOT_EXPORT"));assertFalse(report.contains("vless://"))
        js("document.querySelector('#clear-diagnostics').click()")
        await("Boolean(document.querySelector('#confirmation-dialog')?.open)")
        js("document.querySelector('#confirmation-dialog .outlined').click();navigate('control')")
        val file=java.io.File(instrumentation.targetContext.filesDir,"diagnostics/errors.txt")
        val deadline=SystemClock.uptimeMillis()+5000
        while(SystemClock.uptimeMillis()<deadline && (!file.exists() || !file.readText().contains("diagnostic.example")))SystemClock.sleep(100)
        val disk=file.readText()
        assertTrue(disk.contains("diagnostic.example"));assertFalse(disk.contains(uuid));assertFalse(disk.contains("DO_NOT_EXPORT"))
    }
    @Test fun runningAndVerifiedAreDifferentStates() {
        attach()
        js("window.savedAuditState=state;state={...state,vlessActive:true,vlessConfigured:true,vpnCheck:{verified:null},networkAvailable:true};renderState()")
        try {
            assertEquals("Включён",js("document.querySelector('#vless-state').textContent"))
            assertEquals(false,js("document.querySelector('#vless-detail').textContent.includes('провер')"))
            assertEquals(true,js("state.vpnCheck.verified===null"))
            js("state={...state,networkAvailable:false};renderState()")
            assertEquals("Ожидание сети",js("document.querySelector('#vless-state').textContent"))
            js("state={...state,networkAvailable:true,vpnCheck:{verified:true}};renderState()")
            assertEquals(false,js("document.querySelector('#vless-detail').textContent.includes('все приложения работают')"))
        } finally { js("state=savedAuditState;renderState()") }
    }
    @Test fun exceptionsHaveSearchIconsAndOneConnectionEditor() {
        attach()
        js("navigate('routes');document.querySelector('.vpn-exceptions').open=true")
        assertEquals(true,js("Boolean(document.querySelector('#bypass-search'))"))
        assertEquals(true,js("state.bypassApps.some(app=>app.installed && app.icon.startsWith('data:image/png;base64,'))"))
        js("document.querySelector('#bypass-search').value='no-such-installed-app-123';document.querySelector('#bypass-search').dispatchEvent(new Event('input'))")
        assertEquals(true,js("!document.querySelector('#bypass-empty').classList.contains('hidden')"))
        assertEquals(0,js("document.querySelectorAll('.bypass-row:not(.hidden)').length"))
        js("document.querySelector('#bypass-search').value='';document.querySelector('#bypass-search').dispatchEvent(new Event('input'));document.querySelector('#open-subscription').click()")
        assertEquals(true,js("document.querySelector('#subscription-dialog').open"))
        assertEquals(true,js("document.querySelector('#subscription-input').placeholder.includes('https://')"))
        assertEquals(true,js("document.querySelector('#single-server-editor').classList.contains('hidden')"))
        js("document.querySelector('#subscription-dialog').close();navigate('control')")
    }
    @Test fun localRouteNameAndDistinctNavigationSurface() {
        attach()
        assertEquals("Local Route",instrumentation.targetContext.applicationInfo.loadLabel(instrumentation.targetContext.packageManager).toString())
        assertEquals("Local Route",js("document.title"))
        assertEquals(false,js("document.querySelector('#settings-version').parentElement.textContent.includes('Community')"))
        assertEquals(true,js("getComputedStyle(document.querySelector('.sidebar')).backgroundColor!==getComputedStyle(document.querySelector('.panel')).backgroundColor"))
        assertEquals(true,js("parseFloat(getComputedStyle(document.querySelector('.sidebar')).borderTopWidth)>0"))
    }
    @Test fun invalidConnectionShowsSafeErrorWithoutChangingLibrary() {
        attach()
        js("navigate('routes');window.serversBefore=JSON.stringify(state.vlessServers);document.querySelector('#open-subscription').click();document.querySelector('#subscription-input').value='vless://private-key@invalid';document.querySelector('#import-subscription').click()")
        try {
            await("!pending && document.querySelector('#app-error').textContent.length>0")
            assertEquals(true, js("document.querySelector('#subscription-dialog').open"))
            assertEquals(false, js("document.querySelector('#import-subscription').disabled"))
            assertEquals(true, js("JSON.stringify(state.vlessServers)===serversBefore"))
            assertEquals(false, js("document.querySelector('#app-error').textContent.includes('private-key')"))
            assertEquals(true, js("document.querySelector('#app-error').textContent.includes('VLESS')"))
            assertEquals(true,js("document.querySelector('#subscription-dialog [data-inline-error]').textContent.includes('VLESS')"))
        } finally { js("document.querySelector('#subscription-dialog').close();showError('');navigate('control')") }
    }
    @Test fun guideIsManualAndFailedExclusionsRollBack() {
        attach()
        js("showGuide()")
        await("Boolean(document.querySelector('#guide-dialog')?.open)")
        assertEquals(true, js("document.querySelector('#guide-title').textContent.startsWith('VPN')"))
        js("document.querySelector('#guide-next').click()")
        assertEquals(true, js("document.querySelector('#guide-title').textContent.startsWith('DPI')"))
        js("document.querySelector('#guide-next').click()")
        assertEquals(true, js("document.querySelector('#guide-title').textContent.startsWith('Telegram')"))
        js("document.querySelector('#guide-later').click()")
        await("!document.querySelector('#guide-dialog')")
        js("navigate('routes');document.querySelector('.vpn-exceptions').open=true;window.realBridge=window.localRoute;window.localRoute=new Proxy(realBridge,{get:(target,key)=>key==='saveBypassApps'?()=>Promise.resolve({ok:false,message:'Не удалось сохранить исключения.'}):target[key]});window.exclusionBefore=document.querySelector('.bypass-app').checked;document.querySelector('.bypass-app').click()")
        try {
            await("!pending && document.querySelector('.bypass-app').checked===exclusionBefore")
            assertEquals(true, js("document.querySelector('#app-error').textContent.includes('исключения')"))
            assertEquals("static", js("getComputedStyle(document.querySelector('#toast')).position"))
        } finally { js("window.localRoute=realBridge;showError('');navigate('control')") }
    }
    @Test fun largeTextLongNamesAndKeyboardFormRemainUsable() {
        attach()
        instrumentation.runOnMainSync { web.settings.textZoom=150 }
        try {
            js("navigate('routes');state.vlessServers=[{id:'layout-test',name:'Очень длинное название сервера для проверки переноса текста и доступности кнопки выбора',server:'long-server.example.org',port:443,selected:false}];state.vlessSubscriptions=[{id:'layout-group',name:'Длинное название подписки для проверки',serverIds:['layout-test'],canRefresh:false}];renderState()")
            assertEquals(true, js("document.documentElement.scrollWidth<=innerWidth && document.querySelector('#page-content').scrollWidth<=document.querySelector('#page-content').clientWidth"))
            js("document.querySelector('#open-subscription').click()")
            assertEquals(true, js("document.querySelector('#subscription-dialog').scrollWidth<=document.querySelector('#subscription-dialog').clientWidth"))
            assertEquals(false, js("document.querySelector('#subscription-input').disabled"))
            instrumentation.runOnMainSync { instrumentation.targetContext.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(web,0) }
            js("document.querySelector('#subscription-input').value='vless://test';document.querySelector('#subscription-input').dispatchEvent(new Event('input',{bubbles:true}))")
            assertEquals("vless://test", js("document.querySelector('#subscription-input').value"))
            js("document.querySelector('#subscription-dialog').close();refreshState();navigate('control')")
        } finally { instrumentation.runOnMainSync { web.settings.textZoom=100 } }
    }
    @Test fun noFalseDpiSuccessAndUnsavedSettingsAskBeforeLeaving() {
        attach()
        js("navigate('lab')")
        assertEquals(false, js("Boolean(document.querySelector('#android-dpi-feedback').offsetParent)"))
        assertEquals(false, js("Boolean(document.querySelector('#test-results .empty-state').offsetParent)"))
        js("navigate('telegram');navigate('settings');document.querySelector('#telegram-port').value='3443';document.querySelector('#telegram-port').dispatchEvent(new Event('input',{bubbles:true}));document.querySelector('#back-settings').click()")
        await("Boolean(document.querySelector('#confirmation-dialog')?.open)")
        assertEquals("settings", js("currentPage"))
        instrumentation.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }
        await("!document.querySelector('#confirmation-dialog')")
        assertEquals(true, js("dirty('telegram')"))
        js("document.querySelector('#back-settings').click()")
        await("Boolean(document.querySelector('#confirmation-dialog')?.open)")
        js("document.querySelector('#confirmation-dialog .primary').click()")
        await("currentPage==='telegram' && !dirty('telegram')")
        js("navigate('control')")
    }
    @Test fun oneConnectionFormImportsAndSelectsWithoutHiddenSave() {
        attach()
        val store = org.localroute.android.tunnel.VlessStore(instrumentation.targetContext)
        val routes = store.routes()
        val groups = store.connectionGroups()
        val selected = store.uri()
        try {
            js("navigate('routes')")
            assertEquals(false, js("Boolean(document.querySelector('#single-server-editor').offsetParent)"))
            assertEquals(false, js("Boolean(document.querySelector('[data-mode-settings=routes]').offsetParent)"))
            assertEquals(true, js("Boolean(document.querySelector('.vpn-exceptions').offsetParent)"))
            js("navigate('routes');document.querySelector('#open-subscription').click()")
            assertEquals(true, js("document.querySelector('#subscription-dialog').open"))
            assertEquals(false, js("document.querySelector('#subscription-input').disabled"))
            assertEquals(false, js("document.querySelector('#import-subscription').disabled"))
            js("document.querySelector('#subscription-input').value='https://example.org/subscription';document.querySelector('#subscription-input').dispatchEvent(new Event('input',{bubbles:true}))")
            assertEquals("https://example.org/subscription", js("document.querySelector('#subscription-input').value"))
            js("document.querySelector('#subscription-input').value='vless://00000000-0000-4000-8000-000000000000@example.org:443?security=tls&type=ws#InterfaceTest';document.querySelector('#import-subscription').click()")
            await("!pending && !document.querySelector('#subscription-dialog').open && state.vlessServers.length>0")
            js("document.querySelector('.select-server:not(:disabled)')?.click()")
            await("!pending && state.vlessConfigured")
            assertEquals(false, js("dirty('vless')"))
            assertEquals(false, js("document.querySelector('#toggle-vless').disabled"))
            assertEquals(true, store.routes().allTraffic)
            assertEquals(true, store.routes().packages.isEmpty())
            js("document.querySelector('.remove-subscription').click()")
            await("Boolean(document.querySelector('#confirmation-dialog')?.open)")
            js("document.querySelector('#confirmation-dialog .outlined').click()")
            await("!document.querySelector('#confirmation-dialog')")
            assertNotNull(store.uri())
            store.saveRoutes(routes.copy(allTraffic=false, packages=setOf("com.example.old")))
            assertEquals(true, store.routes().allTraffic)
            assertEquals(true, store.routes().packages.isEmpty())
            js("document.querySelector('#delete-vless').click()")
            await("Boolean(document.querySelector('#confirmation-dialog')?.open)")
            js("document.querySelector('#confirmation-dialog .outlined').click()")
            await("!document.querySelector('#confirmation-dialog')")
            assertNotNull(store.uri())
            assertEquals(true, js("document.documentElement.scrollWidth <= window.innerWidth"))
        } finally {
            store.saveRoutes(routes)
            store.saveConnectionGroups(groups)
            if(selected!=null) store.save(selected) else store.clearSelection()
            js("navigate('control')")
        }
    }
    @Test fun compactAndroidSettingsAndEditablePortPersist() {
        attach()
        assertEquals(true, js("document.querySelector('#diagnostics').closest('[data-page-panel]').dataset.pagePanel==='settings'"))
        assertEquals(false, js("Boolean(document.querySelector('[data-page-panel=control] #technical-log'))"))
        js("navigate('lab')")
        assertEquals(false, js("Boolean(document.querySelector('[data-page-panel=lab] #service-list'))"))
        js("navigate('settings')")
        assertEquals(true, js("document.querySelector('[data-mode-settings=lab]').open"))
        assertEquals(false, js("document.querySelector('[data-mode-settings=routes]').open"))
        js("navigate('telegram');navigate('settings')")
        assertEquals(false, js("document.querySelector('#telegram-port').disabled"))
        assertEquals(false, js("Boolean(document.querySelector('.telegram-autostart').offsetParent)"))
        val preferences = org.localroute.android.telegram.TelegramProxySettings(instrumentation.targetContext)
        val old = preferences.port()
        try {
            js("document.querySelector('#telegram-port').value='2443';document.querySelector('#telegram-port').dispatchEvent(new Event('input',{bubbles:true}));document.querySelector('#telegram-save').click()")
            await("!pending && state.telegram.port===2443")
            assertEquals(2443, org.localroute.android.telegram.TelegramProxySettings(instrumentation.targetContext).port())
            assertTrue(preferences.link().contains("port=2443&"))
            assertTrue(preferences.arguments().contains("--port 2443 "))
            assertTrue(runCatching { preferences.savePort(1080) }.isFailure)
            assertTrue(runCatching { preferences.savePort(65536) }.isFailure)
            assertEquals(true, js("document.documentElement.scrollWidth <= window.innerWidth"))
        } finally { preferences.savePort(old) }
    }
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var web: WebView
    internal fun attach() {
        val context=instrumentation.targetContext
        context.getSharedPreferences("local_route",android.content.Context.MODE_PRIVATE).edit().putBoolean("guide_completed_v3",true).commit()
        // singleTop delivers onNewIntent to the existing activity. startActivitySync
        // waits for a new onCreate in that case and falsely times out after 45s.
        context.startActivity(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val deadline=SystemClock.uptimeMillis()+15000
        var resumed: MainActivity? = null
        while(resumed==null && SystemClock.uptimeMillis()<deadline) {
            instrumentation.runOnMainSync {
                resumed=androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<MainActivity>().firstOrNull()
            }
            if(resumed==null) SystemClock.sleep(100)
        }
        activity=requireNotNull(resumed) { "Activity не перешла в RESUMED" }
        instrumentation.runOnMainSync { web=requireNotNull(findWeb(activity.window.decorView)) }
        await("Boolean(window.localRoute && document.querySelector('#engine-status') && document.querySelector('#engine-status').textContent!=='Загрузка состояния…')")
    }
    internal fun stopComponent(component: String) {
        require(component in listOf("dpi","vless"))
        js("navigate('control')")
        // Этот помощник вызывается сетевым тестом только после запуска компонента.
        await("!document.querySelector('#start-$component').disabled && state.${if(component=="dpi") "active" else "vlessActive"}")
        js("document.querySelector('#start-$component').click()")
    }
    private fun findWeb(view: View): WebView? {
        if(view is WebView)return view
        if(view is ViewGroup)for(index in 0 until view.childCount) findWeb(view.getChildAt(index))?.let { return it }
        return null
    }
    private fun js(script: String): Any? {
        val done=CountDownLatch(1);var result: String?=null
        instrumentation.runOnMainSync { web.evaluateJavascript(script) { result=it;done.countDown() } }
        check(done.await(10,TimeUnit.SECONDS)) { "WebView не ответил" }
        return result?.let { JSONTokener(it).nextValue() }
    }
    private fun await(script: String) {
        val deadline=SystemClock.uptimeMillis()+15000
        while(SystemClock.uptimeMillis()<deadline) { if(js(script)==true)return;SystemClock.sleep(100) }
        error("Условие интерфейса не выполнено: $script; UI: ${js("document.querySelector('#app-error')?.textContent")}")
    }
    @Test fun sharedPageFitsAndSettingsBackKeepsOriginWithoutTouchingConnections() {
        attach()
        assertEquals("Обзор",js("document.querySelector('#page-title').textContent"))
        assertEquals("https://localroute.invalid/index.html",js("location.href"))
        js("window.localRoute.readState().then(value=>window.nativeSnapshot=value)")
        await("Boolean(window.nativeSnapshot)")
        assertEquals("android",js("window.nativeSnapshot.platform"))
        assertEquals(BuildConfig.VERSION_NAME,js("window.nativeSnapshot.appVersion"))
        assertEquals(false,js("Boolean(window.nativeSnapshot.vlessSecret || window.nativeSnapshot.vlessLibrarySecret)"))
        assertEquals(true,js("(()=>{const nav=document.querySelector('.sidebar').getBoundingClientRect();return [...document.querySelectorAll('.component-card')].every(card=>card.getBoundingClientRect().bottom<nav.top)})()"))
        val before=js("JSON.stringify([nativeSnapshot.active,nativeSnapshot.vlessActive,nativeSnapshot.telegramActive,nativeSnapshot.profile,nativeSnapshot.vless,nativeSnapshot.vlessServers])")
        js("navigate('lab');document.querySelector('.topbar [data-page=\"settings\"]').click()")
        assertEquals("Настройки",js("document.querySelector('#page-title').textContent"))
        instrumentation.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }
        await("document.querySelector('#page-title').textContent==='DPI'")
        js("navigate('routes');document.querySelector('#open-subscription').click()")
        assertEquals(true,js("document.querySelector('#subscription-dialog').open"))
        instrumentation.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }
        await("!document.querySelector('#subscription-dialog').open")
        assertEquals("VPN",js("document.querySelector('#page-title').textContent"))
        js("window.localRoute.readState().then(value=>window.afterSnapshot=value)")
        await("Boolean(window.afterSnapshot)")
        assertEquals(before,js("JSON.stringify([afterSnapshot.active,afterSnapshot.vlessActive,afterSnapshot.telegramActive,afterSnapshot.profile,afterSnapshot.vless,afterSnapshot.vlessServers])"))
        js("navigate('control')")
    }
}
