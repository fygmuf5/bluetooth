package com.mcu.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PointF
import android.net.Uri
import android.os.*
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@SuppressLint("MissingPermission")
class TeacherControlsFragment : Fragment() {

    companion object {
        val DAYS_OF_WEEK = listOf("週一", "週二", "週三", "週四", "週五", "週六", "週日")
        val PERIOD_LIST = listOf("01", "02", "03", "04", "20", "05", "06", "07", "08", "09", "40", "50", "60", "70")
    }

    private val SERVICE_UUID: UUID = UUID.fromString("00001111-0000-1000-8000-00805F9B34FB")

    private val bluetoothAdapter: BluetoothAdapter? get() = (context?.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private val bleScanner: BluetoothLeScanner? get() = bluetoothAdapter?.bluetoothLeScanner

    // --- 畫面一：選擇課程表格 (登入後首頁，水平星期分頁 + 垂直課程時間軸) ---
    private lateinit var layoutCourseSelection: View
    private lateinit var tabsWeekDays: TabLayout
    private lateinit var rvCourseTimeline: RecyclerView
    private lateinit var btnDeleteCourse: Button
    private lateinit var btnImportCsv: Button
    private lateinit var tvScheduleTitle: TextView
    private lateinit var tvTimelineSelectionStatus: TextView
    private lateinit var btnEnterAttendanceFromTimeline: Button
    private lateinit var cardTimelineActionBar: View

    private var currentSelectedDay = "週一"
    private val selectedPeriodSlots = mutableSetOf<String>()

    // --- 畫面二：課程點名與管理功能介面 ---
    private lateinit var layoutCourseDetail: View
    private lateinit var btnBackToSchedule: Button
    private lateinit var tvSelectedCourseTitle: TextView
    private lateinit var tvTeacherStatus: TextView
    private lateinit var btnAttendanceToggle: Button
    private lateinit var tvAttendanceSummary: TextView
    private lateinit var teacherTabs: TabLayout

    // Tab 1: 即時列表
    private lateinit var layoutRealtimeList: View
    private lateinit var devicesListView: ListView
    private lateinit var receivedBroadcastsAdapter: ArrayAdapter<String>

    // Tab 2: 學生名單
    private lateinit var layoutStudentGridContainer: View
    private lateinit var etStudentSearch: EditText
    private lateinit var btnSelectAll: Button
    private lateinit var rvStudentGrid: RecyclerView

    // Tab 3: 教室熱力圖
    private lateinit var layoutHeatmapContainer: View
    private lateinit var tvHeatmapStatus: TextView
    private lateinit var tvHeatmapStudentCount: TextView
    private lateinit var heatmapView: HeatmapView

    // --- 資料結構 ---
    data class StudentStatus(val id: String, val name: String = "", var isPresent: Boolean = false) {
        constructor(id: String, isPresent: Boolean) : this(id, "", isPresent)
    }

    private val currentScheduleList = mutableListOf<ScheduleItem>()
    private var selectedCourse: ScheduleItem? = null

    // 課程自訂學生名單：課程名稱 -> List<StudentStatus>
    private val courseStudentsMap = mutableMapOf<String, MutableList<StudentStatus>>()

    // 各課程紀錄隔離：課程名稱 -> (設備地址 -> Pair(學號, 時間))
    private val courseRecordsMap = mutableMapOf<String, MutableMap<String, Pair<String, String>>>()
    // 即時列表紀錄：學號 -> 設備地址 (以學號為唯一 Key，確保同個學生只出現一次紀錄)
    private val attendanceResults = mutableMapOf<String, String>()
    private val attendanceRecords = mutableMapOf<String, Pair<String, String>>()
    // 即時列表顯示快取：學號或識別 Key -> 顯示字串 (包含成功與失敗狀態，保留最新時間)
    private val realtimeDisplayMap = linkedMapOf<String, String>()

    private val allStudentsList = mutableListOf<StudentStatus>()
    private val filteredStudentsList = mutableListOf<StudentStatus>()

    private var currentXorKey: String? = null
    private var otpVerifyList: Map<String, String>? = null
    private var isScanning = false
    private var currentSessionId: String = ""
    // 記錄已觸發補抓 OTP 的學號與時間戳，避免短時間內對同一個學號頻繁請求後端
    private val refetchTimestampMap = ConcurrentHashMap<String, Long>()
    private val isFetchingVerifyList = AtomicBoolean(false)

    // 熱力圖輪詢
    private val studentLocations = mutableMapOf<String, PointF>()
    private var fullStudentRoster = setOf<String>()
    private var isHeatmapLoopRunning = false
    private val heatmapHandler = Handler(Looper.getMainLooper())
    private val heatmapRunnable = object : Runnable {
        override fun run() {
            if (isHeatmapLoopRunning && isAdded) {
                fetchLocationsFromServer()
                heatmapHandler.postDelayed(this, 2000)
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    private val pickScheduleLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                handleImport(uri)
            }
        }
    }

    private val requestPermissionsLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { perms ->
        if (perms.values.all { it }) startSecureSessionLoop()
        else Toast.makeText(requireContext(), "請授權藍牙與定位權限以開始點名", Toast.LENGTH_SHORT).show()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        val view = inflater.inflate(R.layout.fragment_teacher_controls, container, false)
        initializeViews(view)
        setupListeners()
        showCourseSelectionScreen()
        syncWithServerOnStart()
        return view
    }

    private fun initializeViews(view: View) {
        // 畫面一
        layoutCourseSelection = view.findViewById(R.id.layout_course_selection)
        tabsWeekDays = view.findViewById(R.id.tabs_week_days)
        rvCourseTimeline = view.findViewById(R.id.rv_course_timeline)
        btnDeleteCourse = view.findViewById(R.id.btn_delete_course)
        btnImportCsv = view.findViewById(R.id.btn_import_csv)
        tvScheduleTitle = view.findViewById(R.id.tv_schedule_title)
        tvTimelineSelectionStatus = view.findViewById(R.id.tv_timeline_selection_status)
        btnEnterAttendanceFromTimeline = view.findViewById(R.id.btn_enter_attendance_from_timeline)
        cardTimelineActionBar = view.findViewById(R.id.card_timeline_action_bar)

        // 畫面二
        layoutCourseDetail = view.findViewById(R.id.layout_course_detail)
        btnBackToSchedule = view.findViewById(R.id.btn_back_to_schedule)
        tvSelectedCourseTitle = view.findViewById(R.id.tv_selected_course_title)
        tvTeacherStatus = view.findViewById(R.id.tv_teacher_status)
        btnAttendanceToggle = view.findViewById(R.id.btn_attendance_toggle)
        tvAttendanceSummary = view.findViewById(R.id.tv_attendance_summary)
        teacherTabs = view.findViewById(R.id.teacher_tabs)

        // Tab 1
        layoutRealtimeList = view.findViewById(R.id.layout_realtime_list)
        devicesListView = view.findViewById(R.id.devices_listview)
        receivedBroadcastsAdapter = ArrayAdapter(requireContext(), android.R.layout.simple_list_item_1)
        devicesListView.adapter = receivedBroadcastsAdapter

        // Tab 2
        layoutStudentGridContainer = view.findViewById(R.id.layout_student_grid_container)
        etStudentSearch = view.findViewById(R.id.et_student_search)
        btnSelectAll = view.findViewById(R.id.btn_select_all)
        rvStudentGrid = view.findViewById(R.id.rv_student_grid)

        // Tab 3
        layoutHeatmapContainer = view.findViewById(R.id.layout_heatmap_container)
        tvHeatmapStatus = view.findViewById(R.id.tv_heatmap_status)
        tvHeatmapStudentCount = view.findViewById(R.id.tv_heatmap_student_count)
        heatmapView = view.findViewById(R.id.heatmap_view)
    }

    private fun loadDefaultSchedule() {
        if (currentScheduleList.isNotEmpty()) return
        currentScheduleList.add(ScheduleItem("週二 05-07", "人工智慧", "F609"))
        currentScheduleList.add(ScheduleItem("週三 02-04", "計算機概論", "S210"))
        currentScheduleList.add(ScheduleItem("週四 02-04", "模型 (英)", "S401"))
        currentScheduleList.add(ScheduleItem("週四 20", "班會", "S401"))
        currentScheduleList.add(ScheduleItem("週四 05-07", "計算機概論", "EE502"))
        currentScheduleList.add(ScheduleItem("週五 06-08", "電資探索", "S105"))
    }

    /**
     * 畫面一：顯示星期分頁與垂直課程時間軸 (登入後首頁)
     */
    private fun showCourseSelectionScreen() {
        stopHeatmapSyncLoop()
        selectedCourse = null

        layoutCourseSelection.visibility = View.VISIBLE
        layoutCourseDetail.visibility = View.GONE

        setupWeekTabs()
        updateTimelineForDay(currentSelectedDay)
        updateSelectionActionBar()
    }

    /**
     * 畫面二：點選特定課程後進入功能介面
     */
    private fun enterCourse(course: ScheduleItem) {
        selectedCourse = course

        layoutCourseSelection.visibility = View.GONE
        layoutCourseDetail.visibility = View.VISIBLE

        val locationStr = if (course.location.isNotEmpty()) " (${course.location})" else ""
        tvSelectedCourseTitle.text = "${course.courseName}$locationStr - ${course.period}"

        loadStudentsForCourse(course.courseName)

        rvStudentGrid.layoutManager = GridLayoutManager(requireContext(), 3)
        rvStudentGrid.adapter = StudentGridAdapter(filteredStudentsList)

        // 重置為預設第 1 個 Tab (即時列表)
        teacherTabs.getTabAt(0)?.select()
        layoutRealtimeList.visibility = View.VISIBLE
        layoutStudentGridContainer.visibility = View.GONE
        layoutHeatmapContainer.visibility = View.GONE

        // 切換課程時同步該課程已簽到的名單至即時列表 (以學號為唯一 Key)
        attendanceResults.clear()
        realtimeDisplayMap.clear()
        courseRecordsMap[course.courseName]?.values?.forEach { (studentId, time) ->
            attendanceResults[studentId] = course.courseName
            val displayTime = if (time.isNotEmpty() && time != "Manual") " ($time)" else ""
            val studentName = allStudentsList.find { it.id == studentId }?.name ?: ""
            val nameDisplay = if (studentName.isNotEmpty()) "$studentName ($studentId)" else studentId
            realtimeDisplayMap[studentId] = "[$nameDisplay] ✅ 點名成功$displayTime"
        }

        updateAttendanceSummary()
        updateListView()

        if (isScanning) {
            btnAttendanceToggle.text = "停止並回傳"
            btnAttendanceToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F44336"))
        } else {
            btnAttendanceToggle.text = "開始點名"
            btnAttendanceToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#4CAF50"))
        }
    }

    private fun loadStudentsForCourse(courseName: String) {
        allStudentsList.clear()
        val customStudents = courseStudentsMap[courseName]
        val currentCourseRecords = courseRecordsMap[courseName] ?: emptyMap()

        if (!customStudents.isNullOrEmpty()) {
            CourseScheduleParser.normalizeRosterIds(
                customStudents,
                getId = { it.id },
                withId = { s, normId -> s.copy(id = normId) }
            ).forEach { s ->
                val isChecked = currentCourseRecords.values.any { it.first == s.id }
                allStudentsList.add(StudentStatus(s.id, s.name, isChecked))
            }
        } else {
            val baseList = otpVerifyList?.keys?.toList() ?: listOf("12360615", "12360596", "12360651", "12360305", "12363033")
            baseList.forEach { id ->
                val isChecked = currentCourseRecords.values.any { it.first == id }
                allStudentsList.add(StudentStatus(id, "", isChecked))
            }
        }
        allStudentsList.sortWith { a, b -> CourseScheduleParser.compareStudentIds(a.id, b.id) }
        filterStudents(etStudentSearch.text.toString())
    }

    private fun setupListeners() {
        btnDeleteCourse.setOnClickListener {
            if (selectedPeriodSlots.isEmpty()) {
                Toast.makeText(requireContext(), "請先在課表選取欲刪除的課程時段", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            AlertDialog.Builder(requireContext())
                .setTitle("刪除課程")
                .setMessage("確定要刪除所選取的課程?")
                .setPositiveButton("確認") { _, _ ->
                    val toRemove = currentScheduleList.filter { item ->
                        val (itemDay, itemPeriods) = parseScheduleItemPeriods(item.period)
                        itemDay == currentSelectedDay && itemPeriods.any { selectedPeriodSlots.contains(it) }
                    }

                    if (toRemove.isNotEmpty()) {
                        currentScheduleList.removeAll(toRemove)

                        toRemove.forEach { removedItem ->
                            val stillExists = currentScheduleList.any { it.courseName == removedItem.courseName }
                            if (!stillExists) {
                                courseStudentsMap.remove(removedItem.courseName)
                                courseRecordsMap.remove(removedItem.courseName)
                            }
                        }

                        // 同步儲存至本機快取與伺服器
                        saveScheduleToLocal()
                        syncScheduleToServer()
                        Toast.makeText(requireContext(), "已成功刪除課程", Toast.LENGTH_SHORT).show()
                    }

                    // 清除選取並重整課表 (刪除後的課程就變成空白課程，原為空白課程就不變)
                    selectedPeriodSlots.clear()
                    updateTimelineForDay(currentSelectedDay)
                    updateSelectionActionBar()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        btnImportCsv.setOnClickListener {
            if (selectedPeriodSlots.isEmpty()) {
                AlertDialog.Builder(requireContext())
                    .setTitle("尚未選取時段")
                    .setMessage("請先在下方課表點選欲排課的時間方格（可多選），再點擊匯入課程。")
                    .setPositiveButton("確定", null)
                    .show()
                return@setOnClickListener
            }
            val sorted = selectedPeriodSlots.sortedBy { PERIOD_LIST.indexOf(it) }
            val periodDesc = if (sorted.size == 1) sorted.first() else "${sorted.first()}-${sorted.last()}"
            openFilePicker("匯入 [${currentSelectedDay} $periodDesc] 課程檔案 (CSV 或 XLSX)")
        }

        btnEnterAttendanceFromTimeline.setOnClickListener {
            if (selectedPeriodSlots.isEmpty()) {
                Toast.makeText(requireContext(), "請先選取要進入點名的課程時段", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            // 檢查選取的方格中是否有任何一個是空白課程
            val coursesInSelected = selectedPeriodSlots.map { slot ->
                findCourseForSlot(currentSelectedDay, slot)
            }

            if (coursesInSelected.any { it == null }) {
                Toast.makeText(requireContext(), "選取包含空白課程，需先匯入課程！", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            // 所有選取時段皆已有課程，進入點名介面
            val targetCourse = coursesInSelected.filterNotNull().first()
            enterCourse(targetCourse)
        }

        btnBackToSchedule.setOnClickListener {
            if (isScanning) {
                AlertDialog.Builder(requireContext())
                    .setTitle("點名進行中")
                    .setMessage("目前點名正在進行中，返回課表將會停止點名並同步結果，是否確定返回？")
                    .setPositiveButton("停止並返回") { _, _ ->
                        stopAttendanceAndUpload()
                        showCourseSelectionScreen()
                    }
                    .setNegativeButton("繼續點名", null)
                    .show()
            } else {
                showCourseSelectionScreen()
            }
        }

        btnAttendanceToggle.setOnClickListener {
            if (!isScanning) checkAndRequestPermissions()
            else stopAttendanceAndUpload()
        }

        btnSelectAll.setOnClickListener {
            val targetStatus = !allStudentsList.all { it.isPresent }
            val timeNow = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            allStudentsList.forEach { student ->
                student.isPresent = targetStatus
                selectedCourse?.courseName?.let { course ->
                    val map = courseRecordsMap.getOrPut(course) { mutableMapOf() }
                    val manualKey = "Manual_${student.id}"
                    if (targetStatus) map[manualKey] = Pair(student.id, timeNow)
                    else map.remove(manualKey)
                }
            }
            rvStudentGrid.adapter?.notifyDataSetChanged()
            updateAttendanceSummary()
        }

        etStudentSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                filterStudents(s.toString())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        teacherTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                when (tab?.position) {
                    0 -> {
                        layoutRealtimeList.visibility = View.VISIBLE
                        layoutStudentGridContainer.visibility = View.GONE
                        layoutHeatmapContainer.visibility = View.GONE
                        stopHeatmapSyncLoop()
                    }
                    1 -> {
                        layoutRealtimeList.visibility = View.GONE
                        layoutStudentGridContainer.visibility = View.VISIBLE
                        layoutHeatmapContainer.visibility = View.GONE
                        stopHeatmapSyncLoop()
                        filterStudents(etStudentSearch.text.toString())
                    }
                    2 -> {
                        layoutRealtimeList.visibility = View.GONE
                        layoutStudentGridContainer.visibility = View.GONE
                        layoutHeatmapContainer.visibility = View.VISIBLE
                        startHeatmapSyncLoop()
                    }
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })
    }

    // --- 熱力圖相關邏輯 ---
    private fun startHeatmapSyncLoop() {
        if (isHeatmapLoopRunning) return
        isHeatmapLoopRunning = true

        val email = activity?.intent?.getStringExtra("EXTRA_EMAIL") ?: "teacher@example.com"
        NetworkManager.getVerifyList(email) { list, sessionId ->
            if (list != null) {
                fullStudentRoster = list.keys
            }
            if (currentSessionId.isEmpty() && !sessionId.isNullOrEmpty()) {
                currentSessionId = sessionId
            }
            heatmapHandler.post(heatmapRunnable)
        }
    }

    private fun stopHeatmapSyncLoop() {
        isHeatmapLoopRunning = false
        heatmapHandler.removeCallbacks(heatmapRunnable)
    }

    private fun fetchLocationsFromServer() {
        if (!isAdded) return

        if (currentSessionId.isEmpty()) {
            tvHeatmapStudentCount.text = "等待伺服器點名 Session 啟動中..."
            return
        }

        val email = activity?.intent?.getStringExtra("EXTRA_EMAIL") ?: "teacher@example.com"
        val password = requireContext().getSharedPreferences("AttendanceApp", Context.MODE_PRIVATE)
            .getString("saved_password", "teacher123") ?: "teacher123"
        val sessionId = currentSessionId

        NetworkManager.getStudentCoordinates(email, password, sessionId) { response ->
            if (response != null && isAdded) {
                val coordsObj = response.optJSONObject("coords")
                studentLocations.clear()

                val receivedIds = mutableSetOf<String>()
                if (coordsObj != null) {
                    val keys = coordsObj.keys()
                    while (keys.hasNext()) {
                        val studentId = keys.next()
                        val coordData = coordsObj.optJSONObject(studentId)
                        if (coordData != null) {
                            val x = coordData.optDouble("x", 0.0).toFloat()
                            val y = coordData.optDouble("y", 0.0).toFloat()
                            studentLocations[studentId] = PointF(x, y)
                            receivedIds.add(studentId)
                        }
                    }
                }

                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    heatmapView.updateStudentLocations(studentLocations)
                    val updatedAt = response.optString("updated_at", "未知")
                    val activeCount = receivedIds.size
                    val rosterSize = fullStudentRoster.size
                    tvHeatmapStudentCount.text = if (rosterSize > 0) {
                        "即時定位 - 已定位: $activeCount 人 / 應到: $rosterSize 人 (更新: $updatedAt)"
                    } else {
                        "即時定位 - 已定位: $activeCount 人 (更新: $updatedAt)"
                    }
                }
            } else {
                Log.e("TeacherControlsFragment", "熱力圖座標抓取失敗")
            }
        }
    }

    private fun openFilePicker(title: String) {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "text/csv",
                    "text/comma-separated-values",
                    "text/plain",
                    "application/vnd.ms-excel",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/csv",
                    "application/octet-stream"
                )
            )
        }
        pickScheduleLauncher.launch(Intent.createChooser(intent, title))
    }

    private fun handleImport(uri: Uri) {
        try {
            val fileName = CourseScheduleParser.getFileName(requireContext(), uri)
            val extractedName = CourseScheduleParser.extractCourseNameFromFileName(fileName)
                .ifBlank { fileName.substringBeforeLast(".").trim() }
                .ifBlank { "未命名課程" }

            val (courseName, location) = CourseScheduleParser.extractCourseAndLocation(extractedName)

            val rows = CourseScheduleParser.parseRawRows(requireContext(), uri)
            val students = CourseScheduleParser.parseStudentRosterRows(rows)

            if (students.isEmpty()) {
                Toast.makeText(requireContext(), "檔案內未讀取到有效的學生名單資料，請確認檔案格式", Toast.LENGTH_LONG).show()
                return
            }

            // 根據當前選取之時段格式化 Period
            val targetPeriod = if (selectedPeriodSlots.isNotEmpty()) {
                val sorted = selectedPeriodSlots.sortedBy { PERIOD_LIST.indexOf(it) }
                val periodDesc = if (sorted.size == 1) sorted.first() else "${sorted.first()}-${sorted.last()}"
                "${currentSelectedDay} $periodDesc"
            } else {
                "${currentSelectedDay} 未指定時段"
            }

            // 移除同日同選取時段上的舊項目 (避免覆蓋重疊衝突)
            if (selectedPeriodSlots.isNotEmpty()) {
                val toRemove = currentScheduleList.filter { item ->
                    val (itemDay, itemPeriods) = parseScheduleItemPeriods(item.period)
                    itemDay == currentSelectedDay && itemPeriods.any { selectedPeriodSlots.contains(it) }
                }
                currentScheduleList.removeAll(toRemove)
            }

            // 加入新課程
            val newCourse = ScheduleItem(targetPeriod, courseName, location)
            currentScheduleList.add(newCourse)

            val studentStatusList = students.map { StudentStatus(it.id, it.name) }
                .sortedWith { a, b -> CourseScheduleParser.compareStudentIds(a.id, b.id) }
            courseStudentsMap[courseName] = studentStatusList.toMutableList()

            // 1. 同步儲存至本機快取
            saveScheduleToLocal()

            // 2. 同步至伺服器
            syncScheduleToServer()

            // 3. 重新整理畫面
            selectedPeriodSlots.clear()
            updateTimelineForDay(currentSelectedDay)
            updateSelectionActionBar()

            Toast.makeText(requireContext(), "已成功為 [${targetPeriod}] 匯入課程 [${courseName}] (共 ${students.size} 位學生)", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(requireContext(), "匯入失敗: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun importSchedule(uri: Uri) = handleImport(uri)
    private fun parseScheduleCsv(uri: Uri) = handleImport(uri)

    @SuppressLint("NotifyDataSetChanged")
    private fun filterStudents(query: String) {
        filteredStudentsList.clear()
        if (query.isEmpty()) {
            filteredStudentsList.addAll(allStudentsList)
        } else {
            val lowerCaseQuery = query.lowercase()
            allStudentsList.filter { 
                it.id.lowercase().contains(lowerCaseQuery) || it.name.lowercase().contains(lowerCaseQuery)
            }.forEach { filteredStudentsList.add(it) }
        }
        val adapter = rvStudentGrid.adapter
        if (adapter is StudentGridAdapter) {
            adapter.notifyDataSetChanged()
        }
    }

    private fun updateAttendanceSummary() {
        val total = allStudentsList.size
        val present = allStudentsList.count { it.isPresent }
        val percent = if (total > 0) (present * 100 / total) else 0
        tvAttendanceSummary.text = "出席：$present / $total ($percent%)"
    }

    private fun checkAndRequestPermissions() {
        val required = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE
            )
        } else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

        val missing = required.filter {
            ContextCompat.checkSelfPermission(requireContext(), it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isEmpty()) {
            startSecureSessionLoop()
        } else {
            requestPermissionsLauncher.launch(missing.toTypedArray())
        }
    }

    private fun startSecureSessionLoop() {
        if (bluetoothAdapter == null || !bluetoothAdapter!!.isEnabled) {
            Toast.makeText(requireContext(), "請先開啟藍牙", Toast.LENGTH_SHORT).show()
            return
        }
        isScanning = true
        btnAttendanceToggle.text = "停止並回傳"
        btnAttendanceToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F44336"))
        currentSessionId = ""

        attendanceResults.clear()
        attendanceRecords.clear()
        realtimeDisplayMap.clear()
        refetchTimestampMap.clear()
        isFetchingVerifyList.set(false)
        selectedCourse?.courseName?.let { courseRecordsMap[it]?.clear() }

        allStudentsList.forEach { it.isPresent = false }
        filterStudents(etStudentSearch.text.toString())
        updateListView()
        updateAttendanceSummary()
        performSessionRefresh()

        // 兼容不同硬體晶片：同時提供 ServiceData 與 ServiceUuid 過濾器 (OR 關係)
        val filterData = ScanFilter.Builder().setServiceData(ParcelUuid(SERVICE_UUID), null).build()
        val filterUuid = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()

        bleScanner?.startScan(listOf(filterData, filterUuid), settings, scanCallback)
    }

    private fun performSessionRefresh() {
        val email = getTeacherEmail()
        val courseName = selectedCourse?.courseName ?: ""
        val currentStudentIds = allStudentsList.map { it.id.trim() }.filter { it.isNotEmpty() }
        tvTeacherStatus.text = "正在向伺服器取得點名金鑰與OTP名單..."
        NetworkManager.startAttendanceSession(email, courseName, currentStudentIds) { xorKey, sessionId ->
            activity?.runOnUiThread {
                if (!xorKey.isNullOrEmpty()) {
                    currentXorKey = xorKey
                    if (!sessionId.isNullOrEmpty()) {
                        currentSessionId = sessionId
                        Log.d("TeacherControlsFragment", "已接收伺服器端 session_id: $currentSessionId")
                    }
                    NetworkManager.getVerifyList(email) { list, verifySessionId ->
                        activity?.runOnUiThread {
                            otpVerifyList = list
                            if (currentSessionId.isEmpty() && !verifySessionId.isNullOrEmpty()) {
                                currentSessionId = verifySessionId
                                Log.d("TeacherControlsFragment", "從 OTP 名單接收伺服器端 session_id: $currentSessionId")
                            }
                            selectedCourse?.courseName?.let { loadStudentsForCourse(it) }
                            val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                            tvTeacherStatus.text = "✅ 點名進行中 ($timeStr 已取得密鑰與名單)"
                        }
                    }
                } else {
                    tvTeacherStatus.text = "❌ 取得密鑰失敗，請檢查網路連線"
                }
            }
        }
    }

    private fun stopAttendanceAndUpload() {
        isScanning = false
        currentXorKey = null
        otpVerifyList = null
        refetchTimestampMap.clear()
        isFetchingVerifyList.set(false)
        try { bleScanner?.stopScan(scanCallback) } catch (e: Exception) {}
        btnAttendanceToggle.text = "開始點名"
        btnAttendanceToggle.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#4CAF50"))
        tvTeacherStatus.text = "正在回傳點名結果..."

        val timeNow = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val courseName = selectedCourse?.courseName
        val uploadMap = if (courseName != null) {
            courseRecordsMap.getOrPut(courseName) { mutableMapOf() }
        } else {
            attendanceRecords
        }

        allStudentsList.filter { it.isPresent }.forEach { student ->
            if (uploadMap.values.none { it.first == student.id }) {
                uploadMap["Manual_${student.id}"] = Pair(student.id, timeNow)
            }
        }

        val email = getTeacherEmail()
        val ctx = context
        val password = ctx?.getSharedPreferences("AttendanceApp", Context.MODE_PRIVATE)
            ?.getString("saved_password", "teacher123") ?: "teacher123"
        val sessionToClear = currentSessionId
        if (currentSessionId.isNotEmpty()) {
            // 1. 清除熱力圖座標
            NetworkManager.clearCoordinates(email, password, sessionToClear) { _, _ -> }
            // 2. 🛡️ 通知伺服器銷毀 Session，避免金鑰殘留給其他老師
            NetworkManager.stopAttendanceSession(email, sessionToClear) { success ->
                Log.d("TeacherControls", "已通知伺服器結束 Session: $sessionToClear (成功: $success)")
            }
            currentSessionId = ""
        }

        if (uploadMap.isEmpty()) {
            tvTeacherStatus.text = "點名結束 (無紀錄)"
            return
        }

        val completedCount = AtomicInteger(0)
        val totalToUpload = uploadMap.size
        uploadMap.forEach { (address, pair) ->
            val courseId = currentSessionId.toIntOrNull() ?: sessionToClear.toIntOrNull() ?: 1
            NetworkManager.syncAttendance(pair.first, address, courseId) {
                if (completedCount.incrementAndGet() == totalToUpload) {
                    activity?.runOnUiThread {
                        tvTeacherStatus.text = "點名結束，已同步 $totalToUpload 位學生"
                        context?.let { safeCtx ->
                            Toast.makeText(safeCtx, "回傳完成", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val payload = result.scanRecord?.getServiceData(ParcelUuid(SERVICE_UUID)) ?: return
            val address = result.device.address
            val xorKey = currentXorKey ?: return

            val keyBytes = xorKey.toByteArray(Charset.forName("UTF-8"))
            if (keyBytes.isEmpty()) return // 防呆：避免金鑰為空時除以零崩潰

            val decryptedBytes = ByteArray(payload.size)
            for (i in payload.indices) {
                decryptedBytes[i] = (payload[i].toInt() xor keyBytes[i % keyBytes.size].toInt()).toByte()
            }
            val decryptedStr = String(decryptedBytes, Charset.forName("UTF-8"))

            val parts = decryptedStr.split("|")
            if (parts.size >= 2) {
                val studentId = parts[0].trim()
                val receivedOtp = parts[1].trim()

                // 核心去重：若該學號已經點名成功，則直接忽略後續重複廣播
                if (attendanceResults.containsKey(studentId)) {
                    return
                }

                // 尋找 OTP：同時比對完整 ID、去純數字 ID，與忽略大小寫
                val expectedOtp = otpVerifyList?.get(studentId)
                    ?: otpVerifyList?.get(studentId.substringBefore("@"))
                    ?: otpVerifyList?.entries?.find { 
                        it.key.equals(studentId, ignoreCase = true) || 
                        it.key.substringBefore("@").equals(studentId.substringBefore("@"), ignoreCase = true) 
                    }?.value

                if (expectedOtp != null && (receivedOtp == expectedOtp || receivedOtp.startsWith(expectedOtp))) {
                    Log.d("TeacherControls", "✅ 點名驗證成功: studentId=$studentId, address=$address")
                    processCheckInResult(studentId, address)
                } else if (expectedOtp == null) {
                    val isClassMember = allStudentsList.any { 
                        it.id.equals(studentId, ignoreCase = true) || 
                        it.id.equals(studentId.substringBefore("@"), ignoreCase = true) 
                    }

                    // 🛡️ 防護修復：非本班學生在本地直接阻擋，不進行向伺服器補抓名單
                    if (!isClassMember) {
                        Log.w("TeacherControls", "攔截到非本班學生訊號: $studentId")
                        processCheckInFailure(studentId, "非本班名單")
                        return
                    }

                    val lastFetchTime = refetchTimestampMap[studentId] ?: 0L
                    val now = System.currentTimeMillis()
                    val shouldRefetch = (now - lastFetchTime) > 4000L // 只有本班名單且冷卻超過 4 秒才補抓

                    if (shouldRefetch && isFetchingVerifyList.compareAndSet(false, true)) {
                        refetchTimestampMap[studentId] = now
                        val email = getTeacherEmail()
                        Log.d("TeacherControls", "🔄 未命中 OTP，向後端補抓最新名單: studentId=$studentId (isClassMember=$isClassMember)")
                        NetworkManager.getVerifyList(email) { updatedList, _ ->
                            isFetchingVerifyList.set(false)
                            if (updatedList != null) {
                                otpVerifyList = updatedList
                            }
                            val retryExpectedOtp = updatedList?.get(studentId)
                                ?: updatedList?.get(studentId.substringBefore("@"))
                                ?: updatedList?.entries?.find { 
                                    it.key.equals(studentId, ignoreCase = true) || 
                                    it.key.substringBefore("@").equals(studentId.substringBefore("@"), ignoreCase = true) 
                                }?.value

                            if (retryExpectedOtp != null && (receivedOtp == retryExpectedOtp || receivedOtp.startsWith(retryExpectedOtp))) {
                                Log.d("TeacherControls", "✅ 補抓名單後點名驗證成功: studentId=$studentId, address=$address")
                                processCheckInResult(studentId, address)
                            } else {
                                val reason = when {
                                    updatedList == null -> "名單同步中"
                                    retryExpectedOtp == null -> "非本班名單"
                                    else -> "OTP驗證不符"
                                }
                                Log.w("TeacherControls", "❌ 補抓名單後 OTP 驗證仍未通過: studentId=$studentId, receivedOtp=$receivedOtp ($reason)")
                                processCheckInFailure(studentId, reason)
                            }
                        }
                    } else {
                        val reason = if (otpVerifyList == null) "名單同步中" else "非本班名單"
                        Log.w("TeacherControls", "❌ OTP 驗證失敗: studentId=$studentId, receivedOtp=$receivedOtp, expectedOtp=null ($reason)")
                        processCheckInFailure(studentId, reason)
                    }
                } else {
                    // expectedOtp != null 但 receivedOtp 驗證不符
                    Log.w("TeacherControls", "❌ OTP 驗證不符: studentId=$studentId, receivedOtp=$receivedOtp, expectedOtp=$expectedOtp")
                    processCheckInFailure(studentId, "OTP驗證不符")
                }
            } else {
                Log.w("TeacherControls", "⚠️ 藍牙解密封包格式不符: $decryptedStr")
                processCheckInFailure(address, "封包格式異常")
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e("TeacherControls", "藍牙掃描失敗，錯誤碼: $errorCode")
            activity?.runOnUiThread {
                tvTeacherStatus.text = "⚠️ 藍牙掃描失敗 (代碼: $errorCode)，請嘗試重啟點名"
            }
        }
    }

    private fun processCheckInResult(id: String, address: String) {
        val timeString = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        activity?.runOnUiThread {
            val courseName = selectedCourse?.courseName
            val currentCourseRecords = courseName?.let { courseRecordsMap.getOrPut(it) { mutableMapOf() } }

            // 核心去重：若該學號已經點名成功，則直接忽略後續重複訊號，確保即時列表只顯示單一紀錄
            if (attendanceResults.containsKey(id)) {
                return@runOnUiThread
            }

            var student = allStudentsList.find { 
                it.id.equals(id, ignoreCase = true) || 
                it.id.equals(id.substringBefore("@"), ignoreCase = true) 
            }

            if (student == null) {
                // 🛡️ 防護修復：非本班名單學生絕對不可以加入 allStudentsList！
                Log.w("TeacherControls", "收到非本班學生廣播: $id，予以阻擋不新增入名單")
                processCheckInFailure(id, "非本班名單")
                return@runOnUiThread
            }

            // 以學號 (id) 作為唯一鍵，記錄設備地址與時間
            attendanceResults[id] = address
            attendanceRecords[address] = Pair(id, timeString)

            // 若該學生先前有手動補簽 (Manual)，先移除手動標記並更新為實際藍牙打卡紀錄
            currentCourseRecords?.remove("Manual_$id")
            currentCourseRecords?.put(address, Pair(id, timeString))

            val studentName = student.name
            val nameDisplay = if (studentName.isNotEmpty()) "$studentName ($id)" else id
            realtimeDisplayMap.remove(id)
            realtimeDisplayMap[id] = "[$nameDisplay] ✅ 點名成功 ($timeString)"
            updateListView()

            if (!student.isPresent) {
                student.isPresent = true
                val adapter = rvStudentGrid.adapter
                if (adapter is StudentGridAdapter) {
                    val index = filteredStudentsList.indexOf(student)
                    if (index != -1) adapter.notifyItemChanged(index)
                }
                updateAttendanceSummary()
            }
        }
    }

    private fun processCheckInFailure(key: String, reason: String) {
        // 若該學生已經點名成功，則不被後續重複廣播的暫態或失敗訊號覆蓋
        if (attendanceResults.containsKey(key)) {
            return
        }

        val timeString = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        activity?.runOnUiThread {
            if (attendanceResults.containsKey(key)) {
                return@runOnUiThread
            }

            val displayText = "[$key] ❌ 點名失敗 ($reason, $timeString)"
            // 若該對象已經是相同的失敗狀態，避免高頻重複更新 UI
            val currentText = realtimeDisplayMap[key]
            if (currentText != null && currentText.startsWith("[$key] ❌ 點名失敗 ($reason")) {
                return@runOnUiThread
            }

            realtimeDisplayMap.remove(key)
            realtimeDisplayMap[key] = displayText
            updateListView()
        }
    }

    private fun updateListView() {
        receivedBroadcastsAdapter.clear()
        receivedBroadcastsAdapter.addAll(realtimeDisplayMap.values.toList().reversed())
        receivedBroadcastsAdapter.notifyDataSetChanged()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        handler.removeCallbacksAndMessages(null)
        stopHeatmapSyncLoop()
        try { bleScanner?.stopScan(scanCallback) } catch (e: Exception) {}
    }

    private fun dpToPx(dp: Int): Int {
        val density = context?.resources?.displayMetrics?.density ?: 1f
        return (dp * density).toInt()
    }

    private fun getPeriodDescription(period: String): String {
        return when (period) {
            "20" -> "午休/班會"
            "01", "02", "03", "04" -> "上午"
            "05", "06", "07", "08", "09" -> "下午"
            "40", "50", "60", "70" -> "夜間"
            else -> "節次"
        }
    }

    /**
     * 解析排課時段字串 (例如 "週二 05-07" -> Pair("週二", setOf("05", "06", "07")))
     */
    fun parseScheduleItemPeriods(itemPeriod: String): Pair<String, Set<String>> {
        val normalized = itemPeriod.trim()
            .replace("星期", "週")
            .replace("禮拜", "週")

        val day = DAYS_OF_WEEK.find { normalized.startsWith(it) } ?: ""
        if (day.isEmpty()) return Pair("", emptySet())

        val timePart = normalized.removePrefix(day).trim()
        val periods = mutableSetOf<String>()

        if (timePart.contains("-")) {
            val parts = timePart.split("-").map { it.trim() }
            val start = parts.getOrNull(0) ?: ""
            val end = parts.getOrNull(1) ?: ""
            val sIdx = PERIOD_LIST.indexOf(start)
            val eIdx = PERIOD_LIST.indexOf(end)
            if (sIdx != -1 && eIdx != -1 && sIdx <= eIdx) {
                periods.addAll(PERIOD_LIST.subList(sIdx, eIdx + 1))
            }
        } else {
            timePart.split(",", " ", "、").map { it.trim() }.forEach { p ->
                if (PERIOD_LIST.contains(p)) {
                    periods.add(p)
                }
            }
        }

        if (periods.isEmpty() && PERIOD_LIST.contains(timePart)) {
            periods.add(timePart)
        }

        return Pair(day, periods)
    }

    /**
     * 尋找指定星期與節次之排課項目
     */
    fun findCourseForSlot(day: String, period: String): ScheduleItem? {
        for (item in currentScheduleList) {
            val (itemDay, itemPeriods) = parseScheduleItemPeriods(item.period)
            if (itemDay == day && itemPeriods.contains(period)) {
                return item
            }
        }
        return null
    }

    private fun setupWeekTabs() {
        if (tabsWeekDays.tabCount > 0) return
        DAYS_OF_WEEK.forEach { day ->
            val tab = tabsWeekDays.newTab().setText(day)
            tabsWeekDays.addTab(tab)
        }

        tabsWeekDays.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                val position = tab?.position ?: 0
                if (position in DAYS_OF_WEEK.indices) {
                    currentSelectedDay = DAYS_OF_WEEK[position]
                    selectedPeriodSlots.clear()
                    updateTimelineForDay(currentSelectedDay)
                    updateSelectionActionBar()
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        // 預設選取今天星期幾
        val calendar = Calendar.getInstance()
        val dayOfWeek = calendar.get(Calendar.DAY_OF_WEEK)
        val defaultIndex = when (dayOfWeek) {
            Calendar.MONDAY -> 0
            Calendar.TUESDAY -> 1
            Calendar.WEDNESDAY -> 2
            Calendar.THURSDAY -> 3
            Calendar.FRIDAY -> 4
            Calendar.SATURDAY -> 5
            Calendar.SUNDAY -> 6
            else -> 0
        }
        tabsWeekDays.getTabAt(defaultIndex)?.select()
        currentSelectedDay = DAYS_OF_WEEK[defaultIndex]
    }

    private fun updateTimelineForDay(day: String) {
        rvCourseTimeline.layoutManager = LinearLayoutManager(requireContext())
        rvCourseTimeline.adapter = CourseTimelineAdapter(PERIOD_LIST, day)
    }

    private fun updateSelectionActionBar() {
        if (selectedPeriodSlots.isEmpty()) {
            tvTimelineSelectionStatus.text = "點選時段方格可多選排課或進入點名"
            btnEnterAttendanceFromTimeline.isEnabled = false
            btnEnterAttendanceFromTimeline.alpha = 0.5f
        } else {
            val sorted = selectedPeriodSlots.sortedBy { PERIOD_LIST.indexOf(it) }
            val slotText = sorted.joinToString(", ")
            val hasEmpty = selectedPeriodSlots.any { findCourseForSlot(currentSelectedDay, it) == null }
            val statusNote = if (hasEmpty) " (含空白課程)" else " (已排課)"
            tvTimelineSelectionStatus.text = "已選 [${currentSelectedDay}] ${selectedPeriodSlots.size} 節：$slotText$statusNote"
            btnEnterAttendanceFromTimeline.isEnabled = true
            btnEnterAttendanceFromTimeline.alpha = 1.0f
        }
    }

    private fun getTeacherEmail(): String {
        val intentEmail = activity?.intent?.getStringExtra("EXTRA_EMAIL")
        if (!intentEmail.isNullOrEmpty()) return intentEmail
        val ctx = context ?: return "teacher@example.com"
        val sharedPref = ctx.getSharedPreferences("AttendanceApp", Context.MODE_PRIVATE)
        return sharedPref.getString("saved_email", "") ?: "teacher@example.com"
    }

    private fun serializeScheduleToJson(): String {
        val array = JSONArray()
        for (item in currentScheduleList) {
            val obj = JSONObject()
            obj.put("period", item.period)
            obj.put("course_name", item.courseName)
            obj.put("location", item.location)
            array.put(obj)
        }
        return array.toString()
    }

    private fun serializeStudentsToJson(): String {
        val root = JSONObject()
        for ((courseName, students) in courseStudentsMap) {
            val arr = JSONArray()
            for (s in students) {
                val sObj = JSONObject()
                sObj.put("id", s.id)
                sObj.put("name", s.name)
                arr.put(sObj)
            }
            root.put(courseName, arr)
        }
        return root.toString()
    }

    private fun deserializeScheduleFromJson(jsonStr: String) {
        if (jsonStr.isBlank()) return
        try {
            val array = JSONArray(jsonStr)
            currentScheduleList.clear()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val period = obj.optString("period")
                val name = obj.optString("course_name")
                val loc = obj.optString("location")
                currentScheduleList.add(ScheduleItem(period, name, loc))
            }
        } catch (e: Exception) {
            Log.e("TeacherControls", "課表還原失敗: ${e.message}")
        }
    }

    private fun deserializeStudentsFromJson(jsonStr: String) {
        if (jsonStr.isBlank()) return
        try {
            val root = JSONObject(jsonStr)
            courseStudentsMap.clear()
            val keys = root.keys()
            while (keys.hasNext()) {
                val course = keys.next()
                val arr = root.optJSONArray(course) ?: continue
                val rawList = mutableListOf<StudentStatus>()
                for (i in 0 until arr.length()) {
                    val sObj = arr.getJSONObject(i)
                    val id = CourseScheduleParser.normalizeStudentId(sObj.optString("id"))
                    val name = sObj.optString("name")
                    if (id.isNotBlank()) {
                        rawList.add(StudentStatus(id, name))
                    }
                }
                val normalizedList = CourseScheduleParser.normalizeRosterIds(
                    rawList,
                    getId = { it.id },
                    withId = { s, normId -> s.copy(id = normId) }
                ).distinctBy { it.id }.toMutableList()
                courseStudentsMap[course] = normalizedList
            }
        } catch (e: Exception) {
            Log.e("TeacherControls", "學生名單還原失敗: ${e.message}")
        }
    }

    private fun saveScheduleToLocal() {
        val email = getTeacherEmail()
        val sharedPref = requireContext().getSharedPreferences("AttendanceApp", Context.MODE_PRIVATE)
        sharedPref.edit()
            .putString("saved_schedule_$email", serializeScheduleToJson())
            .putString("saved_students_$email", serializeStudentsToJson())
            .apply()
    }

    private fun loadScheduleFromLocal(): Boolean {
        val email = getTeacherEmail()
        val sharedPref = requireContext().getSharedPreferences("AttendanceApp", Context.MODE_PRIVATE)
        val schedJson = sharedPref.getString("saved_schedule_$email", null)
        val studJson = sharedPref.getString("saved_students_$email", null)

        if (!schedJson.isNullOrEmpty()) {
            deserializeScheduleFromJson(schedJson)
            if (!studJson.isNullOrEmpty()) {
                deserializeStudentsFromJson(studJson)
            }
            return true
        }
        return false
    }

    private fun syncScheduleToServer() {
        val email = getTeacherEmail()
        if (email.isEmpty()) return
        val scheduleJson = serializeScheduleToJson()
        val studentsJson = serializeStudentsToJson()
        NetworkManager.syncTeacherSchedule(email, scheduleJson, studentsJson) { success ->
            activity?.runOnUiThread {
                if (success) {
                    Log.d("TeacherControls", "課表與名單已成功同步至伺服器")
                } else {
                    Log.w("TeacherControls", "伺服器同步失敗，已儲存於本機快取")
                }
            }
        }
    }

    private fun syncWithServerOnStart() {
        val email = getTeacherEmail()

        // 1. 先從本機快取載入，若無儲存則載入預設課表
        val hasLocal = loadScheduleFromLocal()
        if (!hasLocal && currentScheduleList.isEmpty()) {
            loadDefaultSchedule()
        }
        updateTimelineForDay(currentSelectedDay)

        // 2. 向伺服器拉取最新課表
        if (email.isNotEmpty()) {
            NetworkManager.getTeacherSchedule(email) { response ->
                if (response != null && isAdded) {
                    val sched = response.optString("schedule", "")
                    val stud = response.optString("students", "")
                    if (sched.isNotEmpty()) {
                        activity?.runOnUiThread {
                            deserializeScheduleFromJson(sched)
                            if (stud.isNotEmpty()) {
                                deserializeStudentsFromJson(stud)
                            }
                            saveScheduleToLocal()
                            updateTimelineForDay(currentSelectedDay)
                            Toast.makeText(requireContext(), "已從伺服器同步課表", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    // --- 垂直課程時間軸適配器 (畫面一使用，寬度比例 1:3，支援多選藍底標示) ---
    inner class CourseTimelineAdapter(
        private val periods: List<String>,
        private val day: String
    ) : RecyclerView.Adapter<CourseTimelineAdapter.ViewHolder>() {

        inner class ViewHolder(v: View) : RecyclerView.ViewHolder(v) {
            val tvPeriodNumber: TextView = v.findViewById(R.id.tv_period_number)
            val tvPeriodDesc: TextView = v.findViewById(R.id.tv_period_desc)
            val cardPeriodLabel: View = v.findViewById(R.id.card_period_label)
            val cardCourseCell: com.google.android.material.card.MaterialCardView = v.findViewById(R.id.card_course_cell)
            val tvCellCourseName: TextView = v.findViewById(R.id.tv_cell_course_name)
            val tvCellCourseInfo: TextView = v.findViewById(R.id.tv_cell_course_info)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_schedule_timeline_row, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val period = periods[position]
            holder.tvPeriodNumber.text = period
            holder.tvPeriodDesc.text = getPeriodDescription(period)

            val course = findCourseForSlot(day, period)
            val isSelected = selectedPeriodSlots.contains(period)

            if (course != null) {
                holder.tvCellCourseName.text = course.courseName
                holder.tvCellCourseInfo.text = if (course.location.isNotEmpty()) "教室: ${course.location}" else "已排課"
            } else {
                holder.tvCellCourseName.text = "空白課程"
                holder.tvCellCourseInfo.text = "未排課 (點選可選取)"
            }

            if (isSelected) {
                // 選取時藍底標示
                holder.cardCourseCell.setCardBackgroundColor(Color.parseColor("#E3F2FD"))
                holder.cardCourseCell.strokeColor = Color.parseColor("#1976D2")
                holder.cardCourseCell.strokeWidth = dpToPx(2)
                holder.tvCellCourseName.setTextColor(Color.parseColor("#0D47A1"))
                holder.tvCellCourseInfo.setTextColor(Color.parseColor("#1565C0"))
            } else {
                if (course != null) {
                    holder.cardCourseCell.setCardBackgroundColor(Color.WHITE)
                    holder.cardCourseCell.strokeColor = Color.parseColor("#90CAF9")
                    holder.cardCourseCell.strokeWidth = dpToPx(1)
                    holder.tvCellCourseName.setTextColor(Color.parseColor("#212121"))
                    holder.tvCellCourseInfo.setTextColor(Color.parseColor("#1976D2"))
                } else {
                    holder.cardCourseCell.setCardBackgroundColor(Color.parseColor("#FAFAFA"))
                    holder.cardCourseCell.strokeColor = Color.parseColor("#E0E0E0")
                    holder.cardCourseCell.strokeWidth = dpToPx(1)
                    holder.tvCellCourseName.setTextColor(Color.parseColor("#9E9E9E"))
                    holder.tvCellCourseInfo.setTextColor(Color.parseColor("#BDBDBD"))
                }
            }

            holder.cardCourseCell.setOnClickListener {
                if (selectedPeriodSlots.contains(period)) {
                    selectedPeriodSlots.remove(period)
                } else {
                    selectedPeriodSlots.add(period)
                }
                notifyItemChanged(position)
                updateSelectionActionBar()
            }
        }

        override fun getItemCount() = periods.size
    }

    // --- 學生點名格狀適配器 (畫面二使用) ---
    inner class StudentGridAdapter(private val students: List<StudentStatus>) : RecyclerView.Adapter<StudentGridAdapter.ViewHolder>() {
        inner class ViewHolder(v: View) : RecyclerView.ViewHolder(v) {
            val tvName: TextView = v.findViewById(R.id.tv_grid_student_name)
            val tvId: TextView = v.findViewById(R.id.tv_grid_student_id)
            val cbStatus: CheckBox = v.findViewById(R.id.cb_attendance_status)
            val cardView: View = v.findViewById(R.id.student_card_view)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            return ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_student_grid, parent, false))
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val student = students[position]
            holder.tvId.text = student.id
            if (student.name.isNotEmpty()) {
                holder.tvName.text = student.name
                holder.tvName.visibility = View.VISIBLE
                holder.tvId.textSize = 10.5f
            } else {
                holder.tvName.visibility = View.GONE
                holder.tvId.textSize = 12f
            }

            holder.cbStatus.setOnCheckedChangeListener(null)
            holder.cbStatus.isChecked = student.isPresent
            updateItemVisual(holder, student.isPresent)

            holder.cbStatus.setOnCheckedChangeListener { _, isChecked ->
                student.isPresent = isChecked
                selectedCourse?.courseName?.let { course ->
                    val map = courseRecordsMap.getOrPut(course) { mutableMapOf() }
                    val manualKey = "Manual_${student.id}"
                    if (isChecked) map[manualKey] = Pair(student.id, "Manual")
                    else map.remove(manualKey)
                }
                updateItemVisual(holder, isChecked)
                updateAttendanceSummary()
            }
            holder.cardView.setOnClickListener { holder.cbStatus.isChecked = !student.isPresent }
        }

        private fun updateItemVisual(holder: ViewHolder, isPresent: Boolean) {
            if (isPresent) {
                holder.cardView.setBackgroundColor(Color.parseColor("#E8F5E9"))
                holder.tvId.setTextColor(Color.parseColor("#2E7D32"))
                holder.tvName.setTextColor(Color.parseColor("#1B5E20"))
            } else {
                holder.cardView.setBackgroundColor(Color.WHITE)
                holder.tvId.setTextColor(Color.parseColor("#757575"))
                holder.tvName.setTextColor(Color.parseColor("#212121"))
            }
        }

        override fun getItemCount() = students.size
    }
}
