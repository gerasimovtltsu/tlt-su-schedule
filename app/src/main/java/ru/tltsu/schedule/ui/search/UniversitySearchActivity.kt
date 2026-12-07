package ru.tltsu.schedule.ui.search

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import android.text.TextWatcher
import android.text.Editable
import ru.tltsu.schedule.data.remote.DirectoryApi
import ru.tltsu.schedule.data.remote.DirectoryEntry
import ru.tltsu.schedule.data.remote.ScheduleApi
import ru.tltsu.schedule.data.remote.ScheduleParser
import ru.tltsu.schedule.domain.model.Lesson
import ru.tltsu.schedule.ui.AppPalette
import ru.tltsu.schedule.ui.InterfaceSize
import ru.tltsu.schedule.util.today
import ru.tltsu.schedule.util.week
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.Executors

class UniversitySearchActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var generation = 0
    private var directory = emptyList<DirectoryEntry>()
    private var category = "teacher"
    private var query = ""
    private var selected: DirectoryEntry? = null
    private var date = today()
    private var allWeek = false
    private var directoryLoading = false
    private var directoryError = false
    private var scheduleLoading = false
    private var scheduleError = false
    private var lessons = emptyList<Lesson>()
    private var department = ""
    private var scheduleTask: java.util.concurrent.Future<*>? = null
    private val detailsWorker = Executors.newSingleThreadExecutor()
    private var detailsTask: java.util.concurrent.Future<*>? = null
    private var entryGeneration = 0
    private var viewport: ScrollView? = null
    private val weekCache = object : LinkedHashMap<Triple<String,Int,LocalDate>, List<Lesson>>(8,0.75f,true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Triple<String,Int,LocalDate>,List<Lesson>>?): Boolean = size > 12
    }
    private lateinit var root: LinearLayout
    private lateinit var list: ListView
    private lateinit var status: TextView
    private lateinit var palette: AppPalette
    override fun attachBaseContext(base: Context) { super.attachBaseContext(InterfaceSize.wrap(base)) }
    override fun onCreate(savedInstanceState: Bundle?) {
        palette = AppPalette.current(this)
        setTheme(palette.style)
        super.onCreate(savedInstanceState)
        palette.applyWindow(this)
        category = savedInstanceState?.getString("category") ?: "teacher"
        query = savedInstanceState?.getString("query").orEmpty()
        searchScreen()
        loadDirectory(false)
    }
    override fun onSaveInstanceState(out: Bundle) {
        out.putString("category",category); out.putString("query",query)
        super.onSaveInstanceState(out)
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun text(value: String, size: Float = 16f, color: Int = palette.text) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); setPadding(dp(6),dp(6),dp(6),dp(6))
    }
    private fun button(value: String, action: () -> Unit) = Button(this).apply {
        text = value; isAllCaps = false; setTextColor(palette.accent); setOnClickListener { action() }
    }
    private fun initRoot(title: String, back: () -> Unit) {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.bg)
            setPadding(dp(12),dp(8),dp(12),dp(8))
            setOnApplyWindowInsetsListener { v, insets ->
                @Suppress("DEPRECATION")
                v.setPadding(dp(12),dp(8)+insets.systemWindowInsetTop,dp(12),dp(8)+insets.systemWindowInsetBottom)
                insets
            }
        }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(button("‹",back))
        header.addView(text(title,20f),LinearLayout.LayoutParams(0,-2,1f))
        root.addView(header)
        setContentView(root)
    }
    private fun searchScreen() {
        selected = null
        entryGeneration++
        scheduleTask?.cancel(true)
        detailsTask?.cancel(true)
        viewport = null
        initRoot("Поиск по ТГУ") { finish() }
        val tabs = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        for ((key,name) in listOf("teacher" to "Преподаватели","classroom" to "Аудитории","group" to "Группы")) {
            val item = RadioButton(this).apply {
                id = View.generateViewId()
                text = name; textSize = 12f; tag = key; setTextColor(palette.text)
                buttonTintList = android.content.res.ColorStateList.valueOf(palette.accent)
            }
            tabs.addView(item,RadioGroup.LayoutParams(0,-2,1f))
            if (key == category) tabs.check(item.id)
        }
        root.addView(tabs)
        val input = EditText(this).apply {
            setSingleLine(true); setTextColor(palette.text); setHintTextColor(palette.muted)
            hint = "Фамилия, аудитория или группа"; setText(query)
        }
        root.addView(input)
        status = text("",13f,palette.muted)
        root.addView(status)
        root.addView(button("Обновить справочник") { loadDirectory(true) })
        list = ListView(this).apply { dividerHeight = dp(1) }
        root.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        tabs.setOnCheckedChangeListener { g,id ->
            category = g.findViewById<RadioButton>(id)?.tag as? String ?: "teacher"
            renderResults()
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?,start:Int,count:Int,after:Int) {}
            override fun onTextChanged(s: CharSequence?,start:Int,before:Int,count:Int) { query = s.toString(); renderResults() }
            override fun afterTextChanged(s: Editable?) {}
        })
        renderResults()
    }
    private fun normalized(s: String) = s.lowercase(Locale.ROOT).replace('ё','е').trim()
    private fun renderResults() {
        if (selected != null || !::list.isInitialized) return
        val tokens = normalized(query).split(Regex("\\s+")).filter { it.isNotBlank() }
        val results = directory.filter { it.type == category && tokens.all { t -> normalized(it.name).contains(t) } }
        status.text = when {
            directoryLoading -> "Загрузка справочника… · найдено: " + results.size
            directoryError -> "Нет связи · сохранено результатов: " + results.size
            else -> "Найдено: " + results.size
        }
        list.adapter = object : ArrayAdapter<DirectoryEntry>(this,android.R.layout.simple_list_item_1,results) {
            override fun getView(position:Int,convertView:View?,parent:android.view.ViewGroup):View {
                val row = super.getView(position,convertView,parent) as TextView
                row.text = getItem(position)?.name.orEmpty()
                row.setTextColor(palette.text)
                row.setPadding(dp(12),dp(14),dp(12),dp(14))
                return row
            }
        }
        list.setOnItemClickListener { _,_,position,_ -> openEntry(results[position]) }
    }
    private fun loadDirectory(force: Boolean) {
        if (directoryLoading) return
        directoryLoading = true; directoryError = false; renderResults()
        worker.execute {
            val old = DirectoryApi.cached(applicationContext)
            main.post { if (!isDestroyed && !isFinishing && old.isNotEmpty()) { directory = old; renderResults() } }
            val result = runCatching { DirectoryApi.load(applicationContext,force) }
            main.post {
                if (isDestroyed || isFinishing) return@post
                directoryLoading = false; directoryError = result.isFailure
                result.getOrNull()?.let { directory = it }
                renderResults()
            }
        }
    }
    private fun openEntry(entry: DirectoryEntry) {
        selected = entry
        date = today(); allWeek = false; department = ""; lessons = emptyList()
        val detailToken = ++entryGeneration
        detailsTask?.cancel(true)
        detailsTask = detailsWorker.submit {
            val value = runCatching { DirectoryApi.entryDetails(entry) }.getOrDefault("")
            main.post {
                if (!isDestroyed && !isFinishing && detailToken == entryGeneration && selected == entry) {
                    department = value
                    scheduleScreen()
                }
            }
        }
        loadSchedule()
    }
    private fun loadSchedule(force: Boolean = false) {
        val entry = selected ?: return
        val token = ++generation
        val monday = week(date)
        val key = Triple(entry.type, entry.id, monday)
        scheduleTask?.cancel(true)
        val saved = weekCache[key]
        scheduleLoading = saved == null || force
        scheduleError = false
        lessons = saved.orEmpty()
        scheduleScreen()
        if (saved != null && !force) return
        scheduleTask = worker.submit {
            val result = runCatching {
                ScheduleParser.parse(ScheduleApi.loadByType(entry.type,entry.id,monday))
            }
            main.post {
                if (isDestroyed || isFinishing || token != generation || selected != entry) return@post
                scheduleLoading = false; scheduleError = result.isFailure
                result.getOrNull()?.let { weekCache[key] = it; lessons = it }
                scheduleScreen()
            }
        }
    }
    private fun scheduleScreen() {
        val entry = selected ?: return
        initRoot(entry.name) { generation++; searchScreen() }
        if (department.isNotBlank()) root.addView(text(department,13f,palette.muted))
        root.addView(text("Просмотр · личный профиль не изменён",12f,palette.muted))
        val monday = week(date)
        val nav = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        nav.addView(button("‹") { date = date.minusWeeks(1); loadSchedule() })
        nav.addView(text(monday.toString()+" — "+monday.plusDays(6),13f).apply { gravity = Gravity.CENTER },LinearLayout.LayoutParams(0,-2,1f))
        nav.addView(button("›") { date = date.plusWeeks(1); loadSchedule() })
        root.addView(nav)
        val days = LinearLayout(this)
        for (i in 0..6) {
            val d = monday.plusDays(i.toLong())
            days.addView(text(d.dayOfMonth.toString(),14f,if (!allWeek && d == date) palette.onSelected else palette.accent).apply {
                gravity = Gravity.CENTER
                if (!allWeek && d == date) setBackgroundColor(palette.selected)
                minHeight = dp(44)
                setOnClickListener { date = d; allWeek = false; scheduleScreen() }
            },LinearLayout.LayoutParams(0,-2,1f))
        }
        root.addView(days)
        val modes = LinearLayout(this)
        modes.addView(button("Сегодня") { val changed = week(date)!=week(today()); date=today(); allWeek=false; if(changed) loadSchedule() else scheduleScreen() },LinearLayout.LayoutParams(0,-2,1f))
        modes.addView(button("Неделя") { allWeek = true; scheduleScreen() },LinearLayout.LayoutParams(0,-2,1f))
        modes.addView(button("Обновить") { loadSchedule(true) },LinearLayout.LayoutParams(0,-2,1f))
        root.addView(modes)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(content); isFillViewport = true }
        viewport = scroll
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        if (scheduleLoading) { content.addView(text("Загрузка расписания…")); return }
        if (scheduleError) { content.addView(text("Не удалось загрузить расписание")); content.addView(button("Повторить") { loadSchedule() }); return }
        val dates = if (allWeek) (0..6).map { monday.plusDays(it.toLong()) } else listOf(date)
        for (d in dates) {
            content.addView(text(d.toString(),16f,palette.accent))
            val daily = lessons.filter { it.date == d }
            if (daily.isEmpty()) content.addView(text(if (entry.type == "classroom") "По расписанию занятий нет" else "Занятий нет",14f,palette.muted))
            for (l in daily) {
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10),dp(8),dp(10),dp(8))
                    background = GradientDrawable().apply { setColor(palette.surface); cornerRadius = dp(palette.radius).toFloat() }
                    addView(text((if (l.number > 0) l.number.toString()+"-я пара · " else "")+l.time(),13f,palette.muted))
                    if (entry.type == "classroom" && l.begins() <= System.currentTimeMillis() && l.ends() > System.currentTimeMillis()) addView(text("ИДЁТ ЗАНЯТИЕ",12f,palette.accent))
                    addView(text(l.name))
                    addView(text(listOf(l.room,l.type,l.groups,l.teacherName,l.note).filter { it.isNotBlank() }.joinToString(" · "),13f,palette.muted))
                }
                content.addView(card,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(8) })
            }
        }
    }
    @Deprecated("Legacy back navigation")
    override fun onBackPressed() {
        if (selected != null) { generation++; searchScreen() } else super.onBackPressed()
    }
    override fun onDestroy() { generation++; entryGeneration++; scheduleTask?.cancel(true); detailsTask?.cancel(true); worker.shutdownNow(); detailsWorker.shutdownNow(); main.removeCallbacksAndMessages(null); super.onDestroy() }
}
