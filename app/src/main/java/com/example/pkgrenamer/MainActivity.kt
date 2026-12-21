package com.example.pkgrenamer

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.provider.DocumentsContract
import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import android.view.Gravity
import android.widget.*
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject
import org.json.JSONArray
import java.io.RandomAccessFile
import java.io.FileInputStream
import java.nio.channels.SeekableByteChannel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import android.os.ParcelFileDescriptor

data class Meta(val platform:String="PS4", val title:String="", val titleId:String="", val contentId:String="", val region:String="Unknown", val version:String="", val kind:String="")
data class Item(val file: DocumentFile, val old: String, val meta: Meta, var proposed: String="", var folder: String="", var number: Int=0)

// One file sent into a game folder: where it is now (fileUri, inside toUri) and where it came from (fromUri).
data class MoveRecord(val fileUri:String, val name:String, val fromUri:String, val toUri:String, val folderCreated:Boolean)

class MainActivity : Activity() {
    private val pickFolder = 41
    private val pickFiles = 42
    private val exportCsv = 43
    private val exportJson = 44
    private val exportTxt = 47
    private val exportDebugLog = 45
    private val pickDummyRenameFolder = 46
    private var root: DocumentFile? = null
    private lateinit var renameActionButton: Button
    private var openFolderUri: Uri? = null
    private val items = mutableListOf<Item>()
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var scanInProgress = false
    private val debugLines = CopyOnWriteArrayList<String>()
    private var debugPreview: TextView? = null
    @Volatile private var currentScanStartedAt = 0L
    private val tags = mutableListOf("Title", "Title ID", "Region", "Version", "Platform", "Content ID", "Package type")
    private val tagChecks = linkedMapOf<String, CheckBox>()
    private lateinit var status: TextView
    private lateinit var preview: TextView
    private lateinit var pageRoot: LinearLayout
    private var keyboardWasVisible = false
    // Live preview bar (pinned under the scroll area while "2. Filename format" is open).
    private lateinit var liveBar: LinearLayout
    private lateinit var liveName: TextView
    private lateinit var liveOld: TextView
    private lateinit var liveFolder: TextView
    private lateinit var liveNote: TextView
    private lateinit var liveCounter: TextView
    private lateinit var liveNav: LinearLayout
    private var previewIndex = 0
    // Placeholder preview at the top of "2. Filename format" (generic values, follows every setting).
    private lateinit var placeholderPreview: TextView
    private lateinit var floatingPreview: CheckBox
    private var formatSectionOpen = false
    private val placeholderMeta = Meta("PS5","Game Title","PPSA00000","XX0000-PPSA00000_00-XXXXXXXXXXXXXXXX","Region","00.000.000","Game")
    private val sampleMeta = Meta("PS5","Example Game","PPSA01234","EP0000-PPSA01234_00-EXAMPLEGAME00000","EU","01.002.000","Game")
    private val sampleOldName = "EP0000-PPSA01234_00-EXAMPLEGAME00000.pkg"
    private lateinit var tagBox: LinearLayout
    private lateinit var separator: EditText
    private lateinit var customText: EditText
    private lateinit var separatorOn: CheckBox
    private lateinit var customOn: CheckBox
    private lateinit var versionPrefix: CheckBox
    // Bracket style per tag: "[]", "()", "{}" or "" (none). Tags without an entry use the default:
    // none for Title, square brackets for everything else.
    private val tagBrackets = HashMap<String,String>()
    private fun bracketOf(tag:String):String = tagBrackets[tag] ?: if(tag=="Title") "" else "[]"
    private lateinit var sequentialPrefix: CheckBox
    private lateinit var moveToFolders: CheckBox
    private lateinit var folderTagBox: LinearLayout
    private lateinit var folderSeparator: EditText
    private lateinit var folderBracket: CheckBox
    private val folderTags = mutableListOf("Game name", "Game ID", "Console")
    private val folderTagChecks = linkedMapOf<String, CheckBox>()

    // Visual theme: layered navy surfaces, subtle outlines, rounded controls and a restrained
    // blue accent. These live at class level so onCreate() and rebuildTagRows() share them,
    // and the colours exist before any view is created.
    private val pageBg = Color.rgb(15,19,29)
    private val cardBg = Color.rgb(27,35,49)
    private val fieldBg = Color.rgb(35,47,65)
    private val outline = Color.rgb(57,70,91)
    private val accent = Color.rgb(83,125,218)
    private val muted = Color.rgb(166,177,194)

    private fun surface(fill:Int, stroke:Int=outline, radius:Float=16f, strokeWidth:Int=1): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(fill)
            cornerRadius=radius * resources.displayMetrics.density
            setStroke((strokeWidth * resources.displayMetrics.density).toInt().coerceAtLeast(1),stroke)
        }

    // Wraps a background in a ripple so tapped buttons visibly react (a plain custom background
    // replaces the system button style, which is what removes the default pressed state).
    private fun pressable(base:android.graphics.drawable.Drawable, radius:Float): android.graphics.drawable.Drawable {
        val mask=android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius=radius * resources.displayMetrics.density
        }
        return android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Color.argb(90,255,255,255)),base,mask)
    }

    // Stops typing in the focused text box: hides the keyboard, removes the blinking cursor and moves focus
    // to the page itself (otherwise Android hands focus straight to the first text box).
    // Separator boxes: a plain-words line such as "Separator: space, dash, space" is kept up to date underneath.
    private fun describeSeparator(t:String):String {
        if(t.isEmpty()) return "none"
        val names=t.take(8).map { c -> when(c) {
            ' '->"space"; '-'->"dash"; '_'->"underscore"; '.'->"dot"; ','->"comma"; '+'->"plus"; '&'->"ampersand"
            '['->"open bracket"; ']'->"close bracket"; '('->"open parenthesis"; ')'->"close parenthesis"; else->"\"$c\""
        } }
        return names.joinToString(", ")+(if(t.length>8) "…" else "")
    }

    private fun newSeparatorLabel():TextView = TextView(this).apply { textSize=12f; setTextColor(muted); setPadding(dp(4),dp(2),0,dp(8)) }

    private fun setupSeparatorField(field:EditText, label:TextView) {
        fun update(e:android.text.Editable) {
            label.text="Separator: "+describeSeparator(e.toString())
        }
        field.addTextChangedListener(object: android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
            override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
            override fun afterTextChanged(e:android.text.Editable?) { if(e!=null) update(e) }
        })
        update(field.text)
    }

    private fun dropTextFocus() {
        val f=currentFocus
        if(f is EditText) {
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(f.windowToken,0)
            f.clearFocus()
            pageRoot.requestFocus()
        }
    }

    private fun styleField(field:EditText) {
        field.imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        field.setOnEditorActionListener { _, action, _ ->
            if(action==android.view.inputmethod.EditorInfo.IME_ACTION_DONE) { dropTextFocus(); true } else false
        }
        field.setTextColor(Color.WHITE)
        field.setHintTextColor(Color.rgb(137,150,170))
        field.setPadding(14,12,14,12)
        field.background=surface(fieldBg)
        field.minHeight=(48*resources.displayMetrics.density).toInt()
    }

    private fun styleCheck(check:CheckBox) {
        check.setTextColor(Color.WHITE)
        check.buttonTintList=android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(accent,muted)
        )
        check.setPadding(2,5,4,5)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                getSharedPreferences("crash_log", MODE_PRIVATE).edit()
                    .putString("last", "thread=${t.name}\n" + Log.getStackTraceString(e).take(6000)).commit()
            } catch (_: Throwable) {}
            previousHandler?.uncaughtException(t, e)
        }
        try {
            val crashPrefs = getSharedPreferences("crash_log", MODE_PRIVATE)
            crashPrefs.getString("last", null)?.let { trace ->
                recordDebug("PREVIOUS_CRASH_REPORT")
                trace.lines().filter { it.isNotBlank() }.take(40).forEach { recordDebug("  $it") }
                crashPrefs.edit().remove("last").apply()
            }
        } catch (_: Throwable) {}
        window.statusBarColor = pageBg
        window.navigationBarColor = pageBg
        val page = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(16,16,16,24); setBackgroundColor(pageBg) }
        // Android 15+ draws apps edge to edge (under the status bar and navigation bar). Pad the page by the
        // size of those system bars so the title and the last buttons are never hidden behind them.
        val basePad=intArrayOf(16,16,16,24)
        page.setOnApplyWindowInsetsListener { v, insets ->
            var top=0; var bottom=0; var left=0; var right=0
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val b=insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout() or android.view.WindowInsets.Type.ime())
                top=b.top; bottom=b.bottom; left=b.left; right=b.right
            } else {
                @Suppress("DEPRECATION") run {
                    top=insets.systemWindowInsetTop; bottom=insets.systemWindowInsetBottom
                    left=insets.systemWindowInsetLeft; right=insets.systemWindowInsetRight
                }
            }
            v.setPadding(basePad[0]+left, basePad[1]+top, basePad[2]+right, basePad[3]+bottom)
            insets
        }
        pageRoot=page
        page.isFocusable=true; page.isFocusableInTouchMode=true
        // When the keyboard closes (back button, swipe down, Done) the text box must stop being active.
        page.viewTreeObserver.addOnGlobalLayoutListener {
            val r=android.graphics.Rect(); page.getWindowVisibleDisplayFrame(r)
            val screenH=page.rootView.height
            val visible=screenH>0 && (screenH-r.bottom) > screenH*0.15
            if(keyboardWasVisible && !visible) dropTextFocus()
            keyboardWasVisible=visible
        }
        val scroll = ScrollView(this).apply { clipToPadding=false }
        val body = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        scroll.addView(body)
        page.addView(scroll, LinearLayout.LayoutParams(-1,0,1f))
        buildLiveBar(page)

        fun section(title:String, subtitle:String="", initiallyExpanded:Boolean=false, onToggle:((Boolean)->Unit)?=null): LinearLayout {
            // The card header stays visible while its complete contents can be expanded/collapsed.
            val card=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                background=surface(cardBg)
                clipToOutline=true
                setPadding(0,0,0,0)
            }
            val lp=LinearLayout.LayoutParams(-1,-2); lp.bottomMargin=16; body.addView(card,lp)
            val header=TextView(this).apply {
                textSize=18f
                setTextColor(Color.WHITE)
                setTypeface(null,Typeface.BOLD)
                setPadding(18,18,18,18)
                background=pressable(android.graphics.drawable.GradientDrawable().apply {
                    setColor(cardBg); cornerRadius=16f*resources.displayMetrics.density
                },16f)
                isClickable=true
                isFocusable=true
            }
            val content=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                setPadding(18,0,18,18)
                visibility=if(initiallyExpanded) View.VISIBLE else View.GONE
            }
            fun updateHeader(expanded:Boolean) {
                header.text=(if(expanded) "⌄  " else "›  ")+title
                header.contentDescription=title+(if(expanded) ", expanded. Tap to collapse" else ", collapsed. Tap to expand")
            }
            updateHeader(initiallyExpanded)
            if(subtitle.isNotBlank()) content.addView(TextView(this).apply {
                text=subtitle; textSize=14f; setTextColor(muted); setPadding(0,0,0,12)
            })
            header.setOnClickListener {
                val expand=content.visibility!=View.VISIBLE
                content.visibility=if(expand) View.VISIBLE else View.GONE
                updateHeader(expand)
                onToggle?.invoke(expand)
            }
            card.addView(header)
            card.addView(content)
            return content
        }
        fun button(parent:LinearLayout,label:String,action:()->Unit): Button {
            val primary=label.equals("Rename files",ignoreCase=true)
            val control=Button(this).apply {
                text=label
                setAllCaps(false)
                textSize=14f
                setTextColor(Color.WHITE)
                minHeight=(46*resources.displayMetrics.density).toInt()
                background=pressable(surface(if(primary) accent else fieldBg,if(primary) accent else outline,13f),13f)
                setPadding(16,8,16,8)
                setOnClickListener{action()}
            }
            val horizontal=parent.orientation==LinearLayout.HORIZONTAL
            val lp=LinearLayout.LayoutParams(if(horizontal) 0 else -1,-2,if(horizontal) 1f else 0f)
            lp.bottomMargin=(8*resources.displayMetrics.density).toInt()
            if(horizontal) lp.marginEnd=(6*resources.displayMetrics.density).toInt()
            parent.addView(control,lp)
            return control
        }
        body.addView(TextView(this).apply { text="PS5 / PS4 PKG Renamer"; textSize=25f; setTextColor(Color.WHITE); setTypeface(null,Typeface.BOLD); setPadding(0,0,0,4) })
        body.addView(TextView(this).apply { text="Version 2.3.0 • Game folders • Live preview • Saved format settings"; textSize=14f; setTextColor(muted); setPadding(0,0,0,18) })
        val files=section("1. Select PKG files", "Choose multiple .pkg files, or select a folder to scan it and its subfolders automatically. Files stay on your device.", true)
        button(files,"Choose PKG files") { resetRenameAction(); val i=Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type="*/*"; putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) }; startActivityForResult(i,pickFiles) }
        button(files,"Select folder") { resetRenameAction(); startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),pickFolder) }
        renameActionButton=button(files,"Rename Files") { renameAll() }
        status=TextView(this).apply { text="No files selected."; textSize=14f; setTextColor(muted); setPadding(4,10,0,0) }; files.addView(status)

        loadSavedFormat()
        val format=section("2. Filename format", "Enable tags and change their order. The preview below updates automatically.") { expanded -> formatSectionOpen=expanded; updateLiveBarVisibility() }
        placeholderPreview=TextView(this).apply {
            textSize=10.5f; setTextColor(muted); setPadding(dp(14),dp(14),dp(14),dp(14))
            background=surface(fieldBg,outline,16f); setTextIsSelectable(true)
        }
        format.addView(placeholderPreview, 0, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(10) })   // index 0: directly under the section title, above the subtitle
        val presets=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        button(presets,"Default preset") { applyPreset(false) }; button(presets,"Compact preset") { applyPreset(true) }; format.addView(presets)
        tagBox=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }; format.addView(tagBox); rebuildTagRows()
        format.addView(infoText("Tick the tags to include in the filename. Use ↑ and ↓ to change their order, × to remove a tag and Add tag to bring it back. Tap the bracket button on a row to choose [ ], ( ), { } or no brackets for that tag. Title is the game name. Package type is Game, Update or DLC."))
        floatingPreview=CheckBox(this).apply {
            text="Show floating live preview"; isChecked=savedBool("floatingPreview",false); styleCheck(this)
            setOnCheckedChangeListener { _, _ -> updateLiveBarVisibility() }
        }
        format.addView(floatingPreview)
        format.addView(infoText("Pins a bar at the bottom of the screen showing the final name of one of your selected files (or a sample)."))
        versionPrefix=CheckBox(this).apply { text="Add \"v\" before version"; isChecked=savedBool("versionPrefix",true); styleCheck(this) }; format.addView(versionPrefix)
        format.addView(infoText("Writes the version as v1.0.0 instead of 1.0.0."))
        moveToFolders=CheckBox(this).apply { text="Make game folder"; isChecked=false; styleCheck(this) }
        format.addView(moveToFolders)
        format.addView(TextView(this).apply {
            text="Moves each game's files (base game, updates and DLC with the same Game ID) into one folder when you tap Rename files. Folders are created inside the folder you scanned with \"Select folder\". Files without a Game ID stay where they are."
            textSize=12f; setTextColor(muted); setPadding(4,0,0,8)
        })
        val folderOptions=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            visibility=if(moveToFolders.isChecked) View.VISIBLE else View.GONE
            setPadding(12,0,0,4)
        }
        folderOptions.addView(TextView(this).apply { text="Folder name tags"; setTextColor(Color.WHITE); setPadding(0,4,0,6) })
        folderTagBox=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }; folderOptions.addView(folderTagBox); rebuildFolderTagRows()
        folderOptions.addView(infoText("Tick the parts to use in the folder name and use ↑ and ↓ to change their order."))
        folderOptions.addView(TextView(this).apply { text="Folder separator"; setTextColor(Color.WHITE); setPadding(0,10,0,2) })
        folderSeparator=EditText(this).apply { setSingleLine(); setText(savedStr("folderSeparator"," ")); setHint("e.g. space, dash or underscore"); styleField(this) }; folderOptions.addView(folderSeparator)
        newSeparatorLabel().also { folderOptions.addView(it); setupSeparatorField(folderSeparator,it) }
        folderOptions.addView(infoText("Text placed between the parts of the folder name, for example a space or \" - \"."))
        folderBracket=CheckBox(this).apply { text="Bracket Game ID / Console in folder name"; isChecked=savedBool("folderBracket",true); styleCheck(this) }; folderOptions.addView(folderBracket)
        folderOptions.addView(infoText("Puts the Game ID and Console in square brackets in the folder name. The game name is never bracketed."))
        sequentialPrefix=CheckBox(this).apply {
            text="Add sequential order prefix (1. ...)"
            isChecked=savedBool("sequential",false)   // only offered once "Make game folder" is ticked
            styleCheck(this)
            setOnCheckedChangeListener { _, _ -> refreshAll() }
        }
        folderOptions.addView(sequentialPrefix)
        folderOptions.addView(TextView(this).apply {
            text="When enabled, files in each game folder are numbered Game → Update → DLC (for example: 1. Game.pkg, 2. Update.pkg, 3. DLC Name.pkg)."
            textSize=12f; setTextColor(Color.LTGRAY); setPadding(0,0,0,8)
        })
        format.addView(folderOptions)
        moveToFolders.setOnCheckedChangeListener { _, checked ->
            folderOptions.visibility=if(checked) View.VISIBLE else View.GONE
            refreshAll()
        }
        // Separator and custom text each have a checkbox; the text field is shown (and used) only while it is ticked.
        fun optionalField(box:CheckBox, field:EditText, info:String, below:View?=null) {
            format.addView(box)
            format.addView(infoText(info))   // always visible, even while the box is unticked
            val holder=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                visibility=if(box.isChecked) View.VISIBLE else View.GONE
            }
            holder.addView(field); below?.let { holder.addView(it) }; format.addView(holder)
            box.setOnCheckedChangeListener { _, on -> holder.visibility=if(on) View.VISIBLE else View.GONE; onFormatChanged() }
        }
        separatorOn=CheckBox(this).apply { text="Separator"; isChecked=savedBool("separatorOn",true); styleCheck(this) }
        separator=EditText(this).apply { setSingleLine(); setText(savedStr("separator"," - ")); setHint("e.g. space, dash or underscore"); styleField(this) }
        val sepLabel=newSeparatorLabel(); setupSeparatorField(separator,sepLabel)
        optionalField(separatorOn,separator,"Text placed between the tags in the filename, for example \" - \" or \"_\". When unticked, tags are separated by a single space.", sepLabel)
        customOn=CheckBox(this).apply { text="Custom text"; isChecked=savedBool("customOn",savedStr("custom","").isNotBlank()); styleCheck(this) }
        customText=EditText(this).apply { setSingleLine(); hint="e.g. My Collection"; setText(savedStr("custom","")); styleField(this) }
        optionalField(customOn,customText,"Text added at the very start of every filename, for example a collection name.")
        // The preview follows every change automatically (text fields after a short pause while typing).
        listOf(separator,customText,folderSeparator).forEach { e ->
            e.addTextChangedListener(object: android.text.TextWatcher {
                override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
                override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) { updateLivePreview() }
                override fun afterTextChanged(s:android.text.Editable?) { e.removeCallbacks(delayedRefresh); e.postDelayed(delayedRefresh,300) }
            })
        }
        listOf(folderBracket,versionPrefix).forEach { it.setOnCheckedChangeListener { _, _ -> onFormatChanged() } }
        updateLivePreview()


        val output=section("3. Preview all files & export list", "Check every proposed name before making changes. You can also export the list of old and new names as CSV or JSON.")
        preview=TextView(this).apply { text="Select files to preview new names."; textSize=13f; setTextColor(muted); setPadding(14,14,14,14); background=surface(fieldBg); setTextIsSelectable(true) }; output.addView(preview)
        button(output,"Export rename list…") {
            android.app.AlertDialog.Builder(this).setTitle("Export format")
                .setItems(arrayOf("Text (.txt) – easy to read","CSV (.csv) – opens in Excel / Sheets","JSON (.json) – for scripts and programs")) { _, which ->
                    export(when(which) { 0->exportTxt; 1->exportCsv; else->exportJson })
                }.show()
        }
        output.addView(TextView(this).apply { text="Renaming changes the selected files. Export only creates a list. Region detection and some PS5 package layouts are not yet fully supported."; textSize=12f; setTextColor(Color.LTGRAY); setPadding(0,10,0,0) })
        val notes=section("4. Parser notes")
        notes.addView(TextView(this).apply { text="• PS4 PKG: reads param.sfo metadata.\n• PS5 PKG: reads supported param.json metadata.\n• Region database lookup and complete PS5 update/DLC classification are not implemented.\n• Game folders: files are grouped by Game ID; files without one stay in place.\n• Original package contents are not modified."; setTextColor(muted); textSize=13f; setPadding(4,4,4,4) })

        val debug=section("5. Debug", "Diagnostic information from the latest scans. Copy it or save it as a text file.")
        debugPreview=TextView(this).apply {
            text="No diagnostic events yet. Select a folder and run a scan."
            textSize=12f; setTextColor(Color.LTGRAY); setPadding(0,8,0,12); setTextIsSelectable(true)
        }
        button(debug,"Copy Debug Log") { copyDebugLog() }
        button(debug,"Save Debug Log (.txt)") { saveDebugLog() }
        button(debug,"Clear Debug Log") { clearDebugLog() }
        button(debug,"Select folder & Rename all files to dummy names") { selectFolderForDummyRename() }
        button(debug,"Undo send to folder (move files back)") { confirmUndoFolderMoves() }
        debug.addView(debugPreview)
        setContentView(page)
        page.requestApplyInsets()
    }

    private fun recordDebug(message:String) {
        val elapsed = SystemClock.elapsedRealtime()
        val line = String.format(Locale.ROOT, "+%dms  %s", elapsed, message)
        debugLines.add(line)
        // Bound memory use while retaining a useful recent diagnostic history.
        while (debugLines.size > 3000) debugLines.removeAt(0)
        Log.i("PS5SCAN", message)
        runOnUiThread {
            debugPreview?.text = if (debugLines.isEmpty()) "No diagnostic events yet." else debugLines.takeLast(100).joinToString("\n")
        }
    }

    private fun logDebug(message:String) = recordDebug(message)

    private fun installedAppVersion(): String {
        return try {
            val info = packageManager.getPackageInfo(packageName, 0)
            val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            "App version: ${info.versionName ?: "unknown"} (versionCode $code)"
        } catch (e: Exception) {
            "App version: unknown (version lookup failed: ${e.javaClass.simpleName})"
        }
    }

    private fun fullDebugLog():String {
        val header = "PS5 Renamer diagnostic log\n${installedAppVersion()}\nEvents: ${debugLines.size}"
        return if (debugLines.isEmpty()) "$header\nNo diagnostic events recorded yet."
        else header + "\n\n" + debugLines.joinToString("\n")
    }

    private fun copyDebugLog() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("PS5 Renamer Debug Log", fullDebugLog()))
        Toast.makeText(this, "Debug log copied to clipboard.", Toast.LENGTH_SHORT).show()
        recordDebug("DEBUG_LOG_COPIED")
    }

    private fun saveDebugLog() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "ps5-renamer-debug.txt")
        }
        startActivityForResult(intent, exportDebugLog)
    }

    private fun writeDebugLog(uri:Uri) {
        try {
            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(fullDebugLog()) }
                ?: throw IllegalStateException("Unable to open the selected destination")
            Toast.makeText(this, "Debug log saved.", Toast.LENGTH_SHORT).show()
        } catch (e:Exception) {
            Toast.makeText(this, "Could not save debug log: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun clearDebugLog() {
        debugLines.clear()
        debugPreview?.text = "Debug log cleared. The next scan will be recorded here."
        Toast.makeText(this, "Debug log cleared.", Toast.LENGTH_SHORT).show()
    }

    private val delayedRefresh = Runnable { onFormatChanged() }
    private var suppressRefresh=false
    private fun onFormatChanged() { if (!suppressRefresh) refreshAll() }
    // Full list refresh when files are loaded; otherwise only the live preview (sample file) needs updating.
    private fun refreshAll() { if (items.isNotEmpty()) refreshNames() else updateLivePreview() }

    private fun bracketLabel(style:String):String = if(style.length==2) "${style[0]} ${style[1]}" else "none"

    private fun chooseTagBracket(tag:String) {
        val styles=listOf("[]","()","{}","")
        android.app.AlertDialog.Builder(this).setTitle("Brackets for $tag")
            .setItems(arrayOf("[ ]  Square brackets","( )  Round brackets","{ }  Curly brackets","No brackets")) { _, which ->
                tagBrackets[tag]=styles[which]
                rebuildTagRows(); onFormatChanged()
            }.show()
    }

    private fun updateLiveBarVisibility() {
        if (!::liveBar.isInitialized || !::floatingPreview.isInitialized) return
        liveBar.visibility=if(formatSectionOpen && floatingPreview.isChecked) View.VISIBLE else View.GONE
    }

    private fun dp(n:Int):Int = (n*resources.displayMetrics.density).toInt()

    private fun buildLiveBar(page:LinearLayout) {
        liveBar=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            background=surface(cardBg,accent,14f,2)
            setPadding(dp(14),dp(10),dp(14),dp(10))
            visibility=View.GONE   // shown while "2. Filename format" is expanded
        }
        val top=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
        top.addView(TextView(this).apply { text="LIVE PREVIEW"; textSize=11f; setTextColor(accent); setTypeface(null,Typeface.BOLD); letterSpacing=0.08f },LinearLayout.LayoutParams(0,-2,1f))
        liveNav=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
        liveNav.addView(smallControl("◀",true) { previewIndex=if(items.isEmpty()) 0 else (previewIndex-1+items.size)%items.size; updateLivePreview() })
        liveCounter=TextView(this).apply { textSize=12f; setTextColor(muted); setPadding(dp(10),0,dp(10),0) }
        liveNav.addView(liveCounter)
        liveNav.addView(smallControl("▶",true) { previewIndex=if(items.isEmpty()) 0 else (previewIndex+1)%items.size; updateLivePreview() })
        top.addView(liveNav)
        liveBar.addView(top)
        liveOld=TextView(this).apply { textSize=12f; setTextColor(muted); maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.MIDDLE; setPadding(0,dp(6),0,dp(2)) }
        liveBar.addView(liveOld)
        liveName=TextView(this).apply { textSize=15f; setTextColor(Color.WHITE); setTypeface(null,Typeface.BOLD); maxLines=4; setTextIsSelectable(true) }
        liveBar.addView(liveName)
        liveFolder=TextView(this).apply { textSize=12f; setTextColor(muted); setPadding(0,dp(4),0,0) }
        liveBar.addView(liveFolder)
        liveNote=TextView(this).apply { textSize=11f; setTextColor(muted); setPadding(0,dp(4),0,0) }
        liveBar.addView(liveNote)
        val lp=LinearLayout.LayoutParams(-1,-2); lp.topMargin=dp(8)
        page.addView(liveBar,lp)
        updateLivePreview()
    }

    // Shows the final name (and game folder) for ONE file using the current settings. Cheap enough to run on
    // every keystroke. Uses the selected file when files are loaded, otherwise a built-in sample.
    private fun updateLivePreview() {
        if (!::liveBar.isInitialized || !::separator.isInitialized || !::customText.isInitialized || !::separatorOn.isInitialized || !::customOn.isInitialized ||
            !::moveToFolders.isInitialized || !::sequentialPrefix.isInitialized || !::folderSeparator.isInitialized || !::folderBracket.isInitialized ||
            !::placeholderPreview.isInitialized || !::versionPrefix.isInitialized) return
        // Placeholder preview: generic values, so it reflects only which tags/options are switched on.
        var ph=buildNameFor(placeholderMeta,"Original File.pkg")
        if(moveToFolders.isChecked && sequentialPrefix.isChecked) ph="1. $ph"
        placeholderPreview.text=if(moveToFolders.isChecked) ph+"\n\nFolder: "+buildFolderNameFromMetas(listOf(placeholderMeta)) else ph
        val item=if(items.isEmpty()) null else items[previewIndex.coerceIn(0,items.lastIndex)]
        val meta=item?.meta ?: sampleMeta
        val old=item?.old ?: sampleOldName
        var name=buildNameFor(meta,old)
        var folder=""
        if(item!=null) {
            if(item.number>0) name="${item.number}. $name"
            if(moveToFolders.isChecked) {
                folder=if(item.meta.titleId.isBlank()) "none (no Game ID, stays in place)"
                else buildFolderNameFromMetas(items.filter { it.meta.titleId.equals(item.meta.titleId,true) }.map { it.meta })
            }
        } else if(moveToFolders.isChecked) {
            if(sequentialPrefix.isChecked) name="1. $name"
            folder=buildFolderNameFromMetas(listOf(meta))
        }
        liveNav.visibility=if(items.size>1) View.VISIBLE else View.GONE
        liveCounter.text="${previewIndex.coerceIn(0,maxOf(items.lastIndex,0))+1} of ${items.size}"
        liveOld.text="Original: $old"
        liveName.text=name
        liveFolder.text=if(moveToFolders.isChecked) "Folder: $folder" else ""
        liveFolder.visibility=if(moveToFolders.isChecked) View.VISIBLE else View.GONE
        liveNote.text=if(item==null) "Sample file. Select PKG files to preview your own." else ""
        liveNote.visibility=if(item==null) View.VISIBLE else View.GONE
    }

    private fun rebuildTagRows() {
        val previousChecks = tagChecks.mapValues { it.value.isChecked }
        tagBox.removeAllViews(); tagChecks.clear()
        tags.forEachIndexed { index, tag ->
            val row=LinearLayout(this).apply {
                orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL
                setPadding(8,5,8,5); background=surface(fieldBg,outline,12f)
            }
            val rowLp=LinearLayout.LayoutParams(-1,-2); rowLp.bottomMargin=(7*resources.displayMetrics.density).toInt()
            val cb=CheckBox(this).apply { text=tag; isChecked=previousChecks[tag] ?: savedTagChecks[tag] ?: (tag!="Content ID"); styleCheck(this); setOnCheckedChangeListener { _, on -> row.alpha=if(on) 1f else 0.55f; onFormatChanged() } }; tagChecks[tag]=cb
            row.alpha=if(cb.isChecked) 1f else 0.55f   // unticked tags look dimmed
            row.addView(cb,LinearLayout.LayoutParams(0,-2,1f))
            fun small(label:String, enabled:Boolean, move:()->Unit) {
                row.addView(Button(this).apply {
                    text=label; isEnabled=enabled; setAllCaps(false); textSize=14f
                    minWidth=dp(32); minimumWidth=dp(32); minHeight=dp(32); minimumHeight=dp(32)
                    setTextColor(if(enabled) Color.WHITE else muted)
                    background=pressable(surface(if(enabled) cardBg else fieldBg,outline,10f),10f)
                    setPadding(0,2,0,2)
                    setOnClickListener{move()}
                }, LinearLayout.LayoutParams(-2,-2).apply { marginStart=dp(4) })
            }
            row.addView(Button(this).apply {
                text=bracketLabel(bracketOf(tag)); setAllCaps(false); textSize=13f; typeface=Typeface.MONOSPACE
                minWidth=dp(44); minimumWidth=dp(44); minHeight=dp(32); minimumHeight=dp(32); setTextColor(Color.WHITE)
                background=pressable(surface(cardBg,accent,10f),10f)
                setPadding(dp(6),dp(2),dp(6),dp(2))
                contentDescription="Brackets for $tag: ${bracketLabel(bracketOf(tag))}. Tap to change."
                setOnClickListener { chooseTagBracket(tag) }
            }, LinearLayout.LayoutParams(-2,-2).apply { marginStart=dp(4) })
            small("↑",index>0) { val t=tags.removeAt(index); tags.add(index-1,t); rebuildTagRows(); onFormatChanged() }
            small("↓",index<tags.lastIndex) { val t=tags.removeAt(index); tags.add(index+1,t); rebuildTagRows(); onFormatChanged() }
            small("×",true) { tags.removeAt(index); rebuildTagRows(); onFormatChanged() }
            tagBox.addView(row,rowLp)
        }
        val add=Button(this).apply { text="Add tag"; setAllCaps(false); setTextColor(Color.WHITE); background=pressable(surface(fieldBg,outline,13f),13f); setOnClickListener { val choices=listOf("Title","Title ID","Region","Version","Platform","Content ID","Package type").filter{it !in tags}; if(choices.isEmpty()) return@setOnClickListener; android.app.AlertDialog.Builder(this@MainActivity).setTitle("Add filename tag").setItems(choices.toTypedArray()){_,which-> tags.add(choices[which]); rebuildTagRows(); onFormatChanged() }.show() } }
        // Only offer "Add tag" while at least one tag has been removed and can be added back.
        if(allFilenameTags.any { it !in tags }) tagBox.addView(add)
    }

    // Small grey explanation line shown under an option.
    private fun infoText(t:String):TextView = TextView(this).apply {
        text=t; textSize=12f; setTextColor(muted); setPadding(4,0,0,8)
    }

    private fun smallControl(label:String, enabled:Boolean, move:()->Unit): Button =
        Button(this).apply {
            text=label; isEnabled=enabled; setAllCaps(false); textSize=14f
            minWidth=dp(32); minimumWidth=dp(32); minHeight=dp(32); minimumHeight=dp(32)
            setTextColor(if(enabled) Color.WHITE else muted)
            background=pressable(surface(if(enabled) cardBg else fieldBg,outline,10f),10f)
            setPadding(0,2,0,2)
            setOnClickListener{move()}
        }

    private fun rebuildFolderTagRows() {
        val previousChecks = folderTagChecks.mapValues { it.value.isChecked }
        folderTagBox.removeAllViews(); folderTagChecks.clear()
        folderTags.forEachIndexed { index, tag ->
            val row=LinearLayout(this).apply {
                orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL
                setPadding(8,5,8,5); background=surface(fieldBg,outline,12f)
            }
            val rowLp=LinearLayout.LayoutParams(-1,-2); rowLp.bottomMargin=(7*resources.displayMetrics.density).toInt()
            val cb=CheckBox(this).apply { text=tag; isChecked=previousChecks[tag] ?: savedFolderChecks[tag] ?: true; styleCheck(this); setOnCheckedChangeListener { _, _ -> onFormatChanged() } }
            folderTagChecks[tag]=cb
            row.addView(cb,LinearLayout.LayoutParams(0,-2,1f))
            row.addView(smallControl("↑",index>0) { val t=folderTags.removeAt(index); folderTags.add(index-1,t); rebuildFolderTagRows(); onFormatChanged() })
            row.addView(smallControl("↓",index<folderTags.lastIndex) { val t=folderTags.removeAt(index); folderTags.add(index+1,t); rebuildFolderTagRows(); onFormatChanged() })
            folderTagBox.addView(row,rowLp)
        }
    }

    private fun cleanFolder(s:String):String =
        s.filter{ !Character.isISOControl(it) && it !in "\\/:*?\"<>|" }.replace(Regex("\\s+")," ").trim().trim('.').trim().take(120)

    // Builds one folder name for a group of files that share a Game ID.
    private fun buildFolderName(group:List<Item>):String = buildFolderNameFromMetas(group.map { it.meta })

    private fun buildFolderNameFromMetas(group:List<Meta>):String {
        val ordered=group.sortedBy { packageOrder(it.kind) }
        val primary=ordered.first()                       // base game when present
        val name=cleanFolder(ordered.map { it.title }.firstOrNull { it.isNotBlank() }.orEmpty())
        val id=cleanFolder(primary.titleId)
        val console=cleanFolder(primary.platform)
        val parts=mutableListOf<String>()
        folderTags.filter { folderTagChecks[it]?.isChecked==true }.forEach { tag ->
            val v=when(tag) { "Game name"->name; "Game ID"->id; "Console"->console; else->"" }
            if(v.isBlank()) return@forEach
            parts.add(if(folderBracket.isChecked && tag!="Game name") "[$v]" else v)
        }
        if(parts.isEmpty()) parts.add(id)
        return cleanFolder(parts.joinToString(folderSeparator.text.toString())).ifBlank { id }
    }

    private fun assignFolders() {
        if(!moveToFolders.isChecked) { items.forEach { it.folder="" }; return }
        val groups=items.filter { it.meta.titleId.isNotBlank() }.groupBy { it.meta.titleId.uppercase(Locale.ROOT) }
        items.forEach { item ->
            val g=groups[item.meta.titleId.uppercase(Locale.ROOT)]
            item.folder=if(g==null) "" else buildFolderName(g)
        }
    }

    private fun folderLine(item:Item):String = when {
        !moveToFolders.isChecked -> ""
        item.folder.isNotBlank() -> "\nFolder: ${item.folder}"
        else -> "\nFolder: none (no Game ID, stays in place)"
    }

    private fun moveIntoGameFolders(toMove:List<Item>, renameSummary:String, fallbackFolderUri:Uri? = null) {
        val dest=root
        if(dest==null) {
            status.text="$renameSummary Files were not moved: use \"Select folder\" so the app knows where to create game folders."
            if (renameSummary.endsWith("0 failed.")) showOpenFolderAction(fallbackFolderUri)
            recordDebug("FOLDER_MOVE_SKIPPED reason=no_scan_root")
            return
        }
        status.text="$renameSummary Moving files into game folders…"
        worker.execute {
            var moved=0; var failed=0; var skipped=0; var created=0
            val dirs=HashMap<String,DocumentFile>()
            val newRecords=mutableListOf<MoveRecord>()
            val createdFolderUris=HashSet<String>()
            val remaps=mutableListOf<Pair<Uri,Uri>>()
            try {
                dest.listFiles().filter { it.isDirectory }.forEach { d -> d.name?.let { dirs[it.lowercase(Locale.ROOT)]=d } }
            } catch (e:Exception) {
                recordDebug("FOLDER_LIST_ERROR error=${e.message ?: e.javaClass.simpleName}")
            }
            // Move in alphabetical order of the final filename (case-insensitive), so each game folder
            // gets its files in order even when the file manager sorts by date added/modified.
            val ordered=toMove.sortedWith(
                compareBy<Item> { it.folder.lowercase(Locale.ROOT) }
                    .thenBy { (if(it.proposed.isNotBlank()) it.proposed else it.old).lowercase(Locale.ROOT) }
            )
            ordered.forEach { item ->
                if(item.folder.isBlank()) { skipped++; return@forEach }
                try {
                    val parent=item.file.parentFile
                    if(parent==null) {
                        failed++
                        recordDebug("FOLDER_MOVE_FAILED file=${item.file.name} reason=no_parent_folder (file was picked individually)")
                        return@forEach
                    }
                    var folder=dirs[item.folder.lowercase(Locale.ROOT)]
                    if(folder==null) {
                        folder=dest.createDirectory(item.folder)
                        if(folder!=null) { dirs[item.folder.lowercase(Locale.ROOT)]=folder; created++; createdFolderUris.add(folder.uri.toString()) }
                    }
                    if(folder==null) {
                        failed++
                        recordDebug("FOLDER_CREATE_FAILED folder=${item.folder}")
                        return@forEach
                    }
                    if(parent.uri==folder.uri) { moved++; return@forEach }
                    val fileName=item.file.name
                    if(fileName!=null && folder.findFile(fileName)!=null) {
                        failed++
                        recordDebug("FOLDER_MOVE_CONFLICT file=$fileName folder=${item.folder}")
                        return@forEach
                    }
                    val oldFileUri=item.file.uri
                    val result=DocumentsContract.moveDocument(contentResolver,item.file.uri,parent.uri,folder.uri)
                    if(result!=null) {
                        moved++
                        remaps.add(oldFileUri to result)
                        // Remember where the file came from so "Undo send to folder" can move it back.
                        newRecords.add(MoveRecord(result.toString(),fileName.orEmpty(),parent.uri.toString(),folder.uri.toString(),folder.uri.toString() in createdFolderUris))
                    } else { failed++; recordDebug("FOLDER_MOVE_FAILED file=$fileName folder=${item.folder} reason=provider_returned_null") }
                } catch (e:Exception) {
                    failed++
                    recordDebug("FOLDER_MOVE_ERROR file=${item.file.name} error=${e.message ?: e.javaClass.simpleName}")
                }
            }
            if(newRecords.isNotEmpty() || remaps.isNotEmpty()) {
                val all=loadMoveHistory()
                remaps.forEach { (a,b) -> remapRecords(all,a,b) }   // same file moved again: older records follow it
                all.addAll(newRecords); saveMoveHistory(all)
                recordDebug("FOLDER_MOVE_RECORDED files=${newRecords.size} undoAvailable=${all.size}")
            }
            recordDebug("FOLDER_MOVE_DONE moved=$moved failed=$failed skipped=$skipped foldersCreated=$created")
            runOnUiThread {
                status.text="$renameSummary Moved $moved file(s) into game folders ($created new folder(s)); $failed failed, $skipped left in place."
                if (renameSummary.startsWith("Renamed ") && renameSummary.endsWith("0 failed.")) showOpenFolderAction(root?.uri ?: fallbackFolderUri)
            }
        }
    }

    // ---- Undo "send to folder" -------------------------------------------------------------
    // Every file moved into a game folder is remembered (and saved, so it survives closing the app)
    // until it has been moved back. Undo restores each file to the folder it was sent from.
    private val moveHistoryLock = Any()

    private fun loadMoveHistory():MutableList<MoveRecord> = synchronized(moveHistoryLock) {
        val out=mutableListOf<MoveRecord>()
        try {
            val arr=JSONArray(getSharedPreferences("folder_moves",MODE_PRIVATE).getString("records","[]"))
            for(i in 0 until arr.length()) {
                val o=arr.getJSONObject(i)
                out.add(MoveRecord(o.getString("file"),o.optString("name"),o.getString("from"),o.getString("to"),o.optBoolean("created")))
            }
        } catch (_:Exception) {}
        out
    }

    private fun saveMoveHistory(records:List<MoveRecord>) {
        synchronized(moveHistoryLock) {
            val arr=JSONArray()
            records.takeLast(5000).forEach { r ->
                arr.put(JSONObject().put("file",r.fileUri).put("name",r.name).put("from",r.fromUri).put("to",r.toUri).put("created",r.folderCreated))
            }
            getSharedPreferences("folder_moves",MODE_PRIVATE).edit().putString("records",arr.toString()).apply()
        }
    }

    // A file's document id identifies it regardless of tree/plain Uri form; it changes when the file is renamed or moved.
    private fun docIdOf(uri:Uri):String? = try { DocumentsContract.getDocumentId(uri) } catch (_:Exception) { null }

    // The file with address `from` now has address `to` (it was renamed or moved again): keep every saved
    // "send to folder" record pointing at the file's current address so Undo can still find it.
    private fun remapRecords(records:MutableList<MoveRecord>, from:Uri, to:Uri):Boolean {
        val fromId=docIdOf(from) ?: return false
        var changed=false
        for(i in records.indices) {
            val r=records[i]
            if(docIdOf(Uri.parse(r.fileUri))==fromId && r.fileUri!=to.toString()) {
                records[i]=r.copy(fileUri=to.toString()); changed=true
            }
        }
        return changed
    }

    private fun remapMoveHistory(pairs:List<Pair<Uri,Uri>>) {
        if(pairs.isEmpty()) return
        synchronized(moveHistoryLock) {
            val all=loadMoveHistory()
            if(all.isEmpty()) return
            var changed=false
            pairs.forEach { (a,b) -> if(remapRecords(all,a,b)) changed=true }
            if(changed) { saveMoveHistory(all); recordDebug("FOLDER_HISTORY_REMAPPED pairs=${pairs.size}") }
        }
    }

    // Lower-case display names of everything directly inside a folder document.
    private fun childNames(dir:Uri):Set<String> {
        val out=HashSet<String>()
        val children=DocumentsContract.buildChildDocumentsUriUsingTree(dir,DocumentsContract.getDocumentId(dir))
        contentResolver.query(children,arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)?.use { c ->
            while(c.moveToNext()) c.getString(0)?.let { out.add(it.lowercase(Locale.ROOT)) }
        }
        return out
    }

    private fun confirmUndoFolderMoves() {
        val count=loadMoveHistory().size
        if(count==0) {
            status.text="Nothing to undo: no files have been sent to game folders yet."
            Toast.makeText(this,"Nothing to undo.",Toast.LENGTH_SHORT).show()
            return
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Undo send to folder?")
            .setMessage("Move $count file(s) back to the folder they were sent from. The order prefix (1., 2., ...) is removed from the filenames. Game folders created by the app are removed if they end up empty.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Undo") { _,_ -> undoFolderMoves() }
            .show()
    }

    private fun undoFolderMoves() {
        status.text="Moving files back…"
        worker.execute {
            val records=loadMoveHistory()
            val remaining=mutableListOf<MoveRecord>()
            val emptiedFolders=LinkedHashSet<String>()
            var restored=0; var failed=0; var missing=0
            recordDebug("UNDO_MOVE_START records=${records.size}")
            // Newest move first, so the order of the original operations is reversed.
            for(idx in records.indices.reversed()) {
                val r=records[idx]
                try {
                    val current=DocumentFile.fromSingleUri(this,Uri.parse(r.fileUri))
                    if(current==null || !current.exists()) {
                        missing++
                        recordDebug("UNDO_MOVE_MISSING file=${r.name} reason=not_found_in_game_folder")
                        if(r.folderCreated) emptiedFolders.add(r.toUri)
                        continue
                    }
                    val name=current.name ?: r.name
                    val existing=childNames(Uri.parse(r.fromUri))
                    // The sequential order prefix ("1. ", "2. " ...) only makes sense inside the game folder,
                    // so it is removed when the file goes back. If the plain name is already taken, keep the prefix.
                    val plainName=name.replace(Regex("^\\d+\\.\\s+"),"")
                    val finalName=if(plainName.isNotBlank() && plainName!=name && plainName.lowercase(Locale.ROOT) !in existing) plainName else name
                    if(name.isNotBlank() && finalName.lowercase(Locale.ROOT) in existing) {
                        failed++; remaining.add(r)
                        recordDebug("UNDO_MOVE_CONFLICT file=$name reason=name_already_exists_in_original_folder")
                        continue
                    }
                    var result=DocumentsContract.moveDocument(contentResolver,current.uri,Uri.parse(r.toUri),Uri.parse(r.fromUri))
                    if(result!=null && finalName!=name) {
                        val moved=DocumentFile.fromSingleUri(this,result)
                        val renamed=if(moved!=null) renameDoc(moved,result,finalName) else null
                        if(renamed!=null) { result=renamed; recordDebug("UNDO_PREFIX_REMOVED from=$name to=$finalName") }
                        else recordDebug("UNDO_PREFIX_REMOVE_FAILED file=$name (moved back, kept numbered name)")
                    }
                    if(result!=null) {
                        restored++
                        // If this file was sent to a folder earlier too, that older record must follow it back.
                        val older=records.subList(0,idx).toMutableList()
                        if(remapRecords(older,current.uri,result)) for(k in older.indices) records[k]=older[k]
                        if(r.folderCreated) emptiedFolders.add(r.toUri)
                    } else {
                        failed++; remaining.add(r)
                        recordDebug("UNDO_MOVE_FAILED file=$name reason=provider_returned_null")
                    }
                } catch (e:Exception) {
                    failed++; remaining.add(r)
                    recordDebug("UNDO_MOVE_ERROR file=${r.name} error=${e.message ?: e.javaClass.simpleName}")
                }
            }
            // Anything that could not be moved back stays recorded so Undo can be tried again.
            remaining.reverse()
            saveMoveHistory(remaining)

            // Remove only the game folders this app created, and only if they are now empty.
            var removedFolders=0
            emptiedFolders.forEach { folderUri ->
                try {
                    val uri=Uri.parse(folderUri)
                    if(childNames(uri).isEmpty() && DocumentsContract.deleteDocument(contentResolver,uri)) removedFolders++
                } catch (e:Exception) {
                    recordDebug("UNDO_FOLDER_REMOVE_FAILED folder=$folderUri error=${e.message ?: e.javaClass.simpleName}")
                }
            }
            recordDebug("UNDO_MOVE_DONE restored=$restored failed=$failed missing=$missing foldersRemoved=$removedFolders stillRecorded=${remaining.size}")
            runOnUiThread {
                status.text="Moved $restored file(s) back" +
                    (if(removedFolders>0) ", removed $removedFolders empty game folder(s)" else "") +
                    (if(failed>0) "; $failed could not be moved back (see Debug Log, press Undo again to retry)" else "") +
                    (if(missing>0) "; $missing no longer in their game folder" else "") +
                    ". Rescan to refresh."
            }
        }
    }

    // Default: Title, Title ID, Region, Version, Platform and Package type ticked, Content ID in the list but unticked.
    // Compact: only Title, Title ID and Version. Custom text and the game-folder options are left alone.
    private fun applyPreset(compact:Boolean) {
        suppressRefresh=true
        try {
            val list=if(compact) listOf("Title","Title ID","Version") else listOf("Title","Title ID","Region","Version","Platform","Content ID","Package type")
            tags.clear(); tags.addAll(list)
            rebuildTagRows()
            tagChecks.forEach { (tag,cb) -> cb.isChecked=(tag!="Content ID") }
            tagBrackets.clear()
            separator.setText(if(compact) "_" else " - "); separatorOn.isChecked=true
        } finally { suppressRefresh=false }
        refreshAll()
    }

    // ---- Remembered filename-format settings ------------------------------------------------
    // Everything in "2. Filename format" is saved when the app leaves the foreground and restored
    // on the next start. Defaults apply the first time (nothing saved yet).
    private val allFilenameTags = listOf("Title","Title ID","Region","Version","Platform","Content ID","Package type")
    private var savedFormat: JSONObject? = null
    private val savedTagChecks = HashMap<String,Boolean>()
    private val savedFolderChecks = HashMap<String,Boolean>()

    private fun savedStr(key:String, def:String):String = savedFormat?.optString(key,def) ?: def
    private fun savedBool(key:String, def:Boolean):Boolean = savedFormat?.optBoolean(key,def) ?: def

    private fun loadSavedFormat() {
        try {
            val raw=getSharedPreferences("renamer_settings",MODE_PRIVATE).getString("format_state",null) ?: return
            val o=JSONObject(raw); savedFormat=o
            o.optJSONArray("tags")?.let { arr ->
                val list=(0 until arr.length()).map { arr.getString(it) }.filter { it in allFilenameTags }.distinct()
                tags.clear(); tags.addAll(list)
            }
            o.optJSONArray("folderTags")?.let { arr ->
                val list=(0 until arr.length()).map { arr.getString(it) }.distinct()
                if(list.toSet()==folderTags.toSet()) { folderTags.clear(); folderTags.addAll(list) }
            }
            o.optJSONObject("tagChecks")?.let { c -> c.keys().forEach { savedTagChecks[it]=c.optBoolean(it,true) } }
            if(o.has("includeType")) {
                // Older versions had an "Include package type" checkbox and always put the Package type tag last.
                // Keep the same filenames: it goes last and is ticked only if both the tag and the checkbox were.
                if("Package type" in tags) { tags.remove("Package type"); tags.add("Package type") }
                savedTagChecks["Package type"]=(savedTagChecks["Package type"] ?: true) && o.optBoolean("includeType",true)
            }
            if(o.has("includeTitle")) {
                // Older versions ignored the Title row and used an "Include title" checkbox, with the title always first.
                // Keep the same filenames: Title goes first and is ticked or not as that checkbox was.
                tags.remove("Title"); tags.add(0,"Title")
                savedTagChecks["Title"]=o.optBoolean("includeTitle",true)
            }
            o.optJSONObject("tagBrackets")?.let { b -> b.keys().forEach { k -> tagBrackets[k]=b.optString(k,"") } }
            if(o.optJSONObject("tagBrackets")==null && o.has("bracket")) {
                // Older versions had one "Bracket tags" checkbox (and a style) for every tag except Title. Keep the same names.
                val st=if(o.optBoolean("bracket",true)) o.optString("bracketStyle","[]").let { if(it.length==2) it else "[]" } else ""
                allFilenameTags.filter { it!="Title" }.forEach { tagBrackets[it]=st }
            }
            o.optJSONObject("folderTagChecks")?.let { c -> c.keys().forEach { savedFolderChecks[it]=c.optBoolean(it,true) } }
        } catch (e:Exception) {
            recordDebug("SETTINGS_LOAD_FAILED ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun saveFormat() {
        try {
            val o=JSONObject()
            o.put("tags",JSONArray(tags))
            o.put("tagChecks",JSONObject().apply { tagChecks.forEach { (k,v) -> put(k,v.isChecked) } })
            o.put("separatorOn",separatorOn.isChecked)
            o.put("customOn",customOn.isChecked)
            o.put("separator",separator.text.toString())
            o.put("custom",customText.text.toString())
            o.put("tagBrackets",JSONObject().apply { tags.forEach { put(it,bracketOf(it)) } })
            o.put("versionPrefix",versionPrefix.isChecked)
            o.put("folderTags",JSONArray(folderTags))
            o.put("folderTagChecks",JSONObject().apply { folderTagChecks.forEach { (k,v) -> put(k,v.isChecked) } })
            o.put("folderSeparator",folderSeparator.text.toString())
            o.put("folderBracket",folderBracket.isChecked)
            o.put("sequential",sequentialPrefix.isChecked)
            o.put("floatingPreview",floatingPreview.isChecked)
            getSharedPreferences("renamer_settings",MODE_PRIVATE).edit().putString("format_state",o.toString()).apply()
        } catch (_:Throwable) {}
    }

    override fun onPause() { saveFormat(); super.onPause() }

    override fun onDestroy() { super.onDestroy(); worker.shutdownNow() }

    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data); if(resultCode!=RESULT_OK || data==null) return
        when(requestCode) {
            pickFolder -> {
                val uri=data.data ?: return
                try { contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_:Exception){}
                root=DocumentFile.fromTreeUri(this,uri)
                recordDebug("FOLDER_SELECTED name=${root?.name ?: "unknown"} uri=$uri")
                status.text="Folder selected: ${root?.name}. Starting scan…"
                scanFolder()
            }
            pickDummyRenameFolder -> {
                val uri=data.data ?: return
                try { contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_:Exception) {}
                renameFolderFilesToDummyNames(DocumentFile.fromTreeUri(this,uri))
            }
            pickFiles -> {
                val uris=mutableListOf<Uri>(); data.clipData?.let { clip -> for(i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) } ?: data.data?.let{uris.add(it)}
                val selected = uris.mapNotNull { uri ->
                    try { contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_:Exception) {}
                    DocumentFile.fromSingleUri(this,uri)
                }
                processFiles(selected, clearExisting=false, label="Reading selected files")
            }
            exportCsv,exportJson,exportTxt -> writeExport(data.data ?: return,requestCode)
            exportDebugLog -> writeDebugLog(data.data ?: return)
        }
    }

    private fun selectFolderForDummyRename() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),pickDummyRenameFolder)
    }

    private fun renameFolderFilesToDummyNames(folder: DocumentFile?) {
        if (folder == null || !folder.isDirectory) {
            Toast.makeText(this,"Could not open the selected folder.",Toast.LENGTH_LONG).show()
            return
        }
        worker.execute {
            val files = try {
                folder.listFiles().filter { it.isFile }.sortedBy { it.name?.lowercase(Locale.ROOT) ?: "" }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this,"Could not list folder: ${e.message}",Toast.LENGTH_LONG).show() }
                return@execute
            }
            if (files.isEmpty()) {
                runOnUiThread { Toast.makeText(this,"The selected folder contains no files.",Toast.LENGTH_SHORT).show() }
                return@execute
            }

            // Move everything to unique temporary names first so existing names such as
            // file1.pkg cannot block another file from receiving that dummy name.
            val staged = mutableListOf<Pair<DocumentFile,String>>()
            var stageFailures = 0
            files.forEachIndexed { index, file ->
                val oldName = file.name ?: "unnamed_$index"
                val extension = oldName.substringAfterLast('.', "").let { ext ->
                    if (ext.isNotEmpty() && oldName.lastIndexOf('.') > 0) ".$ext" else ""
                }
                val tempName = ".ps5renamer_tmp_${System.nanoTime()}_$index$extension"
                if (file.renameTo(tempName)) staged.add(file to extension) else stageFailures++
            }

            var renamed = 0
            var finalFailures = 0
            staged.forEachIndexed { index, (file, extension) ->
                if (file.renameTo("file${index + 1}$extension")) renamed++ else finalFailures++
            }
            val message = "DUMMY_RENAME_DONE folder=${folder.name ?: folder.uri} total=${files.size} renamed=$renamed stageFailures=$stageFailures finalFailures=$finalFailures"
            recordDebug(message)
            runOnUiThread {
                // The files on disk just changed names, so any listed entries are now stale.
                items.clear(); previewIndex=0; updateLivePreview()
                preview.text = "Files were renamed on disk. Rescan or select files to continue."
                Toast.makeText(
                    this,
                    "Dummy rename complete: $renamed/${files.size} files renamed" +
                        if (stageFailures + finalFailures > 0) ". Some files could not be renamed; check Debug Log." else ".",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // Same file reached through a folder scan (tree URI) or the file picker (document URI) has
    // different URIs but the same provider + document id, so match files on that.
    private fun docKey(file:DocumentFile):String = try {
        file.uri.authority.orEmpty() + "|" + DocumentsContract.getDocumentId(file.uri)
    } catch (_:Exception) { file.uri.toString() }

    private fun fileExists(file:DocumentFile):Boolean = try { file.exists() } catch (_:Exception) { false }

    private fun processFiles(files: List<DocumentFile>, clearExisting: Boolean, label: String) {
        if (scanInProgress) { status.text = "A scan is already running."; return }
        scanInProgress = true
        if (clearExisting) { items.clear(); previewIndex=0; updateLivePreview(); preview.text = "Scanning folder…" }
        status.text = "$label… 0/${files.size}"
        worker.execute {
            val metadataStart = SystemClock.elapsedRealtime()
            logDebug("METADATA_START files=${files.size}")
            var completed = 0
            val parsed = mutableListOf<Item>()
            files.forEach { file ->
                if (file.name?.lowercase(Locale.ROOT)?.endsWith(".pkg") == true && parsed.none { docKey(it.file) == docKey(file) }) {
                    try {
                        val meta = applyNameHint(parsePkg(file.uri), file.name)
                        parsed.add(Item(file, file.name ?: "unnamed.pkg", meta))
                    } catch (e: Exception) {
                        val fileName = file.name ?: "unnamed.pkg"
                        val message = e.message ?: e.javaClass.simpleName
                        logDebug("PKG_PARSE_ERROR file=$fileName error=$message")
                        // Some PS5 FIH variants do not expose the embedded CNT marker in the
                        // header window supported by this parser. Keep the file actionable:
                        // recover the title ID and a readable title from its filename instead
                        // of inserting an entirely empty Meta record.
                        val fallback = if (message.contains("FIH container not recognized", ignoreCase = true)) {
                            metadataFromFilename(fileName)
                        } else null
                        if (fallback != null) {
                            logDebug("PKG_METADATA_FALLBACK file=$fileName platform=${fallback.platform} titleId=${fallback.titleId} kind=${fallback.kind} source=filename")
                            parsed.add(Item(file, fileName, fallback))
                        } else {
                            parsed.add(Item(file, fileName, Meta()))
                        }
                    }
                }
                completed++
                if (completed % 5 == 0 || completed == files.size) {
                    val done = completed
                    runOnUiThread { status.text = "$label… $done/${files.size} (metadata read)" }
                }
            }
            val metadataElapsed = SystemClock.elapsedRealtime() - metadataStart
            logDebug("METADATA_DONE elapsedMs=$metadataElapsed examined=$completed pkgParsed=${parsed.size}")
            val staleKeys: Set<String> = if (clearExisting) emptySet()
                else items.toList().filter { !fileExists(it.file) }.map { docKey(it.file) }.toSet()
            runOnUiThread {
                if (staleKeys.isNotEmpty()) {
                    items.removeAll { docKey(it.file) in staleKeys }
                    logDebug("STALE_ITEMS_REMOVED count=${staleKeys.size} (file no longer exists, probably renamed or moved outside the app)")
                }
                val existing = items.map { docKey(it.file) }.toHashSet()
                val skippedDup = parsed.count { docKey(it.file) in existing }
                parsed.filter { docKey(it.file) !in existing }.forEach { items.add(it) }
                if (skippedDup > 0) logDebug("DUPLICATES_IGNORED count=$skippedDup (file already in the list)")
                scanInProgress = false
                val totalElapsed = if (currentScanStartedAt > 0L) SystemClock.elapsedRealtime() - currentScanStartedAt else metadataElapsed
                if (currentScanStartedAt > 0L) logDebug("SCAN_COMPLETE totalElapsedMs=$totalElapsed itemsReady=${items.size}")
                currentScanStartedAt = 0L
                refreshNames()
            }
        }
    }

    // Filename-based recovery is deliberately limited to unsupported FIH wrappers.
    // It preserves useful PS5 identity fields while leaving package type explicitly unknown.
    private fun metadataFromFilename(fileName: String): Meta? {
        val titleId = Regex("""(?:CUSA|PPSA|PCAS|PPSB)[A-Z0-9]{5}""")
            .find(fileName.uppercase(Locale.ROOT))?.value ?: return null
        val contentId = Regex("""[A-Z]{2}[0-9]{4}-${Regex.escape(titleId)}_[A-Z0-9_]+""")
            .find(fileName.uppercase(Locale.ROOT))?.value.orEmpty()
        var title = fileName.substringBeforeLast('.', fileName)
        title = title.replace(Regex("""(?i)^[0-9]+\.\s*"""), "")
        if (contentId.isNotBlank()) {
            title = title.substringAfter(contentId, title)
        } else {
            title = title.replace(Regex("""(?i)^[A-Z]{2}[0-9]{4}-${Regex.escape(titleId)}_?"""), "")
        }
        title = title.trimStart(' ', '-', '_')
        title = title.replace(Regex("""(?i)\s*[-_]+\s*(?:\[.*|\(.*)$"""), "")
        title = title.replace('_', ' ').replace(Regex("""\s+"""), " ").trim(' ', '-', '_')
        if (title.isBlank()) title = titleId
        return Meta(
            platform = if (titleId.startsWith("PPSA") || titleId.startsWith("PCAS")) "PS5" else "PS4",
            title = title,
            titleId = titleId,
            contentId = contentId,
            region = "Unknown",
            version = "",
            kind = "Unknown"
        )
    }

    // Merged / 2-in-1 packages usually carry the base game's metadata, so the PKG itself does
    // not say that an update is included. Repack names often do, so a few keywords in the
    // original file name upgrade a plain "Game" to "Game+Update".
    private fun applyNameHint(meta:Meta, name:String?):Meta {
        // Disabled: file names are not trustworthy evidence of package contents. Kind comes from
        // the package metadata only.
        if (true || meta.kind != "Game" || name == null) return meta
        val n = name.lowercase(Locale.ROOT)
        val hints = listOf("merged", "2in1", "2 in 1", "2-in-1", "base+update", "base + update", "game+update", "game + update", "base and update")
        val hit = hints.firstOrNull { n.contains(it) } ?: return meta
        logDebug("KIND_HINT file=$name hint=\"$hit\" kind=Game+Update")
        return meta.copy(kind = "Game+Update")
    }

    private fun scanFolder() {
        val dir = root ?: run { status.text="Select a folder first."; return }
        if (scanInProgress) { status.text = "A scan is already running."; return }
        scanInProgress = true
        currentScanStartedAt = SystemClock.elapsedRealtime()
        logDebug("SCAN_START root=${dir.name ?: dir.uri}")
        items.clear(); previewIndex=0; updateLivePreview()
        status.text = "Searching folder…"
        preview.text = "Searching folders for PKG files…"
        worker.execute {
            val traversalStart = SystemClock.elapsedRealtime()
            logDebug("TRAVERSAL_START root=${dir.name ?: dir.uri}")
            val found = mutableListOf<DocumentFile>()
            val pending = ArrayDeque<DocumentFile>()
            pending.add(dir)
            var dirsVisited = 0
            var entriesVisited = 0
            var lastProgressLog = traversalStart
            while (pending.isNotEmpty()) {
                val current = pending.removeFirst()
                dirsVisited++
                try {
                    current.listFiles().forEach { f ->
                        entriesVisited++
                        if (f.isDirectory) pending.add(f)
                        else if (f.name?.lowercase(Locale.ROOT)?.endsWith(".pkg") == true) found.add(f)
                    }
                } catch (e: Exception) {
                    logDebug("DIRECTORY_ERROR uri=${current.uri} error=${e.message ?: e.javaClass.simpleName}")
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastProgressLog >= 2000) {
                    val elapsed = now - traversalStart
                    logDebug("TRAVERSAL_PROGRESS elapsedMs=$elapsed dirs=$dirsVisited entries=$entriesVisited pkg=${found.size} queuedDirs=${pending.size}")
                    lastProgressLog = now
                    val dirs = dirsVisited
                    val entries = entriesVisited
                    val count = found.size
                    runOnUiThread { status.text = "Searching… $dirs folders, $entries entries, $count PKG files" }
                }
            }
            val traversalElapsed = SystemClock.elapsedRealtime() - traversalStart
            logDebug("TRAVERSAL_DONE elapsedMs=$traversalElapsed dirs=$dirsVisited entries=$entriesVisited pkg=${found.size}")
            runOnUiThread {
                scanInProgress = false
                processFiles(found, clearExisting=true, label="Reading PKG metadata")
            }
        }
    }

    private fun refreshNames() {
        items.forEach { item -> item.proposed=buildName(item); item.number=0 }
        applySequentialNumbers()
        assignFolders()
        status.text="${items.size} PKG file(s) ready. Review the preview below."
        preview.text=if(items.isEmpty()) "Select files to preview new names." else items.joinToString("\n\n") { "${it.old}\n→ ${it.proposed}\n${it.meta.platform} • ${it.meta.titleId.ifBlank{"Unknown ID"}} • ${it.meta.kind.ifBlank{"Package"}}${folderLine(it)}" }
        updateLivePreview()
    }

    // Package versions are stored zero-padded (01.002.000). Filenames use the plain form (1.2.0).
    // Only all-digit parts are changed; anything else is left as it is.
    private fun shortVersion(v:String):String =
        v.trim().split('.').joinToString(".") { part -> if(part.isNotEmpty() && part.all { it.isDigit() }) part.trimStart('0').ifEmpty { "0" } else part }

    private fun buildName(item:Item):String = buildNameFor(item.meta,item.old)

    private fun buildNameFor(m:Meta, old:String):String {
        val values=mapOf(
            "Title" to m.title.ifBlank{old.substringBeforeLast(".")},
            "Title ID" to m.titleId,
            "Region" to m.region,
            // DLC / add-on packages carry only a placeholder package number (e.g. 01.000.000), not a
            // meaningful version like games and updates do, so it is left out of filenames.
            "Version" to (if(m.kind.equals("DLC",true)) "" else shortVersion(m.version).let { if(it.isNotBlank() && versionPrefix.isChecked) "v$it" else it }),
            "Platform" to m.platform,
            "Content ID" to m.contentId,
            "Package type" to m.kind
        )
        val parts=mutableListOf<String>()
        val custom=if(customOn.isChecked) clean(customText.text.toString()) else ""
        if(custom.isNotBlank()) parts.add(custom)
        tags.filter{tagChecks[it]?.isChecked==true}.forEach { tag ->
            val style=bracketOf(tag)
            val v=if(tag=="Title") clean(m.title) else clean(values[tag].orEmpty())
            if(v.isNotBlank() && (tag=="Title" || v!="Unknown"))
                parts.add(if(style.length==2) "${style[0]}$v${style[1]}" else v)
        }
        if(parts.isEmpty())
            parts.add(clean(old.substringBeforeLast(".")))

        val sep=if(separatorOn.isChecked) separator.text.toString() else " "

        // Android allows 255 bytes per file name. Keep the main part within 200 UTF-8 bytes so
        // ".pkg" and a sequential "N. " prefix always fit. Shorten the free-text title first and
        // never cut through a bracketed tag; as a last resort drop whole trailing tags.
        fun bytes(t:String)=t.toByteArray(Charsets.UTF_8).size
        val budget=200
        val working=parts.toMutableList()
        fun joined()=cleanNoCut(working.joinToString(sep))
        if(bytes(joined())>budget) {
            val idx=working.indices.filter{ !(working[it].startsWith("[") || working[it].startsWith("(") || working[it].startsWith("{")) }.maxByOrNull{ working[it].length }
            if(idx!=null) {
                var t=working[idx]
                while(t.length>12) {
                    t=t.dropLast(1).trimEnd()
                    working[idx]=t
                    if(bytes(joined())<=budget) break
                }
            }
        }
        while(working.size>1 && bytes(joined())>budget) working.removeAt(working.lastIndex)
        if(working.isNotEmpty()) {
            var t=working[0]
            while(t.length>1 && bytes(joined())>budget) { t=t.dropLast(1); working[0]=t }
        }
        val main=joined().trimEnd(' ','-','_')
        return main.trim()+".pkg"
    }

    // Numbers files game by game (Game, then Update, then DLC inside each game). The numbering
    // restarts at 1 for every game, whether or not "Make game folder" is ticked, so one game's
    // files are never mixed up with another game's. Files without a Game ID cannot be grouped,
    // so they share one separate running number.
    private fun applySequentialNumbers() {
        if (!moveToFolders.isChecked || !sequentialPrefix.isChecked || items.isEmpty()) return
        val groups=items.groupBy { if(it.meta.titleId.isBlank()) "\u0000"+it.file.uri else it.meta.titleId.uppercase(Locale.ROOT) }
        fun groupName(g:List<Item>):String =
            g.sortedBy { packageOrder(it.meta.kind) }.map { it.meta.title }.firstOrNull { it.isNotBlank() }.orEmpty()
                .ifBlank { g.first().old }.lowercase(Locale.ROOT)
        val orderedGroups=groups.values.sortedWith(
            compareBy<List<Item>> { groupName(it) }.thenBy { it.first().meta.titleId }
        )
        var running=0
        orderedGroups.forEach { g ->
            val hasGameId=g.first().meta.titleId.isNotBlank()
            var n=0
            g.sortedWith(compareBy<Item> { packageOrder(it.meta.kind) }.thenBy { it.old.lowercase(Locale.ROOT) }).forEach { item ->
                val number=if(hasGameId) ++n else ++running
                item.number=number
                item.proposed="$number. ${item.proposed}"
            }
        }
    }

    private fun packageOrder(kind:String):Int = when {
        kind.equals("Game", true) || kind.equals("Base", true) || kind.equals("Game+Update", true) -> 0
        kind.equals("Update", true) -> 1
        kind.equals("DLC", true) -> 2
        else -> 3
    }

    // DocumentFile.renameTo throws UnsupportedOperationException for files picked one by one
    // ("Choose PKG files" gives SingleDocumentFile). Fall back to the provider call directly.
    // Returns the document's current Uri after the rename, or null on failure.
    private fun renameDoc(file:DocumentFile, from:Uri, newName:String):Uri? {
        if(from==file.uri) {
            try { return if(file.renameTo(newName)) file.uri else null }
            catch (_:UnsupportedOperationException) {}
        }
        return try { DocumentsContract.renameDocument(contentResolver,from,newName) }
        catch (e:Exception) { recordDebug("RENAME_PROVIDER_ERROR to=$newName ${e.javaClass.simpleName}: ${e.message}"); null }
    }

    private fun docName(uri:Uri):String? = try { DocumentFile.fromSingleUri(this,uri)?.name } catch (_:Exception) { null }

    private fun resetRenameAction() {
        openFolderUri=null
        if (::renameActionButton.isInitialized) {
            renameActionButton.text="Rename Files"
            renameActionButton.setOnClickListener { renameAll() }
        }
    }

    private fun showOpenFolderAction(uri:Uri?) {
        if (uri==null) return
        openFolderUri=uri
        if (::renameActionButton.isInitialized) {
            renameActionButton.text="Open folder"
            renameActionButton.setOnClickListener { openSelectedFolder() }
        }
    }

    private fun openSelectedFolder() {
        val uri=openFolderUri ?: return
        try {
            val intent=Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri,"vnd.android.document/directory")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (e:Exception) {
            try {
                val fallback=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(fallback)
                Toast.makeText(this,"Your file manager could not open this folder directly. Navigate to it in the folder picker.",Toast.LENGTH_LONG).show()
            } catch (_:Exception) {
                Toast.makeText(this,"Could not open the destination folder.",Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun parentFolderUri(file:DocumentFile):Uri? {
        return try {
            val path=DocumentsContract.findDocumentPath(contentResolver,file.uri) ?: return root?.uri
            val ids=path.path
            val rootId=path.rootId ?: return root?.uri
            if (ids.size<2) root?.uri else {
                val tree=DocumentsContract.buildTreeDocumentUri(file.uri.authority, rootId)
                DocumentsContract.buildDocumentUriUsingTree(tree,ids[ids.size-2])
            }
        } catch (_:Exception) { root?.uri }
    }

    private fun renameAll() {
        if (openFolderUri!=null) { openSelectedFolder(); return }
        if(items.isEmpty()) { status.text="Select or scan PKG files first."; return }
        refreshNames()
        android.app.AlertDialog.Builder(this)
            .setTitle("Rename ${items.size} file(s)?")
            .setMessage("This changes the selected filenames" + (if(moveToFolders.isChecked) " and moves them into game folders" else "") + ". Review the preview before continuing.")
            .setNegativeButton("Cancel",null)
            .setPositiveButton("Rename") { _,_ ->
              val selected=items.toList()
              val moveAfter=moveToFolders.isChecked
              status.text="Renaming ${selected.size} file(s)…"
              worker.execute {
               var changed=0
               var failed=0
               // Only act on files that still exist, and only once per document.
               val snapshot=selected.distinctBy{docKey(it.file)}.filter{fileExists(it.file)}
               if(snapshot.size!=selected.size) recordDebug("RENAME_LIST_CLEANED listed=${selected.size} usable=${snapshot.size} (missing or duplicate entries ignored)")
               val cur=snapshot.map{it.file.uri}.toMutableList()
               val uriBeforeRename=cur.toList()
               try {
                val staged=mutableListOf<Pair<Int,String>>()
                val duplicateTargets=snapshot.groupBy{it.proposed.lowercase(Locale.ROOT)}
                    .filterValues{it.size>1}.values.flatten().map{it.file.uri}.toSet()
                val stamp=System.currentTimeMillis()

                // Stage selected files under temporary names first. This prevents
                // order-dependent collisions when selected files are being swapped/renamed.
                snapshot.forEachIndexed { index,item ->
                    val current=item.file.name.orEmpty()
                    val target=item.proposed
                    if(item.file.uri in duplicateTargets) {
                        failed++
                        recordDebug("RENAME_SKIPPED_DUPLICATE_TARGET file=$current target=$target")
                    } else if(current==target) {
                        changed++
                    } else if(item.file.parentFile==null) {
                        // Picked individually ("Choose PKG files"): Android drops our write grant once
                        // the document's address changes, so a two-step (temp name -> final name)
                        // rename would strand the file under the temp name. Rename once, directly.
                        if(snapshot.any { it!==item && it.file.name.equals(target,true) }) {
                            failed++
                            recordDebug("RENAME_SKIPPED_NAME_IN_USE file=$current target=$target (another selected file has that name; use Select folder)")
                        } else {
                            val u=renameDoc(item.file,cur[index],target)
                            if(u==null) {
                                failed++
                                recordDebug("RENAME_FAILED file=$current target=$target")
                            } else {
                                val actual=docName(u) ?: target
                                changed++
                                if(actual==target) recordDebug("RENAMED from=$current to=$target")
                                else recordDebug("RENAME_NAME_ADJUSTED from=$current wanted=$target providerName=$actual (a file with that name already existed)")
                            }
                        }
                    } else {
                        val temp=".ps5renamer_tmp_${stamp}_${index}.pkg"
                        val u=renameDoc(item.file,cur[index],temp)
                        if(u!=null) { cur[index]=u; staged.add(index to current) } else { failed++; recordDebug("RENAME_STAGE_FAILED file=$current") }
                    }
                }

                val stagedUris=staged.map{cur[it.first]}.toSet()
                staged.forEach { (index,oldName) ->
                    val item=snapshot[index]
                    val target=item.proposed
                    val parent=item.file.parentFile
                    val outsideConflict=parent?.listFiles()?.any { candidate ->
                        candidate.name.equals(target,true) && candidate.uri !in stagedUris
                    } ?: false

                    if(outsideConflict) {
                        // Never let a document provider silently create "(1)" variants.
                        renameDoc(item.file,cur[index],oldName)
                        failed++
                        recordDebug("RENAME_TARGET_EXISTS target=$target")
                    } else {
                        val u=renameDoc(item.file,cur[index],target)
                        val actual=if(u!=null) (docName(u) ?: target) else null
                        if(u!=null && actual==target) {
                            cur[index]=u
                            changed++
                            recordDebug("RENAMED from=$oldName to=$target")
                        } else {
                            // Provider failed, or silently picked a different name (e.g. "name (1).pkg"):
                            // best-effort restore the original name.
                            if(u!=null) { cur[index]=u; renameDoc(item.file,u,oldName) } else renameDoc(item.file,cur[index],oldName)
                            failed++
                            recordDebug("RENAME_FINAL_FAILED from=$oldName to=$target providerName=${actual ?: "none"}")
                        }
                    }
                }
               } catch (t:Throwable) {
                   failed++
                   recordDebug("RENAME_CRASH_PREVENTED ${t.javaClass.name}: ${t.message}")
                   Log.getStackTraceString(t).lines().take(25).forEach { recordDebug("  $it") }
               }
               // Files already sent to game folders get new addresses when renamed: update the saved
               // "send to folder" records so Undo can still find them.
               try { remapMoveHistory(uriBeforeRename.indices.filter{ uriBeforeRename[it]!=cur[it] }.map{ uriBeforeRename[it] to cur[it] }) } catch (_:Throwable) {}
               val renameSummary="Renamed $changed file(s); $failed failed."
               val destinationFolder = snapshot.firstOrNull()?.let { parentFolderUri(it.file) } ?: root?.uri
               val renameSucceeded = changed > 0 && failed == 0
               recordDebug("RENAME_DONE changed=$changed failed=$failed moveAfter=$moveAfter")
               runOnUiThread {
                   try {
                       val toMove=if(moveAfter) snapshot else emptyList()
                       items.clear(); previewIndex=0; updateLivePreview()
                       preview.text="Rescan or select files to continue."
                       if(toMove.isEmpty()) {
                           status.text="$renameSummary"
                           if(renameSucceeded) showOpenFolderAction(destinationFolder)
                       } else {
                           moveIntoGameFolders(toMove,renameSummary,destinationFolder)
                       }
                   } catch (t:Throwable) {
                       recordDebug("RENAME_UI_ERROR ${t.javaClass.name}: ${t.message}")
                       Log.getStackTraceString(t).lines().take(25).forEach { recordDebug("  $it") }
                       status.text="$renameSummary (post-rename step failed; see Debug Log)"
                   }
               }
              }
            }.show()
    }

    private fun export(request:Int) {
        if(items.isEmpty()) { status.text="Select or scan PKG files first."; return }; refreshNames()
        val mime=when(request) { exportCsv->"text/csv"; exportTxt->"text/plain"; else->"application/json" }
        val name=when(request) { exportCsv->"pkg-rename-list.csv"; exportTxt->"pkg-rename-list.txt"; else->"pkg-rename-list.json" }
        val i=Intent(Intent.ACTION_CREATE_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type=mime; putExtra(Intent.EXTRA_TITLE,name) }; startActivityForResult(i,request)
    }

    private fun writeExport(uri:Uri,kind:Int) {
        refreshNames(); val content=if(kind==exportTxt) {
            items.joinToString("\n\n") { "${it.old}\n→ ${it.proposed}" + (if(it.folder.isNotBlank()) "\nFolder: ${it.folder}" else "") }
        } else if(kind==exportCsv) {
            val rows=mutableListOf("old_name,new_name,platform,title_id,content_id,version,package_type,folder")
            items.forEach { val m=it.meta; rows.add(listOf(it.old,it.proposed,m.platform,m.titleId,m.contentId,m.version,m.kind,it.folder).joinToString(","){"\""+it.replace("\"","\"\"")+"\""}) }; rows.joinToString("\n")
        } else JSONArray().apply { items.forEach { val m=it.meta; put(JSONObject().put("old_name",it.old).put("new_name",it.proposed).put("platform",m.platform).put("title",m.title).put("title_id",m.titleId).put("content_id",m.contentId).put("region",m.region).put("version",m.version).put("package_type",m.kind).put("folder",it.folder)) } }.toString(2)
        try { contentResolver.openOutputStream(uri)?.bufferedWriter()?.use{it.write(content)}; status.text="Rename list exported." } catch(e:Exception) { status.text="Export failed: ${e.message}" }
    }

    // Same as clean() but without the 100-character cut.
    private fun cleanNoCut(s:String):String = s.filter{ !Character.isISOControl(it) && it !in "\\/:*?\"<>|" }.replace(Regex("\\s+")," ").trim()
    private fun clean(s:String):String = s.filter{ !Character.isISOControl(it) && it !in "\\/:*?\"<>|" }.replace(Regex("\\s+")," ").trim().take(100)

    private fun parsePkg(uri:Uri):Meta {
        val parseStarted = System.nanoTime()
        var descriptorFailure = "none"
        logDebug("PKG_OPEN_START uri=${uri.lastPathSegment ?: "unknown"}")
        val pfd = contentResolver.openFileDescriptor(uri, "r")
        if (pfd != null) {
            var directInput: FileInputStream? = null
            try {
                directInput = FileInputStream(pfd.fileDescriptor)
                val channel = directInput.channel
                val length = channel.size() // Also confirms that the descriptor is seekable.
                channel.position(0)
                logDebug("PKG_SOURCE_READY mode=direct_file_channel length=$length")
            } catch (e: Exception) {
                descriptorFailure = "${e.javaClass.simpleName}:${e.message ?: "no_message"}".take(180)
                logDebug("PKG_CHANNEL_FALLBACK reason=$descriptorFailure")
                try { directInput?.close() } catch (_: Exception) {}
                directInput = null
            }
            if (directInput != null) {
                try {
                    val descriptorStarted = System.nanoTime()
                    directInput.use { input ->
                        val channel = input.channel
                        val result = parsePkgFromChannel(channel)
                        logDebug("PKG_SOURCE_DONE mode=direct_file_channel elapsedMs=${(System.nanoTime()-descriptorStarted)/1_000_000}")
                        logDebug("PKG_PARSE_DONE totalElapsedMs=${(System.nanoTime()-parseStarted)/1_000_000} source=direct_file_channel")
                        return result
                    }
                } finally { try { pfd.close() } catch (_: Exception) {} }
            } else {
                try { pfd.close() } catch (_: Exception) {}
            }
        } else {
            descriptorFailure = "openFileDescriptor_returned_null"
            logDebug("PKG_DESCRIPTOR_UNAVAILABLE")
        }
        // Compatibility fallback only for providers that do not expose a seekable descriptor.
        val tmp=cacheDir.resolve("scan-${System.nanoTime()}.pkg")
        val copyStarted = System.nanoTime()
        var copiedBytes = 0L
        try {
            contentResolver.openInputStream(uri)!!.use { input ->
                tmp.outputStream().use { output ->
                    val buffer = ByteArray(128*1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        copiedBytes += n
                    }
                }
            }
            logDebug("PKG_TEMP_COPY_DONE elapsedMs=${(System.nanoTime()-copyStarted)/1_000_000} bytes=$copiedBytes")
            val result = FileInputStream(tmp).use { input ->
                logDebug("PKG_SOURCE mode=temp_file_channel length=${tmp.length()} descriptorIssue=$descriptorFailure")
                parsePkgFromChannel(input.channel)
            }
            logDebug("PKG_PARSE_DONE totalElapsedMs=${(System.nanoTime()-parseStarted)/1_000_000} source=temp_file_channel")
            return result
        } finally { tmp.delete() }
    }

    private fun parsePkgFromChannel(channel: SeekableByteChannel): Meta {
        fun readAt(pos: Long, length: Int): ByteArray {
            require(pos >= 0 && length >= 0) { "Invalid read range" }
            val buffer = ByteBuffer.allocate(length)
            channel.position(pos)
            while (buffer.hasRemaining()) {
                val n = channel.read(buffer)
                if (n < 0) throw java.io.EOFException("Unexpected end of PKG")
                if (n == 0) continue
            }
            return buffer.array()
        }
        fun be32(pos: Long): Long =
            ByteBuffer.wrap(readAt(pos, 4)).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xffffffffL
        fun le64(pos: Long): Long =
            ByteBuffer.wrap(readAt(pos, 8)).order(ByteOrder.LITTLE_ENDIAN).long
        fun ascii(pos: Long, len: Int): String =
            readAt(pos, len).toString(Charsets.US_ASCII).trim('\u0000', ' ')

        val parserStarted = System.nanoTime()
        val fileLen = channel.size()
        require(fileLen >= 4) { "PKG file is too small" }
        var base = 0L
        var containerEnd = fileLen
        var magic = ascii(0, 4)
        val headerMagic = magic
        logDebug("PKG_HEADER_DONE elapsedMs=${(System.nanoTime()-parserStarted)/1_000_000} length=$fileLen magic=${magic.toByteArray(Charsets.US_ASCII).joinToString("") { "%02x".format(it) }}")

        if (magic == "\u007fFIH") {
            // PS5 finalized-image header: SC/CNT offset and size are little-endian u64s.
            // The CNT is commonly far beyond the first MiB, so scanning near the header
            // for an inline marker is incorrect.
            require(fileLen >= 0xA8) { "Truncated PS5 FIH header" }
            logDebug("PKG_FIH_HEADER_HEX " + readAt(0, minOf(fileLen, 0x100L).toInt()).joinToString("") { "%02x".format(it) })
            val cntOffset = le64(0x58)
            val segSize = le64(0xA0)
            // The u64 at 0xA0 is NOT the CNT size: real files show cntOffset - segSize == 0x150000,
            // i.e. it is the size of the preceding segment ending at cntOffset. So only the CNT
            // offset is trusted; the CNT is bounded by the end of the file and every table entry
            // is bounds-checked against that.
            require(cntOffset >= 0x10000L && cntOffset <= fileLen - 0x5A0L) {
                "Invalid PS5 FIH SC/CNT offset=$cntOffset segSize=$segSize fileSize=$fileLen"
            }
            val cntSize = fileLen - cntOffset
            base = cntOffset
            containerEnd = fileLen
            magic = ascii(base, 4)
            logDebug("PKG_FIH_SEGMENTS signedType=${readAt(5, 1)[0].toInt() and 0xff} cntOffset=$cntOffset cntSize=$cntSize cntMagic=${magic.toByteArray(Charsets.US_ASCII).joinToString("") { "%02x".format(it) }}")
            require(magic == "\u007fCNT") {
                "PS5 FIH points to invalid SC/CNT segment (magic=$magic offset=$cntOffset)"
            }
        }

        logDebug("PKG_FIH_DONE sourceMagic=$headerMagic base=$base containerEnd=$containerEnd")
        if (magic != "\u007fCNT") throw IllegalArgumentException("Unsupported PKG header magic=$headerMagic")

        val tableStarted = System.nanoTime()
        val contentId = ascii(base + 0x40, 0x24)
        val titleId = Regex("""(?:CUSA|PPSA|PCAS|PPSB)[A-Z0-9]{5}""").find(contentId)?.value.orEmpty()
        val count = be32(base + 0x10).toInt()
        val table = be32(base + 0x18)
        val ctype = if (base + 0x78 <= fileLen) be32(base + 0x74) else -1L
        logDebug("PKG_CNT_HEADER_HEX ctype=0x%x ".format(ctype) + readAt(base, minOf(0x100L, fileLen - base).toInt()).joinToString("") { "%02x".format(it) })
        if (count !in 1..10000 || table < 0L || table > containerEnd - base ||
            count.toLong() * 32L > (containerEnd - base) - table) {
            throw IllegalArgumentException("Invalid entry table count=$count offset=$table")
        }
        logDebug("PKG_TABLE_HEADER_DONE elapsedMs=${(System.nanoTime()-tableStarted)/1_000_000} entries=$count tableOffset=$table")

        val entriesStarted = System.nanoTime()
        var sfo: ByteArray? = null
        var json: ByteArray? = null
        var patch = false
        val patchIds = linkedSetOf<String>()
        val allIds = mutableListOf<String>()
        for (i in 0 until count) {
            val e = base + table + i * 32L
            val id = be32(e).toInt()
            allIds.add("%04x".format(id))
            val flags = be32(e + 8)
            val off = be32(e + 16)
            val size = be32(e + 20)
            val payloadPos = base + off
            if (off < 0 || size <= 0 || payloadPos < base ||
                payloadPos > containerEnd || size > containerEnd - payloadPos ||
                size > 8 * 1024 * 1024 ||
                ((flags and 0x80000000L) != 0L && id != 0x1000 && id != 0x2000)) continue
            if (id == 0x1000) sfo = readAt(payloadPos, size.toInt())
            if (id == 0x2000) json = readAt(payloadPos, size.toInt())
            if (id == 0x1008 || id == 0x0407 || id == 0x0408) { patch = true; patchIds.add("0x%04x".format(id)) }
        }
        logDebug("PKG_ENTRIES_DONE elapsedMs=${(System.nanoTime()-entriesStarted)/1_000_000} sfoBytes=${sfo?.size ?: 0} jsonBytes=${json?.size ?: 0}")

        val metadataStarted = System.nanoTime()
        val fields = sfo?.let { parseSfo(it) } ?: json?.let { parseJson(it) } ?: emptyMap()
        logDebug("PKG_METADATA_DECODE_DONE elapsedMs=${(System.nanoTime()-metadataStarted)/1_000_000} fields=${fields.size}")
        logDebug("PKG_FIELDS titleId=$titleId " + fields.entries.filter { it.key != "REMOTE_PLAY_KEY" }.sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value.replace(' ', '_').take(48)}" })
        val title = fields["TITLE"].orEmpty().ifBlank { fields["title"].orEmpty() }
        val version = fields["APP_VER"].orEmpty().ifBlank { fields["version"].orEmpty() }
        val category = fields["CATEGORY"].orEmpty().ifBlank { fields["category"].orEmpty() }
        val platform = if (headerMagic == "\u007fFIH" || json != null ||
            titleId.startsWith("PPSA") || titleId.startsWith("PCAS")) "PS5" else "PS4"
        // A full game package (category "gd") that also carries patch data is a 2-in-1
        // Base + Update package; it counts as the base game when ordering and grouping.
        // PS5 param.json has no CATEGORY. The CNT header content type (ctype at +0x74) separates
        // package kinds: 0x20 = base game, 0x21 = add-on / DLC (confirmed on real files).
        // Fallback when ctype is unavailable: add-on packages lack the launch fields that base
        // games carry (applicationDrmType, intentType). PS5 update packages have not been seen
        // yet, so Update detection is not guessed (see PKG_KIND in the debug log).
        val ps5NonBase = platform == "PS5" && json != null && (ctype == 0x21L ||
            (ctype != 0x20L && fields["applicationDrmType"] == null && fields["intentType"] == null))
        // PS5 contentVersion is the game version including updates; its middle number (the
        // "002" in 01.002.000) is 0 for a plain base package and counts the updates included.
        val ps5Merged = platform == "PS5" && json != null && !ps5NonBase && ctype == 0x20L &&
            (version.split('.').getOrNull(1)?.toIntOrNull() ?: 0) > 0
        val kind = when {
            ps5NonBase -> "DLC"
            ps5Merged -> "Game+Update"
            category.startsWith("gp", true) -> "Update"
            patch && category.startsWith("gd", true) -> "Game+Update"
            patch -> "Update"
            category.startsWith("ac", true) || category.equals("addcont", true) -> "DLC"
            else -> "Game"
        }
        logDebug("PKG_KIND titleId=$titleId category=\"$category\" patchEntries=${if (patchIds.isEmpty()) "none" else patchIds.joinToString("+")} sizeBytes=$fileLen ctype=0x${ctype.toString(16)} entryIds=${allIds.joinToString(",")} result=$kind")
        logDebug("PKG_PARSER_TOTAL_DONE elapsedMs=${(System.nanoTime()-parserStarted)/1_000_000}")
        return Meta(platform, title, titleId, contentId, "Unknown", version, kind)
    }

    private fun parseSfo(b:ByteArray):Map<String,String> {
        if(b.size<20 || String(b,0,4,Charsets.US_ASCII)!="\u0000PSF") return emptyMap(); val bb=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN); val ks=bb.getInt(8); val ds=bb.getInt(12); val count=bb.getInt(16); if(count !in 0..2000 || ks !in 20..b.size || ds !in 20..b.size) return emptyMap(); val out=mutableMapOf<String,String>()
        for(i in 0 until count){val p=20+i*16;if(p+16>b.size)break;val ko=bb.getShort(p).toInt() and 65535;val fmt=bb.getShort(p+2).toInt() and 65535;val len=bb.getInt(p+4);val off=bb.getInt(p+12);if(len<0||len>1024*1024||ks+ko !in b.indices||ds+off<0||ds+off+len>b.size)continue;val key=readCString(b,ks+ko,b.size);val value=if(fmt==0x0404&&len>=4)ByteBuffer.wrap(b,ds+off,4).order(ByteOrder.LITTLE_ENDIAN).int.toString() else readCString(b,ds+off,ds+off+len);out[key]=value};return out
    }
    private fun parseJson(b:ByteArray):Map<String,String> = try {
        val root = JSONObject(String(b, Charsets.UTF_8))
        val out = mutableMapOf<String,String>()
        fun walk(value: Any?) {
            when (value) {
                is JSONObject -> {
                    val keys = value.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val child = value.opt(key)
                        if (child is String && child.isNotBlank()) {
                            if (!out.containsKey(key)) out[key] = child
                        } else walk(child)
                    }
                }
                is JSONArray -> for (i in 0 until value.length()) walk(value.opt(i))
            }
        }
        walk(root)
        fun first(vararg names: String): String = names.firstNotNullOfOrNull { name ->
            out.entries.firstOrNull { it.key.equals(name, true) }?.value
        }.orEmpty()
        // PS5 param.json keeps names under localizedParameters.<lang>.titleName; prefer English.
        val localized = root.optJSONObject("localizedParameters")
        val preferredTitle = localized?.let { loc ->
            val langs = loc.keys().asSequence().filter { loc.optJSONObject(it) != null }.toList()
            val order = listOf("en-US", "en-GB") + langs.filter { it.startsWith("en", true) } +
                listOfNotNull(loc.optString("defaultLanguage").takeIf { it.isNotBlank() }) + langs
            order.firstNotNullOfOrNull { l -> loc.optJSONObject(l)?.optString("titleName")?.takeIf { it.isNotBlank() } }
        }.orEmpty()
        val title = preferredTitle.ifBlank { first("title", "titleName", "localizedTitle", "TITLE") }
        val version = first("contentVersion", "version", "APP_VER", "masterVersion")
        val category = first("category", "applicationCategoryType", "CATEGORY")
        if (title.isNotBlank()) out["TITLE"] = title
        if (version.isNotBlank()) out["APP_VER"] = version
        if (category.isNotBlank()) out["CATEGORY"] = category
        out
    } catch(_:Exception) { emptyMap() }
    private fun readCString(b:ByteArray,start:Int,end:Int):String { var e=start;while(e<end&&b[e].toInt()!=0)e++;return String(b,start,e-start,Charsets.UTF_8).trim() }
}
