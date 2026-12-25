package com.viperfinder.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : Activity() {
    /** Android 8 to 10 have no Wireless debugging, but don't need it either. */
    private val direct by lazy { if (Build.VERSION.SDK_INT < 30) DirectFinder(this) else null }
    private var uninstalling: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var page: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(40))
        }
        setContentView(ScrollView(this).apply { isFillViewport = true; fitsSystemWindows = true; addView(page) })
        if (direct != null) return if (hasStorage()) scan() else showSetup()
        Link.start(this)
        scope.launch { Link.connected.collect { if (it) scan() else showSetup() } }
    }

    override fun onResume() {
        super.onResume()
        if (direct != null || Link.connected.value) return
        showSetup()
        scope.launch { Link.connect() }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // Before connecting

    private fun showSetup() {
        page.removeAllViews()
        heading("Viper Finder")
        if (direct != null) {
            text("Finds everything Viper Vision left on this phone and lets you delete it, one item at a time.")
            text("It needs the storage permission to look through folders.")
            button("Look for leftovers") { requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE), 2) }
            return
        }
        text("Finds everything Viper Vision left on this phone and lets you delete it, one item at a time. Android only allows this through Wireless debugging, so there's a one-time setup. Stay on Wi-Fi.")
        if (Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 0) {
            heading("Step 1: unlock Developer options", 18f)
            text("Tap the button, open Software information, and tap Build number 7 times. Then come back here.")
            button("Open About phone") { open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) }
            return
        }
        heading("Connect", 18f)
        text(
            "1. Tap the button below.\n" +
                "2. Turn on Wireless debugging and tap Allow.\n" +
                "3. Tap the words \"Wireless debugging\" to open it, then \"Pair device with pairing code\".\n" +
                "4. Leave that code showing. Swipe down from the top, tap Enter code on Viper Finder's notification, and type the 6 digits."
        )
        button("Start") {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            } else beginPairing()
        }
        text("No notification? Put Settings and Viper Finder side by side in split screen, and use this instead:")
        button("Type the code here") { askCode() }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2) {
            if (hasStorage()) scan() else message("Storage permission needed", "If Android no longer asks, allow Storage for Viper Finder in Settings > Apps.")
            return
        }
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) beginPairing()
        else toast("The code is typed into a notification, so allow notifications, or use split screen.")
    }

    private fun hasStorage() = checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun beginPairing() {
        PairService.start(this)
        // The extra scrolls Settings to the Wireless debugging row, where the phone supports it.
        val key = ":settings:fragment_args_key"
        open(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(key, "toggle_adb_wireless")
            .putExtra(":settings:show_fragment_args", Bundle().apply { putString(key, "toggle_adb_wireless") }))
    }

    private fun askCode() {
        val port = field("Port (the number after the : in the code box)").apply { Link.pairingPort.value?.let { setText("$it") } }
        val code = field("6-digit pairing code")
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0); addView(code); addView(port) }
        AlertDialog.Builder(this).setTitle("Pairing code").setView(box).setNegativeButton("Cancel", null)
            .setPositiveButton("Connect") { _, _ ->
                val number = port.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: return@setPositiveButton toast("Type the port too.")
                toast("Pairing…")
                scope.launch { Link.pair(number, code.text.toString())?.let { message("Not connected", it) } }
            }.show()
    }

    // Once connected

    private fun scan() {
        page.removeAllViews()
        heading("Looking for Viper Vision…")
        text("This can take a minute.")
        scope.launch {
            find()
                .onSuccess(::showResults)
                .onFailure { message("Scan stopped", it.message ?: "$it"); if (direct != null || Link.connected.value) showResults(null) }
        }
    }

    private suspend fun find(): Result<List<Leftover>> {
        val direct = direct ?: return Link.withFinder { it.find() }
        return withContext(Dispatchers.IO) { runCatching { direct.find() } }
    }

    private fun showResults(items: List<Leftover>?) {
        page.removeAllViews()
        heading(
            when (items?.size) {
                null -> "Scan didn't finish"
                0 -> "Nothing left"
                1 -> "1 leftover found"
                else -> "${items.size} leftovers found"
            }
        )
        if (items != null) text(
            if (items.isEmpty()) "No Viper Vision app, data or downloads found on this phone. ${if (direct == null) "You can turn Wireless debugging off, and uninstall Viper Finder." else "You can uninstall Viper Finder."}"
            else "Nothing is deleted until you choose it."
        )
        items?.forEach(::card)
        button("Scan again") { scan() }
        text("Photos and videos are never listed. Any you saved from Viper Vision are still in the gallery, in the \"Viper Vision\" albums.")
        text("Can't see: files stored inside Secure Folder, or a Viper Vision download that was renamed.")
    }

    private fun card(item: Leftover) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Color.rgb(24, 30, 36)) }
        }
        page.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        heading(item.title, 17f, card)
        text(item.detail, card)
        item.warning?.let { text(it, card).setTextColor(Color.rgb(255, 183, 77)) }
        if (item is Leftover.Path && !item.deletable) button("Move them to Pictures", card) { rescue(item) }
        if (!item.deletable) return
        button("Delete", card) {
            AlertDialog.Builder(this).setTitle("Delete this for good?")
                .setMessage(listOfNotNull(item.detail, item.warning).joinToString("\n\n"))
                .setNegativeButton("Keep", null).setPositiveButton("Delete") { _, _ ->
                    if (direct != null && item is Leftover.App) scope.launch {
                        // Looked at again right before, in case a photo was put in the app's folder since the scan.
                        val now = find().getOrNull()?.firstOrNull { it is Leftover.App && it.packageName == item.packageName }
                        if (now?.deletable == true) uninstall(item) else scan()
                    } else delete(item)
                }.show()
        }
    }

    private fun delete(item: Leftover) {
        page.removeAllViews()
        heading("Deleting…")
        scope.launch {
            val direct = direct
            val result = if (direct != null && item is Leftover.Path) withContext(Dispatchers.IO) { runCatching { direct.delete(item) } }
            else Link.withFinder { it.delete(item) }
            result
                .onSuccess { problem -> if (problem == null) toast("Deleted") else message("The phone didn't delete it", "It said:\n$problem") }
                .onFailure { message("Couldn't delete it", it.message ?: "$it") }
            if (direct != null || Link.connected.value) scan()
        }
    }

    private fun rescue(item: Leftover.Path) {
        page.removeAllViews()
        heading("Moving…")
        scope.launch {
            val direct = direct
            val result = if (direct != null) withContext(Dispatchers.IO) { runCatching { direct.rescue(item) } } else Link.withFinder { it.rescue(item) }
            result
                .onSuccess { problem ->
                    message(if (problem == null) "Moved" else "Not all moved", problem ?: "They're in ${Rules.RESCUE}.")
                    val folder = File(Environment.getExternalStorageDirectory(), Rules.RESCUE)
                    MediaScannerConnection.scanFile(applicationContext, folder.listFiles().orEmpty().map { it.path }.toTypedArray(), null, null)
                }
                .onFailure { message("Couldn't move them", it.message ?: "$it") }
            if (direct != null || Link.connected.value) scan()
        }
    }

    private fun uninstall(item: Leftover.App) {
        uninstalling = item.packageName
        toast("If Android offers to keep app data, leave that unticked.")
        @Suppress("DEPRECATION") // Its replacement can't report back this simply.
        val intent = Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:${item.packageName}")).putExtra(Intent.EXTRA_RETURN_RESULT, true)
        runCatching { startActivityForResult(intent, 3) }.onFailure { message("Couldn't open Android's uninstaller", "$it") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 3) return
        val gone = uninstalling?.let { direct?.appRecord(it) } == null
        if (gone) toast("Deleted")
        else if (resultCode != RESULT_CANCELED) message("Android didn't delete it", "Uninstall screen result: $resultCode")
        scan()
    }

    // Small view helpers

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    private fun message(title: String, text: String) {
        if (!isFinishing) AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton("OK", null).show()
    }

    private fun open(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    private fun field(label: String) = EditText(this).apply { hint = label; inputType = InputType.TYPE_CLASS_NUMBER; textSize = 16f }

    private fun heading(text: String, size: Float = 26f, into: LinearLayout = page) = into.addView(
        TextView(this).apply { this.text = text; textSize = size; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); setPadding(0, dp(8), 0, dp(4)) }
    )

    private fun text(text: String, into: LinearLayout = page) = TextView(this).apply {
        this.text = text; textSize = 15f; setTextColor(Color.rgb(200, 206, 212)); setLineSpacing(0f, 1.15f); setPadding(0, dp(4), 0, dp(8)); setTextIsSelectable(true)
    }.also(into::addView)

    private fun button(label: String, into: LinearLayout = page, action: () -> Unit) = into.addView(
        Button(this).apply { text = label; isAllCaps = false; textSize = 16f; setOnClickListener { action() } }
    )
}
